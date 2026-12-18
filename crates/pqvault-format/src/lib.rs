//! Bounded local vault v2 and separate password-encrypted owner-key packages.
//! Every model save requires the owner's signed post-quantum KEM–DEM envelope.

mod owner_keys;
mod pqc;

use pqvault_crypto::CryptoError;
use std::io::{self, Write};
use thiserror::Error;
use zeroize::Zeroizing;

pub use owner_keys::{OwnerKeys, open_owner_keys};
pub use pqc::{MAX_PQC_FILE_BYTES, PqcHeader, inspect_pqc_header, open_pqc, seal_pqc};
pub use pqvault_crypto::KdfParams;

pub const MAGIC: &[u8; 8] = b"PQVAULT\0";
pub const FORMAT_VERSION: u16 = 2;
pub const MAX_VAULT_BYTES: usize = 16 * 1024 * 1024;

#[derive(Debug, Error)]
pub enum FormatError {
    #[error("unsupported vault format or algorithm")]
    Unsupported,
    #[error("malformed vault file")]
    Malformed,
    #[error("vault exceeds supported size")]
    LimitExceeded,
    #[error("invalid vault model")]
    InvalidModel,
    #[error(transparent)]
    Crypto(#[from] CryptoError),
    #[error(transparent)]
    Pqc(#[from] pqvault_pqc::Error),
}

struct BoundedSecretWriter(Zeroizing<Vec<u8>>);

impl BoundedSecretWriter {
    fn new() -> Result<Self, FormatError> {
        // Reserve once so growth never leaves freed copies of plaintext behind.
        let mut buffer = Zeroizing::new(Vec::new());
        buffer
            .try_reserve_exact(MAX_VAULT_BYTES)
            .map_err(|_| FormatError::LimitExceeded)?;
        Ok(Self(buffer))
    }
}

impl Write for BoundedSecretWriter {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if self
            .0
            .len()
            .checked_add(buf.len())
            .is_none_or(|len| len > MAX_VAULT_BYTES)
        {
            return Err(io::Error::other("vault exceeds supported size"));
        }
        self.0.extend_from_slice(buf);
        Ok(buf.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}
