//! Bounded Rust-owned owner keys. A main-session attempt always consumes its key.

use std::collections::HashMap;

use pqvault_core::Vault;
use pqvault_format::{KdfParams, MAX_PQC_FILE_BYTES, OwnerKeys, open_owner_keys, open_pqc};

use crate::{Error, SessionStore, validate_password};

const MAX_KEYS: usize = 8;
pub(crate) const KEY_PACKAGE_BYTES: usize = 320;

#[derive(Default)]
pub(crate) struct KeyStore {
    keys: HashMap<i64, OwnerKeys>,
}

impl KeyStore {
    pub(crate) fn contains(&self, handle: i64) -> bool {
        self.keys.contains_key(&handle)
    }

    pub(crate) fn clear(&mut self) {
        self.keys.clear();
    }
}

impl SessionStore {
    pub fn pqc_create_keys(&self, password: &[u8]) -> Result<Vec<u8>, Error> {
        validate_password(password)?;
        OwnerKeys::generate()
            .and_then(|keys| keys.seal_package(password, KdfParams::default()))
            .map_err(|_| Error::Crypto)
    }

    pub fn pqc_unlock_keys(&mut self, bytes: &[u8], password: &[u8]) -> Result<i64, Error> {
        validate_password(password)?;
        if bytes.len() != KEY_PACKAGE_BYTES {
            return Err(Error::InvalidInput);
        }
        if self.keys.keys.len() >= MAX_KEYS {
            return Err(Error::Limit);
        }
        let keys = open_owner_keys(bytes, password).map_err(|_| Error::Crypto)?;
        let handle = self.new_handle()?;
        self.keys.keys.insert(handle, keys);
        Ok(handle)
    }

    pub fn pqc_key_fingerprints(&self, handle: i64) -> Result<[u8; 64], Error> {
        self.keys
            .keys
            .get(&handle)
            .map(OwnerKeys::fingerprints)
            .ok_or(Error::Locked)
    }

    pub fn pqc_close_keys(&mut self, handle: i64) -> Result<(), Error> {
        self.keys.keys.remove(&handle).ok_or(Error::Locked)?;
        Ok(())
    }

    /// Deferred JNI input errors are evaluated only after the owner is removed.
    /// Dropping the owner on every error closes its private keys.
    pub(crate) fn with_keys<T>(
        &mut self,
        handle: i64,
        f: impl FnOnce(&mut Self, OwnerKeys) -> Result<T, Error>,
    ) -> Result<T, Error> {
        let keys = self.keys.keys.remove(&handle).ok_or(Error::Locked)?;
        f(self, keys)
    }

    pub fn create(&mut self, key_handle: i64) -> Result<i64, Error> {
        self.with_keys(key_handle, |store, keys| {
            store.insert(Vault::default(), keys)
        })
    }

    pub fn unlock(&mut self, bytes: &[u8], key_handle: i64) -> Result<i64, Error> {
        self.with_keys(key_handle, |store, keys| store.unlock_owner(bytes, keys))
    }

    pub(crate) fn unlock_owner(&mut self, bytes: &[u8], keys: OwnerKeys) -> Result<i64, Error> {
        if bytes.len() > MAX_PQC_FILE_BYTES {
            return Err(Error::Limit);
        }
        self.check_session_capacity()?;
        let vault = open_pqc(bytes, &keys).map_err(|_| Error::Crypto)?;
        self.insert(vault, keys)
    }
}
