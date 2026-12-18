//! Separate, fixed-size password-encrypted owner-key packages.

use crate::{FormatError, KdfParams};
use pqvault_crypto::{
    CryptoError, SecretKey, decrypt, derive_key, encrypt, random_bytes, validate_password,
};
use pqvault_pqc::{KemPrivateKey, MlDsaSigningKey};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

const PACKAGE_MAGIC: &[u8; 8] = b"PQKEYB01";
const BODY_MAGIC: &[u8; 8] = b"PQKEYS01";
const BASE_HEADER_BYTES: usize = 80;
const HEADER_BYTES: usize = 128;
const BODY_BYTES: usize = 176;
const CIPHERTEXT_BYTES: usize = BODY_BYTES + 16;
const PACKAGE_BYTES: usize = HEADER_BYTES + CIPHERTEXT_BYTES;

/// Rust-owned private keys. Their upstream zeroizing storage is erased on drop.
/// Only encrypted packages and public fingerprints leave this API.
pub struct OwnerKeys {
    pub(crate) kem: KemPrivateKey,
    pub(crate) signing: MlDsaSigningKey,
}

impl OwnerKeys {
    pub fn generate() -> Result<Self, FormatError> {
        Ok(Self {
            kem: KemPrivateKey::generate()?,
            signing: MlDsaSigningKey::generate()?,
        })
    }

    /// SHA-256 of the KEM public key followed by SHA-256 of the signing public key.
    pub fn fingerprints(&self) -> [u8; 64] {
        let mut fingerprints = [0; 64];
        fingerprints[..32].copy_from_slice(&Sha256::digest(self.kem.public_key().as_bytes()));
        fingerprints[32..]
            .copy_from_slice(&Sha256::digest(self.signing.verifying_key().as_bytes()));
        fingerprints
    }

    /// Fresh salt, DEK and distinct nonces for every package, with both headers
    /// authenticated under their final package magic.
    pub fn seal_package(&self, password: &[u8], params: KdfParams) -> Result<Vec<u8>, FormatError> {
        validate_password(password)?;
        params.validate()?;
        let salt = random_bytes::<16>()?;
        let kek = derive_key(password, &salt, params)?;
        let dek = SecretKey::random()?;
        let wrapping_nonce = random_bytes::<12>()?;
        let mut payload_nonce = random_bytes::<12>()?;
        while payload_nonce == wrapping_nonce {
            payload_nonce = random_bytes::<12>()?;
        }

        let mut header = [0; HEADER_BYTES];
        header[..8].copy_from_slice(PACKAGE_MAGIC);
        for (offset, id) in [(8, 1_u16), (10, 1), (12, 1), (14, 1), (16, 0), (18, 0)] {
            header[offset..offset + 2].copy_from_slice(&id.to_le_bytes());
        }
        for (offset, cost) in [
            (20, params.memory_kib),
            (24, params.iterations),
            (28, params.parallelism),
        ] {
            header[offset..offset + 4].copy_from_slice(&cost.to_le_bytes());
        }
        header[32..48].copy_from_slice(&salt);
        header[48..60].copy_from_slice(&wrapping_nonce);
        header[60..72].copy_from_slice(&payload_nonce);
        header[72..80].copy_from_slice(&(CIPHERTEXT_BYTES as u64).to_le_bytes());
        let wrapped_dek = encrypt(
            &kek,
            &wrapping_nonce,
            &header[..BASE_HEADER_BYTES],
            dek.as_bytes(),
        )?;
        header[BASE_HEADER_BYTES..].copy_from_slice(&wrapped_dek);

        let mut body = Zeroizing::new([0; BODY_BYTES]);
        body[..8].copy_from_slice(BODY_MAGIC);
        for offset in [8, 10, 12] {
            body[offset..offset + 2].copy_from_slice(&1_u16.to_le_bytes());
        }
        let kem_seed = self.kem.export_seed()?;
        let signing_seed = self.signing.export_seed();
        body[16..80].copy_from_slice(kem_seed.as_slice());
        body[80..112].copy_from_slice(signing_seed.as_slice());
        body[112..].copy_from_slice(&self.fingerprints());
        let ciphertext = encrypt(&dek, &payload_nonce, &header, body.as_slice())?;
        let mut package = Vec::with_capacity(PACKAGE_BYTES);
        package.extend_from_slice(&header);
        package.extend_from_slice(&ciphertext);
        Ok(package)
    }
}

struct PackageHeader {
    params: KdfParams,
    salt: [u8; 16],
    wrapping_nonce: [u8; 12],
    payload_nonce: [u8; 12],
}

fn inspect_package(file: &[u8]) -> Result<PackageHeader, FormatError> {
    if file.len() != PACKAGE_BYTES || &file[..8] != PACKAGE_MAGIC {
        return Err(FormatError::Malformed);
    }
    // Password wrapper: version1/scheme1/AES1/Argon2id1, no outer KEM/signature.
    for (offset, expected) in [(8, 1), (10, 1), (12, 1), (14, 1), (16, 0), (18, 0)] {
        if read_u16(file, offset)? != expected {
            return Err(FormatError::Unsupported);
        }
    }
    if u64::from_le_bytes(
        file[72..80]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    ) != CIPHERTEXT_BYTES as u64
    {
        return Err(FormatError::Malformed);
    }
    let wrapping_nonce = file[48..60]
        .try_into()
        .map_err(|_| FormatError::Malformed)?;
    let payload_nonce = file[60..72]
        .try_into()
        .map_err(|_| FormatError::Malformed)?;
    if wrapping_nonce == payload_nonce {
        return Err(FormatError::Malformed);
    }
    let params = KdfParams {
        memory_kib: read_u32(file, 20)?,
        iterations: read_u32(file, 24)?,
        parallelism: read_u32(file, 28)?,
    };
    // Reject attacker-controlled costs before Argon2's workspace allocation.
    params.validate()?;
    Ok(PackageHeader {
        params,
        salt: file[32..48]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
        wrapping_nonce,
        payload_nonce,
    })
}

