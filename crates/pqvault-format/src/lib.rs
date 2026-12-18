//! PQVault binary format v1. All header fields and wrapped keys are authenticated.

mod owner_keys;

use pqvault_core::Vault;
use pqvault_crypto::{
    CryptoError, SecretKey, decrypt, derive_key, encrypt, random_bytes, validate_password,
};
use std::io::{self, Write};
use thiserror::Error;
use zeroize::Zeroizing;

pub use owner_keys::{OwnerKeys, open_owner_keys};
pub use pqvault_crypto::KdfParams;

pub const MAGIC: &[u8; 8] = b"PQVAULT\0";
pub const FORMAT_VERSION: u16 = 1;
pub const BASE_HEADER_BYTES: usize = 80;
pub const HEADER_BYTES: usize = 128;
pub const MAX_VAULT_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_FILE_BYTES: usize = HEADER_BYTES + MAX_VAULT_BYTES + 16;
pub const BIOMETRIC_MATERIAL_BYTES: usize = 96;
const KEY_CONTEXT_BYTES: usize = 48;
const BIOMETRIC_PREFIX: &[u8; 16] = b"PQBIOKEY\x01\x00\x01\x00\x01\x00\x01\x00";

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

#[derive(Clone, Debug)]
pub struct Header {
    pub params: KdfParams,
    pub salt: [u8; 16],
    pub wrapping_nonce: [u8; 12],
    pub payload_nonce: [u8; 12],
    pub payload_bytes: usize,
}

