//! Standard Argon2id and AES-256-GCM primitives with bounded resource use.

use aes_gcm::{
    Aes256Gcm, KeyInit, Nonce,
    aead::{Aead, Payload},
};
use argon2::{Algorithm, Argon2, Block, Params, Version};
use rand::{RngCore, rngs::OsRng};
use serde::{Deserialize, Serialize};
use thiserror::Error;
use zeroize::{Zeroize, Zeroizing};

pub const KEY_BYTES: usize = 32;
pub const NONCE_BYTES: usize = 12;
pub const SALT_BYTES: usize = 16;
pub const MAX_PASSWORD_BYTES: usize = 65_536;
pub const MAX_CRYPTO_BYTES: usize = 16 * 1024 * 1024;

/// Extension contract. Adding an implementation does not enable it in a file-format policy.
pub trait KeyDerivation {
    type Parameters;
    fn algorithm_id(&self) -> &'static str;
    fn derive_key(
        &self,
        password: &[u8],
        salt: &[u8],
        parameters: Self::Parameters,
    ) -> Result<SecretKey, CryptoError>;
}

/// Extension contract; each concrete algorithm validates its nonce size.
pub trait SymmetricCipher {
    fn algorithm_id(&self) -> &'static str;
    fn nonce_bytes(&self) -> usize;
    fn encrypt(
        &self,
        key: &SecretKey,
        nonce: &[u8],
        aad: &[u8],
        plaintext: &[u8],
    ) -> Result<Vec<u8>, CryptoError>;
    fn decrypt(
        &self,
        key: &SecretKey,
        nonce: &[u8],
        aad: &[u8],
        ciphertext: &[u8],
    ) -> Result<Zeroizing<Vec<u8>>, CryptoError>;
}

pub struct Argon2idKdf;

impl KeyDerivation for Argon2idKdf {
    type Parameters = KdfParams;
    fn algorithm_id(&self) -> &'static str {
        "argon2id-v19"
    }
    fn derive_key(
        &self,
        password: &[u8],
        salt: &[u8],
        parameters: KdfParams,
    ) -> Result<SecretKey, CryptoError> {
        derive_key(
            password,
            salt.try_into()
                .map_err(|_| CryptoError::InvalidParameters)?,
            parameters,
        )
    }
}

pub struct Aes256GcmCipher;

impl SymmetricCipher for Aes256GcmCipher {
    fn algorithm_id(&self) -> &'static str {
        "aes-256-gcm"
    }
    fn nonce_bytes(&self) -> usize {
        NONCE_BYTES
    }
    fn encrypt(
        &self,
        key: &SecretKey,
        nonce: &[u8],
        aad: &[u8],
        plaintext: &[u8],
    ) -> Result<Vec<u8>, CryptoError> {
        encrypt(
            key,
            nonce
                .try_into()
                .map_err(|_| CryptoError::InvalidParameters)?,
            aad,
            plaintext,
        )
    }
    fn decrypt(
        &self,
        key: &SecretKey,
        nonce: &[u8],
        aad: &[u8],
        ciphertext: &[u8],
    ) -> Result<Zeroizing<Vec<u8>>, CryptoError> {
        decrypt(
            key,
            nonce
                .try_into()
                .map_err(|_| CryptoError::InvalidParameters)?,
            aad,
            ciphertext,
        )
    }
}

#[derive(Debug, Error)]
pub enum CryptoError {
    #[error("invalid cryptographic parameters")]
    InvalidParameters,
    #[error("invalid master password input")]
    InvalidPassword,
    #[error("authentication failed")]
    Authentication,
    #[error("cryptographic input exceeds supported size")]
    LimitExceeded,
    #[error("operating system randomness is unavailable")]
    Randomness,
    #[error("cryptographic memory allocation failed")]
    Allocation,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct KdfParams {
    pub memory_kib: u32,
    pub iterations: u32,
    pub parallelism: u32,
}

impl Default for KdfParams {
    fn default() -> Self {
        Self {
            memory_kib: 65_536,
            iterations: 3,
            parallelism: 1,
        }
    }
}

impl KdfParams {
    /// Parser limits, not a password-strength recommendation. New vaults use Default.
    pub fn validate(self) -> Result<(), CryptoError> {
        if !(8192..=131_072).contains(&self.memory_kib)
            || !(1..=10).contains(&self.iterations)
            || !(1..=4).contains(&self.parallelism)
            || self.memory_kib < 8 * self.parallelism
        {
            return Err(CryptoError::InvalidParameters);
        }
        Ok(())
    }
}

pub struct SecretKey(Zeroizing<[u8; KEY_BYTES]>);

impl SecretKey {
    pub fn from_bytes(mut bytes: [u8; KEY_BYTES]) -> Self {
        let key = Self(Zeroizing::new(bytes));
        bytes.zeroize();
        key
    }