fn read_u16(bytes: &[u8], offset: usize) -> Result<u16, FormatError> {
    Ok(u16::from_le_bytes(
        bytes[offset..offset + 2]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    ))
}

fn read_u32(bytes: &[u8], offset: usize) -> Result<u32, FormatError> {
    Ok(u32::from_le_bytes(
        bytes[offset..offset + 4]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    ))
}

/// Authenticate a separate fixed-size package before reconstructing private
/// keys. Public fingerprints are recomputed from the restored seeds.
pub fn open_owner_keys(file: &[u8], password: &[u8]) -> Result<OwnerKeys, FormatError> {
    let header = inspect_package(file)?;
    let kek = derive_key(password, &header.salt, header.params)?;
    let raw_dek = decrypt(
        &kek,
        &header.wrapping_nonce,
        &file[..BASE_HEADER_BYTES],
        &file[BASE_HEADER_BYTES..HEADER_BYTES],
    )?;
    let dek = SecretKey::from_bytes(
        raw_dek
            .as_slice()
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    );
    let body = decrypt(
        &dek,
        &header.payload_nonce,
        &file[..HEADER_BYTES],
        &file[HEADER_BYTES..],
    )?;
    if body.len() != BODY_BYTES || &body[..8] != BODY_MAGIC {
        return Err(FormatError::Malformed);
    }
    for offset in [8, 10, 12] {
        if read_u16(&body, offset)? != 1 {
            return Err(FormatError::Unsupported);
        }
    }
    if read_u16(&body, 14)? != 0 {
        return Err(FormatError::Malformed);
    }
    let keys = OwnerKeys {
        kem: KemPrivateKey::from_seed(&body[16..80])?,
        signing: MlDsaSigningKey::from_seed(&body[80..112])?,
    };
    if keys.fingerprints() != body[112..] {
        return Err(CryptoError::Authentication.into());
    }
    Ok(keys)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{FormatError, KdfParams};
    use pqvault_crypto::{CryptoError, SecretKey, decrypt, derive_key, encrypt};

    const PASSWORD: &[u8] = b"synthetic-owner-package";

    fn authenticated_body(mut mutate: impl FnMut(&mut [u8])) -> (OwnerKeys, Vec<u8>) {
        let keys = OwnerKeys::generate().unwrap();
        let params = KdfParams {
            memory_kib: 8192,
            iterations: 1,
            parallelism: 1,
        };
        let package = keys.seal_package(PASSWORD, params).unwrap();
        let salt = package[32..48].try_into().unwrap();
        let wrapping_nonce = package[48..60].try_into().unwrap();
        let payload_nonce = package[60..72].try_into().unwrap();
        let kek = derive_key(PASSWORD, &salt, params).unwrap();
        let raw_dek = decrypt(&kek, &wrapping_nonce, &package[..80], &package[80..128]).unwrap();
        let dek = SecretKey::from_bytes(raw_dek.as_slice().try_into().unwrap());
        let mut body = decrypt(&dek, &payload_nonce, &package[..128], &package[128..]).unwrap();
        mutate(&mut body);
        let mut changed = package[..128].to_vec();
        changed.extend_from_slice(&encrypt(&dek, &payload_nonce, &changed, &body).unwrap());
        (keys, changed)
    }

    #[test]
    fn authenticated_body_rejects_each_inconsistent_public_fingerprint() {
        for offset in [112, 144] {
            let (_, package) = authenticated_body(|body| body[offset] ^= 1);
            assert!(matches!(
                open_owner_keys(&package, PASSWORD),
                Err(FormatError::Crypto(CryptoError::Authentication))
            ));
        }
    }

    #[test]
    fn authenticated_body_rejects_magic_schema_algorithm_ids_and_reserved() {
        for offset in [0, 8, 10, 12, 14] {
            let (_, package) = authenticated_body(|body| body[offset] ^= 1);
            assert!(open_owner_keys(&package, PASSWORD).is_err());
        }
    }

    #[test]
    fn package_body_contains_the_fixed_seed_representation_and_public_hashes() {
        let (keys, package) = authenticated_body(|body| {
            assert_eq!(body.len(), 176);
            assert_eq!(&body[..16], b"PQKEYS01\x01\0\x01\0\x01\0\0\0");
        });
        let restored = open_owner_keys(&package, PASSWORD).unwrap();
        let kem_seed = keys.kem.export_seed().unwrap();
        let signing_seed = keys.signing.export_seed();
        assert!(kem_seed.as_slice() == restored.kem.export_seed().unwrap().as_slice());
        assert!(signing_seed.as_slice() == restored.signing.export_seed().as_slice());
        assert_eq!(keys.fingerprints(), restored.fingerprints());
    }
}
