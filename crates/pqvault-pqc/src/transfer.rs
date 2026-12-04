use aes_gcm::{
    Aes256Gcm, Nonce,
    aead::{Aead, KeyInit, Payload},
};
use hkdf::Hkdf;
use rand::{RngCore, rngs::OsRng};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::{
    Error, KEM_CIPHERTEXT_BYTES, KemPrivateKey, KemPublicKey, MlDsaSigningKey, MlDsaVerifyingKey,
    SIGNATURE_BYTES, SharedSecret,
};

const MAGIC: &[u8; 8] = b"PQVTRN01";
const VERSION: u16 = 1;
// Suite 1 = ML-KEM768 + ML-DSA65 external/pure + HKDF-SHA256 + AES256GCM.
const SUITE: u16 = 1;
const HEADER_BYTES: usize = 120;
const WRAPPED_DEK_BYTES: usize = 48;
const PREFIX_BYTES: usize = HEADER_BYTES + KEM_CIPHERTEXT_BYTES;
const UNSIGNED_BYTES: usize = PREFIX_BYTES + WRAPPED_DEK_BYTES;
pub const TRANSFER_BYTES: usize = UNSIGNED_BYTES + SIGNATURE_BYTES;
const SIGN_CONTEXT: &[u8] = b"PQVault DEK transfer v1";
const KDF_INFO: &[u8] = b"PQVault/transfer/v1/ML-KEM-768/ML-DSA-65/AES-256-GCM/DEK";

fn wrapping_key(secret: &SharedSecret, transcript: &[u8]) -> Result<Zeroizing<[u8; 32]>, Error> {
    let hash = Sha256::digest(transcript);
    let kdf = Hkdf::<Sha256>::new(Some(&hash), secret.as_bytes());
    let mut info = Vec::with_capacity(KDF_INFO.len() + hash.len());
    info.extend_from_slice(KDF_INFO);
    info.extend_from_slice(&hash);
    let mut key = Zeroizing::new([0; 32]);
    kdf.expand(&info, &mut *key)
        .map_err(|_| Error::InvalidInput)?;
    Ok(key)
}

/// Wrap a caller-owned random vault DEK for a trusted recipient public key.
/// `context` is a fresh 32-byte transfer/vault-binding identifier agreed by the
/// caller, not an unauthenticated value supplied by the envelope itself.
pub fn share_dek(
    dek: &[u8; 32],
    recipient: &KemPublicKey,
    sender: &MlDsaSigningKey,
    context: &[u8; 32],
) -> Result<Vec<u8>, Error> {
    let (ciphertext, shared) = recipient.encapsulate()?;
    let mut envelope = Vec::with_capacity(TRANSFER_BYTES);
    envelope.extend_from_slice(MAGIC);
    envelope.extend_from_slice(&VERSION.to_le_bytes());
    envelope.extend_from_slice(&SUITE.to_le_bytes());
    envelope.extend_from_slice(&Sha256::digest(recipient.as_bytes()));
    envelope.extend_from_slice(&Sha256::digest(sender.verifying_key().as_bytes()));
    envelope.extend_from_slice(context);
    let mut nonce = [0; 12];
    OsRng
        .try_fill_bytes(&mut nonce)
        .map_err(|_| Error::Randomness)?;
    envelope.extend_from_slice(&nonce);
    envelope.extend_from_slice(&ciphertext);
    let key = wrapping_key(&shared, &envelope)?;
    let cipher = Aes256Gcm::new_from_slice(&*key).map_err(|_| Error::InvalidInput)?;
    let wrapped = cipher
        .encrypt(
            Nonce::from_slice(&nonce),
            Payload {
                msg: dek,
                aad: &envelope,
            },
        )
        .map_err(|_| Error::Authentication)?;
    envelope.extend_from_slice(&wrapped);
    let signature = sender.sign(&envelope, SIGN_CONTEXT)?;
    envelope.extend_from_slice(&signature);
    Ok(envelope)
}

/// Verify the externally trusted sender, suite, recipient and caller's expected
/// context before decapsulation or releasing a DEK. No embedded key is trusted.
/// This stateless function does not keep a replay database; callers must reject
/// reused contexts when the application requires one-time transfers.
pub fn receive_dek(
    envelope: &[u8],
    recipient: &KemPrivateKey,
    trusted_sender: &MlDsaVerifyingKey,
    expected_context: &[u8; 32],
) -> Result<SharedSecret, Error> {
    if envelope.len() != TRANSFER_BYTES {
        return Err(Error::InvalidInput);
    }
    if &envelope[..8] != MAGIC {
        return Err(Error::InvalidInput);
    }
    if envelope[8..10] != VERSION.to_le_bytes() || envelope[10..12] != SUITE.to_le_bytes() {
        return Err(Error::UnsupportedAlgorithm);
    }
    if envelope[12..44] != Sha256::digest(recipient.public_key().as_bytes())[..]
        || envelope[44..76] != Sha256::digest(trusted_sender.as_bytes())[..]
        || envelope[76..108] != expected_context[..]
    {
        return Err(Error::Authentication);
    }
    trusted_sender.verify(
        &envelope[..UNSIGNED_BYTES],
        SIGN_CONTEXT,
        &envelope[UNSIGNED_BYTES..],
    )?;
    let shared = recipient.decapsulate(&envelope[HEADER_BYTES..PREFIX_BYTES])?;
    let key = wrapping_key(&shared, &envelope[..PREFIX_BYTES])?;
    let cipher = Aes256Gcm::new_from_slice(&*key).map_err(|_| Error::InvalidInput)?;
    let plaintext = Zeroizing::new(
        cipher
            .decrypt(
                Nonce::from_slice(&envelope[108..120]),
                Payload {
                    msg: &envelope[PREFIX_BYTES..UNSIGNED_BYTES],
                    aad: &envelope[..PREFIX_BYTES],
                },
            )
            .map_err(|_| Error::Authentication)?,
    );
    SharedSecret::from_bytes(&plaintext)
}