    pub fn random() -> Result<Self, CryptoError> {
        let mut key = Self::from_bytes([0; KEY_BYTES]);
        OsRng
            .try_fill_bytes(&mut *key.0)
            .map_err(|_| CryptoError::Randomness)?;
        Ok(key)
    }

    pub fn as_bytes(&self) -> &[u8; KEY_BYTES] {
        &self.0
    }
}

pub fn random_bytes<const N: usize>() -> Result<[u8; N], CryptoError> {
    let mut bytes = [0; N];
    OsRng
        .try_fill_bytes(&mut bytes)
        .map_err(|_| CryptoError::Randomness)?;
    Ok(bytes)
}

pub fn validate_password(password: &[u8]) -> Result<(), CryptoError> {
    if password.is_empty() || password.len() > MAX_PASSWORD_BYTES {
        return Err(CryptoError::InvalidPassword);
    }
    Ok(())
}

pub fn derive_key(
    password: &[u8],
    salt: &[u8; SALT_BYTES],
    config: KdfParams,
) -> Result<SecretKey, CryptoError> {
    validate_password(password)?;
    config.validate()?;
    let params = Params::new(
        config.memory_kib,
        config.iterations,
        config.parallelism,
        Some(KEY_BYTES),
    )
    .map_err(|_| CryptoError::InvalidParameters)?;
    let mut memory = Zeroizing::new(Vec::<Block>::new());
    memory
        .try_reserve_exact(params.block_count())
        .map_err(|_| CryptoError::Allocation)?;
    memory.resize(params.block_count(), Block::default());
    let argon = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut key = SecretKey::from_bytes([0; KEY_BYTES]);
    argon
        .hash_password_into_with_memory(password, salt, &mut *key.0, &mut *memory)
        .map_err(|_| CryptoError::InvalidParameters)?;
    Ok(key)
}

pub fn encrypt(
    key: &SecretKey,
    nonce: &[u8; NONCE_BYTES],
    aad: &[u8],
    plaintext: &[u8],
) -> Result<Vec<u8>, CryptoError> {
    if plaintext.len() > MAX_CRYPTO_BYTES || aad.len() > MAX_CRYPTO_BYTES {
        return Err(CryptoError::LimitExceeded);
    }
    let cipher =
        Aes256Gcm::new_from_slice(key.as_bytes()).map_err(|_| CryptoError::InvalidParameters)?;
    cipher
        .encrypt(
            Nonce::from_slice(nonce),
            Payload {
                msg: plaintext,
                aad,
            },
        )
        .map_err(|_| CryptoError::Authentication)
}

pub fn decrypt(
    key: &SecretKey,
    nonce: &[u8; NONCE_BYTES],
    aad: &[u8],
    ciphertext: &[u8],
) -> Result<Zeroizing<Vec<u8>>, CryptoError> {
    if ciphertext.len() < 16
        || ciphertext.len() > MAX_CRYPTO_BYTES + 16
        || aad.len() > MAX_CRYPTO_BYTES
    {
        return Err(CryptoError::LimitExceeded);
    }
    let cipher =
        Aes256Gcm::new_from_slice(key.as_bytes()).map_err(|_| CryptoError::InvalidParameters)?;
    cipher
        .decrypt(
            Nonce::from_slice(nonce),
            Payload {
                msg: ciphertext,
                aad,
            },
        )
        .map(Zeroizing::new)
        .map_err(|_| CryptoError::Authentication)
}
