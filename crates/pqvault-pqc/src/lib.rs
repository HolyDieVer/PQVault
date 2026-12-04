//! Final-standard PQC primitives and a signed, bounded DEK-transfer prototype.
//!
//! ML-KEM is not used for password-based local vault unlocking. Both selected
//! RustCrypto PQC implementations are unaudited; application protocol review
//! and independent security audit are required before using real secrets.

mod kem;
mod signature;
mod transfer;
#[cfg(test)]
mod vector_tests;

pub use kem::{KEM_CIPHERTEXT_BYTES, KEM_PUBLIC_KEY_BYTES, KemPrivateKey, KemPublicKey};
pub use signature::{
    MlDsaSigningKey, MlDsaVerifyingKey, SIGNATURE_BYTES, SIGNATURE_PUBLIC_KEY_BYTES,
};
pub use transfer::{TRANSFER_BYTES, receive_dek, share_dek};

use std::fmt;
use thiserror::Error;
use zeroize::Zeroizing;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum Error {
    #[error("Invalid cryptographic key")]
    InvalidKey,
    #[error("Invalid cryptographic input")]
    InvalidInput,
    #[error("Cryptographic authentication failed")]
    Authentication,
    #[error("Operating system randomness unavailable")]
    Randomness,
    #[error("Unsupported cryptographic algorithm")]
    UnsupportedAlgorithm,
}

/// Zeroized 32-byte secret; Debug never exposes its contents.
pub struct SharedSecret(Zeroizing<[u8; 32]>);

impl SharedSecret {
    pub fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }

    pub(crate) fn from_bytes(bytes: &[u8]) -> Result<Self, Error> {
        let mut secret = Zeroizing::new([0; 32]);
        if bytes.len() != secret.len() {
            return Err(Error::InvalidInput);
        }
        secret.copy_from_slice(bytes);
        Ok(Self(secret))
    }
}

impl fmt::Debug for SharedSecret {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("SharedSecret([REDACTED])")
    }
}

/// Separate extension interface. No hybrid combiner is implemented implicitly.
pub trait HybridKeyExchange {
    fn exchange(&self, classical_input: &[u8], pq_input: &[u8]) -> Result<SharedSecret, Error>;
}

pub struct UnsupportedHybrid;
impl HybridKeyExchange for UnsupportedHybrid {
    fn exchange(&self, _classical_input: &[u8], _pq_input: &[u8]) -> Result<SharedSecret, Error> {
        Err(Error::UnsupportedAlgorithm)
    }
}

/// SLH-DSA (FIPS205) has its own interface, independent from ML-DSA.
pub trait SlhDsaSignature {
    fn sign(&self, private_key: &[u8], message: &[u8]) -> Result<Vec<u8>, Error>;
    fn verify(&self, public_key: &[u8], message: &[u8], signature: &[u8]) -> Result<(), Error>;
}

pub struct UnsupportedSlhDsa;
impl SlhDsaSignature for UnsupportedSlhDsa {
    fn sign(&self, _private_key: &[u8], _message: &[u8]) -> Result<Vec<u8>, Error> {
        Err(Error::UnsupportedAlgorithm)
    }
    fn verify(&self, _public_key: &[u8], _message: &[u8], _signature: &[u8]) -> Result<(), Error> {
        Err(Error::UnsupportedAlgorithm)
    }
}
