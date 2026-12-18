//! Mandatory signed ML-KEM-768 / ML-DSA-65 envelope for the complete vault.

use crate::{BoundedSecretWriter, FORMAT_VERSION, FormatError, MAGIC, MAX_VAULT_BYTES, OwnerKeys};
use pqvault_core::Vault;
use pqvault_crypto::{SecretKey, decrypt, encrypt, random_bytes};
use pqvault_pqc::{TRANSFER_BYTES, receive_dek, share_dek};
use sha2::{Digest, Sha256};

const HEADER_BYTES: usize = 68;
const BODY_OFFSET: usize = HEADER_BYTES + TRANSFER_BYTES;
pub const MAX_PQC_FILE_BYTES: usize = BODY_OFFSET + MAX_VAULT_BYTES + 16;

/// Unauthenticated framing metadata. Inspection cannot establish key ownership,
/// signature validity, ciphertext integrity or model validity; use `open_pqc`.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PqcHeader {
    pub nonce: [u8; 12],
    pub generation_id: [u8; 32],
    pub ciphertext_bytes: usize,
}

/// Check bounded framing and supported IDs before any cryptography.
/// No v1 reader or password-only fallback is provided.
pub fn inspect_pqc_header(file: &[u8]) -> Result<PqcHeader, FormatError> {
    if file.len() > MAX_PQC_FILE_BYTES {
        return Err(FormatError::LimitExceeded);
    }
    if file.len() < BODY_OFFSET + 16 || &file[..8] != MAGIC {
        return Err(FormatError::Malformed);
    }
    if file[8..10] != FORMAT_VERSION.to_le_bytes() || file[10..12] != 1_u16.to_le_bytes() {
        return Err(FormatError::Unsupported);
    }
    if u32::from_le_bytes(
        file[24..28]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    ) != TRANSFER_BYTES as u32
    {
        return Err(FormatError::Malformed);
    }
    let ciphertext_bytes = usize::try_from(u64::from_le_bytes(
        file[28..36]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    ))
    .map_err(|_| FormatError::LimitExceeded)?;
    if !(16..=MAX_VAULT_BYTES + 16).contains(&ciphertext_bytes) {
        return Err(FormatError::LimitExceeded);
    }
    if BODY_OFFSET.checked_add(ciphertext_bytes) != Some(file.len()) {
        return Err(FormatError::Malformed);
    }
    let envelope = &file[HEADER_BYTES..BODY_OFFSET];
    if &envelope[..8] != b"PQVTRN01" {
        return Err(FormatError::Malformed);
    }
    if envelope[8..10] != 1_u16.to_le_bytes() || envelope[10..12] != 1_u16.to_le_bytes() {
        return Err(FormatError::Unsupported);
    }
    Ok(PqcHeader {
        nonce: file[12..24]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
        generation_id: file[36..68]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
        ciphertext_bytes,
    })
}

fn context(header: &[u8; HEADER_BYTES], ciphertext: &[u8]) -> [u8; 32] {
    let mut hash = Sha256::new();
    hash.update(b"pqvault/local-vault/v2\0");
    hash.update(header);
    hash.update(Sha256::digest(ciphertext));
    hash.finalize().into()
}

/// Validate and serialize the model into a bounded zeroizing buffer, then create
/// a fresh DEK, body nonce and generation ID for this owner's signed envelope.
pub fn seal_pqc(vault: &Vault, keys: &OwnerKeys) -> Result<Vec<u8>, FormatError> {
    vault.validate().map_err(|_| FormatError::InvalidModel)?;
    let mut plaintext = BoundedSecretWriter::new()?;
    serde_json::to_writer(&mut plaintext, vault).map_err(|_| FormatError::LimitExceeded)?;
    let dek = SecretKey::random()?;
    let nonce = random_bytes::<12>()?;
    let generation_id = random_bytes::<32>()?;
    seal_serialized(&plaintext.0, keys, &dek, nonce, generation_id)
}

fn seal_serialized(
    plaintext: &[u8],
    keys: &OwnerKeys,
    dek: &SecretKey,
    nonce: [u8; 12],
    generation_id: [u8; 32],
) -> Result<Vec<u8>, FormatError> {
    let mut header = [0; HEADER_BYTES];
    header[..8].copy_from_slice(MAGIC);
    header[8..10].copy_from_slice(&FORMAT_VERSION.to_le_bytes());
    header[10..12].copy_from_slice(&1_u16.to_le_bytes());
    header[12..24].copy_from_slice(&nonce);
    header[24..28].copy_from_slice(&(TRANSFER_BYTES as u32).to_le_bytes());
    header[28..36].copy_from_slice(&((plaintext.len() + 16) as u64).to_le_bytes());
    header[36..68].copy_from_slice(&generation_id);
    let ciphertext = encrypt(dek, &nonce, &header, plaintext)?;
    let envelope = share_dek(
        dek.as_bytes(),
        &keys.kem.public_key(),
        &keys.signing,
        &context(&header, &ciphertext),
    )?;
    let mut file = Vec::with_capacity(BODY_OFFSET + ciphertext.len());
    file.extend_from_slice(&header);
    file.extend_from_slice(&envelope);
    file.extend_from_slice(&ciphertext);
    Ok(file)
}