pub fn inspect_header(file: &[u8]) -> Result<Header, FormatError> {
    if file.len() > MAX_FILE_BYTES {
        return Err(FormatError::LimitExceeded);
    }
    if file.len() < HEADER_BYTES + 16 || &file[..8] != MAGIC {
        return Err(FormatError::Malformed);
    }
    // v1: format, scheme, AES-256-GCM, Argon2id, no KEM, no signature.
    for (offset, expected) in [
        (8, FORMAT_VERSION),
        (10, 1),
        (12, 1),
        (14, 1),
        (16, 0),
        (18, 0),
    ] {
        let actual = u16::from_le_bytes(
            file[offset..offset + 2]
                .try_into()
                .map_err(|_| FormatError::Malformed)?,
        );
        if actual != expected {
            return Err(FormatError::Unsupported);
        }
    }
    let params = KdfParams {
        memory_kib: read_u32(file, 20)?,
        iterations: read_u32(file, 24)?,
        parallelism: read_u32(file, 28)?,
    };
    params.validate()?;
    let payload_bytes = usize::try_from(u64::from_le_bytes(
        file[72..80]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    ))
    .map_err(|_| FormatError::LimitExceeded)?;
    if !(16..=MAX_VAULT_BYTES + 16).contains(&payload_bytes) {
        return Err(FormatError::LimitExceeded);
    }
    if HEADER_BYTES.checked_add(payload_bytes) != Some(file.len()) {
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
    Ok(Header {
        params,
        salt: file[32..48]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
        wrapping_nonce,
        payload_nonce,
        payload_bytes,
    })
}

fn read_u32(file: &[u8], offset: usize) -> Result<u32, FormatError> {
    Ok(u32::from_le_bytes(
        file[offset..offset + 4]
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    ))
}

pub fn seal(vault: &Vault, password: &[u8], params: KdfParams) -> Result<Vec<u8>, FormatError> {
    VaultKey::new(password, params)?.seal(vault)
}

/// Password-equivalent working key, never serialized or cloned. Dropping it wipes the KEK.
/// Retaining its salt/KDF context allows v1 saves without retaining the master password.
pub struct VaultKey {
    kek: SecretKey,
    salt: [u8; 16],
    params: KdfParams,
}

impl VaultKey {
    pub fn new(password: &[u8], params: KdfParams) -> Result<Self, FormatError> {
        validate_password(password)?;
        params.validate()?;
        let salt = random_bytes::<16>()?;
        let kek = derive_key(password, &salt, params)?;
        Ok(Self { kek, salt, params })
    }

    /// Fresh DEK and nonces; rebuild BOTH authenticated headers for the new payload length.
    pub fn seal(&self, vault: &Vault) -> Result<Vec<u8>, FormatError> {
        let dek = SecretKey::random()?;
        seal_with_dek(vault, self, &dek)
    }
}

fn seal_with_dek(vault: &Vault, key: &VaultKey, dek: &SecretKey) -> Result<Vec<u8>, FormatError> {
    vault.validate().map_err(|_| FormatError::InvalidModel)?;
    // Keep serialization bounded while writing, not only after allocating it.
    let mut plaintext = BoundedSecretWriter::new()?;
    serde_json::to_writer(&mut plaintext, vault).map_err(|_| FormatError::LimitExceeded)?;
    let wrapping_nonce = random_bytes::<12>()?;
    let mut payload_nonce = random_bytes::<12>()?;
    while payload_nonce == wrapping_nonce {
        payload_nonce = random_bytes::<12>()?;
    }
    let mut header = Vec::with_capacity(HEADER_BYTES);
    header.extend_from_slice(MAGIC);
    for id in [FORMAT_VERSION, 1, 1, 1, 0, 0] {
        header.extend_from_slice(&id.to_le_bytes());
    }
    for cost in [
        key.params.memory_kib,
        key.params.iterations,
        key.params.parallelism,
    ] {
        header.extend_from_slice(&cost.to_le_bytes());
    }
    header.extend_from_slice(&key.salt);
    header.extend_from_slice(&wrapping_nonce);
    header.extend_from_slice(&payload_nonce);
    header.extend_from_slice(&((plaintext.0.len() + 16) as u64).to_le_bytes());
    let wrapped = encrypt(&key.kek, &wrapping_nonce, &header, dek.as_bytes())?;
    header.extend_from_slice(&wrapped);
    let ciphertext = encrypt(dek, &payload_nonce, &header, &plaintext.0)?;
    header.extend_from_slice(&ciphertext);
    Ok(header)
}

pub fn open(file: &[u8], password: &[u8]) -> Result<Vault, FormatError> {
    open_with_keys(file, password).map(|(vault, _, _)| vault)
}

/// Releases the working key only after header, payload and model validation succeed.
pub fn open_session(file: &[u8], password: &[u8]) -> Result<(Vault, VaultKey), FormatError> {
    open_with_keys(file, password).map(|(vault, _, key)| (vault, key))
}

/// Temporary password-equivalent material, only after authenticating the current
/// session's key context and completely reopening the file with a fresh master.
pub fn biometric_material(
    file: &[u8],
    password: &[u8],
    expected_key: &VaultKey,
) -> Result<Zeroizing<Vec<u8>>, FormatError> {
    let header = inspect_header(file)?;
    if header.salt != expected_key.salt || header.params != expected_key.params {
        return Err(CryptoError::Authentication.into());
    }
    // Matching public context alone is insufficient: authenticate the wrapper
    // under the current session's KEK before doing fresh password derivation.
    drop(unwrap_dek(file, &header, &expected_key.kek)?);
    if password.is_empty() || password.len() > 1024 {
        return Err(CryptoError::InvalidPassword.into());
    }
    let (_, key) = open_session(file, password)?;
    let mut material = Zeroizing::new(vec![0; BIOMETRIC_MATERIAL_BYTES]);
    material[..16].copy_from_slice(BIOMETRIC_PREFIX);
    material[16..64].copy_from_slice(&file[..KEY_CONTEXT_BYTES]);
    material[64..].copy_from_slice(key.kek.as_bytes());
    Ok(material)
}

/// Registers no state; returns the model and key only after both existing v1
/// AEAD layers and bounded model validation succeed.
pub fn open_biometric_session(
    file: &[u8],
    material: &[u8],
) -> Result<(Vault, VaultKey), FormatError> {
    if material.len() != BIOMETRIC_MATERIAL_BYTES {
        return Err(FormatError::Malformed);
    }
    if &material[..16] != BIOMETRIC_PREFIX {
        return Err(FormatError::Unsupported);
    }
    let header = inspect_header(file)?;
    if material[16..64] != file[..KEY_CONTEXT_BYTES] {
        return Err(CryptoError::Authentication.into());
    }
    let mut raw_key = Zeroizing::new([0; 32]);
    raw_key.copy_from_slice(&material[64..]);
    let kek = SecretKey::from_bytes(*raw_key);
    let (vault, _) = open_authenticated(file, &header, &kek)?;
    Ok((
        vault,
        VaultKey {
            kek,
            salt: header.salt,
            params: header.params,
        },
    ))
}

fn open_with_keys(
    file: &[u8],
    password: &[u8],
) -> Result<(Vault, SecretKey, VaultKey), FormatError> {
    validate_password(password)?;
    let header = inspect_header(file)?;
    let kek = derive_key(password, &header.salt, header.params)?;
    let (vault, dek) = open_authenticated(file, &header, &kek)?;
    Ok((
        vault,
        dek,
        VaultKey {
            kek,
            salt: header.salt,
            params: header.params,
        },
    ))
}

fn unwrap_dek(file: &[u8], header: &Header, kek: &SecretKey) -> Result<SecretKey, FormatError> {
    let dek_bytes = decrypt(
        kek,
        &header.wrapping_nonce,
        &file[..BASE_HEADER_BYTES],
        &file[BASE_HEADER_BYTES..HEADER_BYTES],
    )?;
    Ok(SecretKey::from_bytes(
        dek_bytes
            .as_slice()
            .try_into()
            .map_err(|_| FormatError::Malformed)?,
    ))
}

// Shared by the original password reader and the biometric material reader.
// The caller must already have validated the bounded v1 header.
fn open_authenticated(
    file: &[u8],
    header: &Header,
    kek: &SecretKey,
) -> Result<(Vault, SecretKey), FormatError> {
    let dek = unwrap_dek(file, header, kek)?;
    let plaintext = decrypt(
        &dek,
        &header.payload_nonce,
        &file[..HEADER_BYTES],
        &file[HEADER_BYTES..],
    )?;
    let vault: Vault = serde_json::from_slice(&plaintext).map_err(|_| FormatError::InvalidModel)?;
    vault.validate().map_err(|_| FormatError::InvalidModel)?;
    Ok((vault, dek))
}

/// Returns a new file; the caller must keep a backup and perform an atomic replacement.
/// Preserves the DEK, with a fresh salt and fresh nonces; reencrypts the authenticated body.
pub fn change_password(
    file: &[u8],
    old_password: &[u8],
    new_password: &[u8],
) -> Result<Vec<u8>, FormatError> {
    validate_password(new_password)?;
    let header = inspect_header(file)?;
    let (vault, dek, _) = open_with_keys(file, old_password)?;
    let key = VaultKey::new(new_password, header.params)?;
    seal_with_dek(&vault, &key, &dek)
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
