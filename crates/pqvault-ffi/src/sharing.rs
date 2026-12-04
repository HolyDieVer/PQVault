//! Signed encrypted vault transfer. Sender trust and identity enrollment belong to callers.

use std::io::{self, Write};

use pqvault_core::Vault;
use pqvault_crypto::{SecretKey, decrypt, encrypt, random_bytes};
use pqvault_pqc::{
    KemPrivateKey, KemPublicKey, MlDsaSigningKey, MlDsaVerifyingKey, TRANSFER_BYTES, receive_dek,
    share_dek,
};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::Error;

const HEADER: usize = 36;
const MAX_PLAINTEXT: usize = 16 * 1024 * 1024;
const MAGIC: &[u8; 8] = b"PQSHARE\0";

struct BoundedWriter(Zeroizing<Vec<u8>>);

impl BoundedWriter {
    fn new() -> Result<Self, Error> {
        let mut bytes = Zeroizing::new(Vec::new());
        bytes
            .try_reserve_exact(MAX_PLAINTEXT)
            .map_err(|_| Error::Limit)?;
        Ok(Self(bytes))
    }
}

impl Write for BoundedWriter {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if buf.len() > MAX_PLAINTEXT - self.0.len() {
            return Err(io::Error::other("Vault size limit"));
        }
        self.0.extend_from_slice(buf);
        Ok(buf.len())
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn binding(context: &[u8; 32], header: &[u8], ciphertext: &[u8]) -> [u8; 32] {
    let mut hash = Sha256::new();
    hash.update(b"pqvault/vault-transfer/v1\0");
    hash.update(context);
    hash.update(header);
    hash.update(Sha256::digest(ciphertext));
    hash.finalize().into()
}

pub(crate) fn export(
    vault: &Vault,
    recipient: &KemPublicKey,
    sender: &MlDsaSigningKey,
    context: &[u8; 32],
) -> Result<Vec<u8>, Error> {
    vault.validate().map_err(|_| Error::InvalidInput)?;
    let mut plaintext = BoundedWriter::new()?;
    serde_json::to_writer(&mut plaintext, vault).map_err(|_| Error::Limit)?;
    let dek = SecretKey::random().map_err(|_| Error::Internal)?;
    let nonce = random_bytes::<12>().map_err(|_| Error::Internal)?;
    let mut header = Vec::with_capacity(HEADER);
    header.extend_from_slice(MAGIC);
    header.extend_from_slice(&1u16.to_le_bytes());
    header.extend_from_slice(&1u16.to_le_bytes());
    header.extend_from_slice(&nonce);
    header.extend_from_slice(&(TRANSFER_BYTES as u32).to_le_bytes());
    header.extend_from_slice(&((plaintext.0.len() + 16) as u64).to_le_bytes());
    let ciphertext = encrypt(&dek, &nonce, &header, &plaintext.0).map_err(|_| Error::Crypto)?;
    let wrapped = share_dek(
        dek.as_bytes(),
        recipient,
        sender,
        &binding(context, &header, &ciphertext),
    )
    .map_err(|_| Error::Crypto)?;
    header.extend_from_slice(&wrapped);
    header.extend_from_slice(&ciphertext);
    Ok(header)
}

pub(crate) fn import(
    file: &[u8],
    recipient: &KemPrivateKey,
    sender: &MlDsaVerifyingKey,
    context: &[u8; 32],
) -> Result<Vault, Error> {
    if file.len() < HEADER + TRANSFER_BYTES + 16
        || file.len() > HEADER + TRANSFER_BYTES + MAX_PLAINTEXT + 16
    {
        return Err(Error::Limit);
    }
    if &file[..8] != MAGIC
        || file[8..10] != 1u16.to_le_bytes()
        || file[10..12] != 1u16.to_le_bytes()
    {
        return Err(Error::InvalidInput);
    }
    let nonce: [u8; 12] = file[12..24].try_into().map_err(|_| Error::InvalidInput)?;
    let wrapped_len =
        u32::from_le_bytes(file[24..28].try_into().map_err(|_| Error::InvalidInput)?) as usize;
    let cipher_len = u64::from_le_bytes(file[28..36].try_into().map_err(|_| Error::InvalidInput)?);
    if wrapped_len != TRANSFER_BYTES || cipher_len != (file.len() - HEADER - TRANSFER_BYTES) as u64
    {
        return Err(Error::InvalidInput);
    }
    let ciphertext = &file[HEADER + TRANSFER_BYTES..];
    let dek = receive_dek(
        &file[HEADER..HEADER + TRANSFER_BYTES],
        recipient,
        sender,
        &binding(context, &file[..HEADER], ciphertext),
    )
    .map_err(|_| Error::Crypto)?;
    let key = SecretKey::from_bytes(*dek.as_bytes());
    let plaintext =
        decrypt(&key, &nonce, &file[..HEADER], ciphertext).map_err(|_| Error::Crypto)?;
    let vault: Vault = serde_json::from_slice(&plaintext).map_err(|_| Error::InvalidInput)?;
    vault.validate().map_err(|_| Error::InvalidInput)?;
    Ok(vault)
}