/// Authenticate the owner's expected recipient and signer, decapsulate and
/// authenticate both AEAD layers, then deserialize and validate the model.
pub fn open_pqc(file: &[u8], keys: &OwnerKeys) -> Result<Vault, FormatError> {
    let header = inspect_pqc_header(file)?;
    let header_bytes = file[..HEADER_BYTES]
        .try_into()
        .map_err(|_| FormatError::Malformed)?;
    let ciphertext = &file[BODY_OFFSET..];
    let raw_dek = receive_dek(
        &file[HEADER_BYTES..BODY_OFFSET],
        &keys.kem,
        &keys.signing.verifying_key(),
        &context(header_bytes, ciphertext),
    )?;
    let dek = SecretKey::from_bytes(*raw_dek.as_bytes());
    let plaintext = decrypt(&dek, &header.nonce, header_bytes, ciphertext)?;
    let vault: Vault = serde_json::from_slice(&plaintext).map_err(|_| FormatError::InvalidModel)?;
    vault.validate().map_err(|_| FormatError::InvalidModel)?;
    Ok(vault)
}

#[cfg(test)]
mod tests {
    use super::*;
    use pqvault_crypto::CryptoError;
    use pqvault_pqc::{Error, KemPrivateKey, MlDsaSigningKey};

    const PLAINTEXT: &[u8] = br#"{"entries":[],"categories":[]}"#;

    fn fixture_keys() -> OwnerKeys {
        OwnerKeys {
            kem: KemPrivateKey::from_seed(&[42; 64]).unwrap(),
            signing: MlDsaSigningKey::from_seed(&[24; 32]).unwrap(),
        }
    }

    fn fixture_file(plaintext: &[u8], keys: &OwnerKeys) -> Vec<u8> {
        // Inject fixed synthetic save material into the private builder. The
        // existing share_dek still uses OS RNG; production exposes no RNG hook.
        let dek = SecretKey::from_bytes(std::array::from_fn(|i| i as u8));
        seal_serialized(
            plaintext,
            keys,
            &dek,
            std::array::from_fn(|i| i as u8),
            std::array::from_fn(|i| i as u8),
        )
        .unwrap()
    }

    fn hex(value: &str) -> Vec<u8> {
        value
            .as_bytes()
            .chunks_exact(2)
            .map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap())
            .collect()
    }

    #[test]
    fn application_header_ciphertext_and_context_match_independent_vector() {
        // Independently computed with Node.js node:crypto/OpenSSL AES-256-GCM
        // (setAAD, update/final/getAuthTag) and createHash('sha256'). This pins
        // application framing/binding, not the randomized transfer envelope.
        let keys = fixture_keys();
        let file = fixture_file(PLAINTEXT, &keys);
        let expected_header = hex(
            "50515641554c540002000100000102030405060708090a0bd51100002e00000000000000000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
        );
        let expected_ciphertext = hex(
            "3c20b375b197ab7efe63add0ecc55a0ee2a2e2539f0936194b45dfde4014ceee1457eb5d3ee9d8047abb61f8ba42",
        );
        let expected_context =
            hex("d0812c220254bee63ab0fed8e4307a4a8d5adc73e7ab3c93c70a02fd4de309ab");
        assert_eq!(&file[..68], expected_header);
        assert_eq!(&file[4633..], expected_ciphertext);
        assert_eq!(&file[68 + 76..68 + 108], expected_context);
        assert_eq!(
            context(file[..68].try_into().unwrap(), &file[4633..]).as_slice(),
            expected_context
        );
        assert_eq!(open_pqc(&file, &keys).unwrap(), Vault::default());
    }

    #[test]
    fn authenticated_plaintext_requires_valid_json_and_a_valid_model() {
        let keys = fixture_keys();
        for plaintext in [
            b"".as_slice(),
            b"not json".as_slice(),
            br#"{"entries":[],"categories":[],"unknown":true}"#,
            br#"{"entries":[],"categories":[{"id":"invalid","name":"Synthetic","icon_id":"folder"}]}"#,
            br#"{"entries":[{"id":"11111111-1111-4111-8111-111111111111","title":"Synthetic","username":"","password":"test-only","url":"","notes":"","category":"33333333-3333-4333-8333-333333333333","icon_id":"key","created_at":2,"modified_at":1}],"categories":[]}"#,
        ] {
            let file = fixture_file(plaintext, &keys);
            assert!(matches!(
                open_pqc(&file, &keys),
                Err(FormatError::InvalidModel)
            ));
        }
        let mut vault = Vault::default();
        let category = pqvault_core::Category {
            id: "33333333-3333-4333-8333-333333333333".into(),
            name: "Synthetic".into(),
            icon_id: "folder".into(),
        };
        vault.categories = vec![category.clone(), category];
        let file = fixture_file(&serde_json::to_vec(&vault).unwrap(), &keys);
        assert!(matches!(
            open_pqc(&file, &keys),
            Err(FormatError::InvalidModel)
        ));
    }

    #[test]
    fn trusted_signatures_cannot_release_dek_from_bad_kem_wrapping_or_tag() {
        let keys = fixture_keys();
        let file = fixture_file(PLAINTEXT, &keys);
        let original = &file[68..4633];
        for offset in [120, 1207, 1208, 1239, 1240, 1255] {
            let mut changed = file.clone();
            changed[68 + offset] ^= 1;
            if offset < 1208 {
                let valid = keys.kem.decapsulate(&original[120..1208]).unwrap();
                let rejected = keys.kem.decapsulate(&changed[68 + 120..68 + 1208]).unwrap();
                assert_ne!(valid.as_bytes(), rejected.as_bytes());
            }
            let signature = keys
                .signing
                .sign(&changed[68..68 + 1256], b"PQVault DEK transfer v1")
                .unwrap();
            changed[68 + 1256..4633].copy_from_slice(&signature);
            assert!(
                matches!(
                    open_pqc(&changed, &keys),
                    Err(FormatError::Pqc(Error::Authentication))
                ),
                "signed bad envelope offset {offset}"
            );
        }
    }

    #[test]
    fn authenticated_envelope_cannot_bypass_body_aead() {
        let keys = fixture_keys();
        let mut file = fixture_file(PLAINTEXT, &keys);
        let dek = std::array::from_fn(|i| i as u8);
        for offset in [4633, file.len() - 1] {
            file[offset] ^= 1;
            let binding = context(file[..68].try_into().unwrap(), &file[4633..]);
            let envelope =
                share_dek(&dek, &keys.kem.public_key(), &keys.signing, &binding).unwrap();
            file[68..4633].copy_from_slice(&envelope);
            assert!(matches!(
                open_pqc(&file, &keys),
                Err(FormatError::Crypto(CryptoError::Authentication))
            ));
            file[offset] ^= 1;
        }
    }

    #[test]
    fn trusted_signer_and_recipient_come_from_owner_keys() {
        let keys = fixture_keys();
        let mut file = fixture_file(PLAINTEXT, &keys);
        let context = context(file[..68].try_into().unwrap(), &file[4633..]);
        let attacker = MlDsaSigningKey::from_seed(&[25; 32]).unwrap();
        let envelope = share_dek(
            &std::array::from_fn(|i| i as u8),
            &keys.kem.public_key(),
            &attacker,
            &context,
        )
        .unwrap();
        file[68..4633].copy_from_slice(&envelope);
        assert!(matches!(
            open_pqc(&file, &keys),
            Err(FormatError::Pqc(Error::Authentication))
        ));
        // Spoof the owner's hash too; the signature must still be checked using
        // the actual verifying key in OwnerKeys, never a file-provided key.
        file[68 + 44..68 + 76].copy_from_slice(&keys.fingerprints()[32..]);
        let signature = attacker
            .sign(&file[68..68 + 1256], b"PQVault DEK transfer v1")
            .unwrap();
        file[68 + 1256..4633].copy_from_slice(&signature);
        assert!(matches!(
            open_pqc(&file, &keys),
            Err(FormatError::Pqc(Error::Authentication))
        ));

        let wrong_recipient = OwnerKeys {
            kem: KemPrivateKey::from_seed(&[43; 64]).unwrap(),
            signing: MlDsaSigningKey::from_seed(&[24; 32]).unwrap(),
        };
        let original = fixture_file(PLAINTEXT, &keys);
        assert!(matches!(
            open_pqc(&original, &wrong_recipient),
            Err(FormatError::Pqc(Error::Authentication))
        ));
    }

    #[test]
    fn saves_rotate_the_actual_dek_and_spliced_generations_fail() {
        let keys = fixture_keys();
        let first = seal_pqc(&Vault::default(), &keys).unwrap();
        let second = seal_pqc(&Vault::default(), &keys).unwrap();
        let unwrap = |file: &[u8]| {
            receive_dek(
                &file[68..4633],
                &keys.kem,
                &keys.signing.verifying_key(),
                &context(file[..68].try_into().unwrap(), &file[4633..]),
            )
            .unwrap()
        };
        assert_ne!(unwrap(&first).as_bytes(), unwrap(&second).as_bytes());
        for range in [0..68, 68..4633, 4633..first.len()] {
            let mut spliced = first.clone();
            spliced[range.clone()].copy_from_slice(&second[range]);
            assert!(open_pqc(&spliced, &keys).is_err());
        }
    }
}
