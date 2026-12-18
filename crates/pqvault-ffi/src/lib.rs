//! Bounded native sessions and the Android JNI boundary. Never log secrets.

mod pqc_sessions;
mod sharing;

use std::{
    collections::HashMap,
    panic::{AssertUnwindSafe, catch_unwind},
    sync::{Mutex, OnceLock},
};

use jni::{
    JNIEnv,
    objects::{JByteArray, JObject, JString},
    sys::{jbyteArray, jint, jlong, jstring},
};
use pqc_sessions::{KEY_PACKAGE_BYTES, KeyStore};
use pqvault_core::{Category, Entry, Vault};
use pqvault_format::{MAX_PQC_FILE_BYTES, OwnerKeys, seal_pqc};
use pqvault_pqc::{KemPrivateKey, KemPublicKey, MlDsaSigningKey, MlDsaVerifyingKey};
use rand::{RngCore, rngs::OsRng};
use serde::Serialize;
use thiserror::Error;
use zeroize::Zeroizing;

const MAX_PASSWORD: usize = 1024;
const MAX_JSON: usize = 1_048_576;
const MAX_CATEGORY_JSON: usize = 4096;
const MAX_SESSIONS: usize = 8;

#[derive(Debug, Error)]
pub enum Error {
    #[error("Invalid input")]
    InvalidInput,
    #[error("Vault is locked or entry is unavailable")]
    Locked,
    #[error("Resource limit exceeded")]
    Limit,
    #[error("Cannot unlock or save vault")]
    Crypto,
    #[error("Native operation failed")]
    Internal,
}

struct Session {
    vault: Vault,
    keys: OwnerKeys,
}

#[derive(Default)]
pub struct SessionStore {
    sessions: HashMap<i64, Session>,
    keys: KeyStore,
}

#[derive(Serialize)]
struct Summary<'a> {
    id: &'a str,
    title: &'a str,
    username: &'a str,
    url: &'a str,
    notes: &'a str,
    category: &'a Option<String>,
    icon_id: &'a str,
    created_at: u64,
    modified_at: u64,
}

impl SessionStore {
    pub fn share(
        &self,
        handle: i64,
        recipient: &KemPublicKey,
        sender: &MlDsaSigningKey,
        context: &[u8; 32],
    ) -> Result<Vec<u8>, Error> {
        sharing::export(&self.session(handle)?.vault, recipient, sender, context)
    }

    pub fn receive_share(
        &mut self,
        bytes: &[u8],
        recipient: &KemPrivateKey,
        sender: &MlDsaVerifyingKey,
        context: &[u8; 32],
        destination_key_handle: i64,
    ) -> Result<i64, Error> {
        self.with_keys(destination_key_handle, |store, keys| {
            store.receive_share_owner(bytes, recipient, sender, context, keys)
        })
    }

    fn receive_share_owner(
        &mut self,
        bytes: &[u8],
        recipient: &KemPrivateKey,
        sender: &MlDsaVerifyingKey,
        context: &[u8; 32],
        keys: OwnerKeys,
    ) -> Result<i64, Error> {
        self.check_session_capacity()?;
        let vault = sharing::import(bytes, recipient, sender, context)?;
        self.insert(vault, keys)
    }

    fn check_session_capacity(&self) -> Result<(), Error> {
        if self.sessions.len() >= MAX_SESSIONS {
            return Err(Error::Limit);
        }
        Ok(())
    }

    fn new_handle(&self) -> Result<i64, Error> {
        for _ in 0..16 {
            let mut bytes = [0u8; 8];
            OsRng
                .try_fill_bytes(&mut bytes)
                .map_err(|_| Error::Internal)?;
            let handle = i64::from_le_bytes(bytes) & i64::MAX;
            if handle > 0 && !self.sessions.contains_key(&handle) && !self.keys.contains(handle) {
                return Ok(handle);
            }
        }
        Err(Error::Internal)
    }

    fn insert(&mut self, vault: Vault, keys: OwnerKeys) -> Result<i64, Error> {
        self.check_session_capacity()?;
        let handle = self.new_handle()?;
        self.sessions.insert(handle, Session { vault, keys });
        Ok(handle)
    }

    fn session(&self, handle: i64) -> Result<&Session, Error> {
        self.sessions.get(&handle).ok_or(Error::Locked)
    }

    fn session_mut(&mut self, handle: i64) -> Result<&mut Session, Error> {
        self.sessions.get_mut(&handle).ok_or(Error::Locked)
    }

    pub fn snapshot(&self, handle: i64) -> Result<String, Error> {
        let vault = &self.session(handle)?.vault;
        let entries: Vec<_> = vault
            .entries
            .iter()
            .map(|e| Summary {
                id: &e.id,
                title: &e.title,
                username: &e.username,
                url: &e.url,
                notes: &e.notes,
                category: &e.category,
                icon_id: &e.icon_id,
                created_at: e.created_at,
                modified_at: e.modified_at,
            })
            .collect();
        #[derive(Serialize)]
        struct Snapshot<'a> {
            entries: Vec<Summary<'a>>,
            categories: &'a [Category],
        }
        serde_json::to_string(&Snapshot {
            entries,
            categories: &vault.categories,
        })
        .map_err(|_| Error::Internal)
    }

    pub fn upsert(&mut self, handle: i64, json: &str) -> Result<(), Error> {
        if json.len() > MAX_JSON {
            return Err(Error::Limit);
        }
        let entry: Entry = serde_json::from_str(json).map_err(|_| Error::InvalidInput)?;
        self.session_mut(handle)?
            .vault
            .upsert(entry)
            .map_err(|_| Error::InvalidInput)?;
        Ok(())
    }

    pub fn upsert_category(&mut self, handle: i64, json: &str) -> Result<(), Error> {
        if json.len() > MAX_CATEGORY_JSON {
            return Err(Error::Limit);
        }
        let category: Category = serde_json::from_str(json).map_err(|_| Error::InvalidInput)?;
        self.session_mut(handle)?
            .vault
            .upsert_category(category)
            .map_err(|_| Error::InvalidInput)
    }

    pub fn remove(&mut self, handle: i64, id: &str) -> Result<(), Error> {
        self.session_mut(handle)?
            .vault
            .remove(id)
            .map_err(|_| Error::Locked)?;
        Ok(())
    }

    pub fn reveal(&self, handle: i64, id: &str) -> Result<Zeroizing<Vec<u8>>, Error> {
        let entry = self.session(handle)?.vault.entry(id).ok_or(Error::Locked)?;
        Ok(Zeroizing::new(entry.password.as_bytes().to_vec()))
    }

    pub fn add_category(&mut self, handle: i64, name: &str) -> Result<String, Error> {
        let name = name.trim();
        if name.is_empty() || name.len() > 256 {
            return Err(Error::InvalidInput);
        }
        let vault = &mut self.session_mut(handle)?.vault;
        if let Some(category) = vault.categories.iter().find(|c| c.name == name) {
            return Ok(category.id.clone());
        }
        let id = uuid::Uuid::new_v4().to_string();
        vault
            .add_category(Category {
                id: id.clone(),
                name: name.to_owned(),
                icon_id: "folder".into(),
            })
            .map_err(|_| Error::InvalidInput)?;
        Ok(id)
    }

    pub fn save(&self, handle: i64) -> Result<Vec<u8>, Error> {
        let session = self.session(handle)?;
        seal_pqc(&session.vault, &session.keys).map_err(|_| Error::Crypto)
    }

    pub fn close(&mut self, handle: i64) -> Result<(), Error> {
        self.sessions.remove(&handle).ok_or(Error::Locked)?;
        Ok(())
    }
}

fn validate_password(password: &[u8]) -> Result<(), Error> {
    if password.is_empty() || password.len() > MAX_PASSWORD {
        return Err(Error::InvalidInput);
    }
    Ok(())
}

fn global() -> &'static Mutex<SessionStore> {
    static STORE: OnceLock<Mutex<SessionStore>> = OnceLock::new();
    STORE.get_or_init(|| Mutex::new(SessionStore::default()))
}

fn with_store<T>(f: impl FnOnce(&mut SessionStore) -> Result<T, Error>) -> Result<T, Error> {
    let store = global();
    match store.lock() {
        Ok(mut guard) => f(&mut guard),
        Err(poisoned) => {
            let mut guard = poisoned.into_inner();
            guard.sessions.clear();
            guard.keys.clear();
            store.clear_poison();
            Err(Error::Internal)
        }
    }
}

fn boundary<T: Default>(
    env: &mut JNIEnv<'_>,
    f: impl FnOnce(&mut JNIEnv<'_>) -> Result<T, Error>,
) -> T {
    let result = catch_unwind(AssertUnwindSafe(|| f(env))).unwrap_or(Err(Error::Internal));
    match result {
        Ok(value) => value,
        Err(error) => {
            let class = if matches!(error, Error::InvalidInput | Error::Limit) {
                "java/lang/IllegalArgumentException"
            } else {
                "java/lang/IllegalStateException"
            };
            let _ = env.throw_new(class, error.to_string());
            T::default()
        }
    }
}

fn read_bytes(env: &JNIEnv<'_>, array: &JByteArray<'_>, cap: usize) -> Result<Vec<u8>, Error> {
    let len = env
        .get_array_length(array)
        .map_err(|_| Error::InvalidInput)? as usize;
    if len > cap {
        return Err(Error::Limit);
    }
    env.convert_byte_array(array)
        .map_err(|_| Error::InvalidInput)
}

fn read_password(env: &JNIEnv<'_>, array: &JByteArray<'_>) -> Result<Zeroizing<Vec<u8>>, Error> {
    read_secret(env, array, 1, MAX_PASSWORD)
}

fn read_secret(
    env: &JNIEnv<'_>,
    array: &JByteArray<'_>,
    min: usize,
    max: usize,
) -> Result<Zeroizing<Vec<u8>>, Error> {
    let len = env
        .get_array_length(array)
        .map_err(|_| Error::InvalidInput)?;
    // Copy only bounded secrets. Even rejected oversized inputs must be wiped,
    // and wiping must never allocate scratch proportional to the input length.
    let bytes = if (min..=max).contains(&(len as usize)) {
        env.convert_byte_array(array)
            .map(Zeroizing::new)
            .map_err(|_| Error::InvalidInput)
    } else {
        Err(Error::InvalidInput)
    };
    let zeros = [0i8; 1024];
    let mut offset = 0;
    while offset < len {
        let chunk = (len - offset).min(zeros.len() as i32);
        env.set_byte_array_region(array, offset, &zeros[..chunk as usize])
            .map_err(|_| Error::InvalidInput)?;
        offset += chunk;
    }
    bytes
}

fn read_string(
    env: &mut JNIEnv<'_>,
    value: &JString<'_>,
    cap: usize,
) -> Result<Zeroizing<String>, Error> {
    let len = env
        .call_method(value, "length", "()I", &[])
        .and_then(|v| v.i())
        .map_err(|_| Error::InvalidInput)?;
    if len < 0 || len as usize > cap {
        return Err(Error::Limit);
    }
    let string: String = env
        .get_string(value)
        .map_err(|_| Error::InvalidInput)?
        .into();
    let string = Zeroizing::new(string);
    if string.len() > cap {
        return Err(Error::Limit);
    }
    Ok(string)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_pqcCreateKeys(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    password: JByteArray<'_>,
) -> jbyteArray {
    boundary(&mut env, |env| {
        let password = read_password(env, &password)?;
        let package = with_store(|s| s.pqc_create_keys(&password))?;
        Ok(env
            .byte_array_from_slice(&package)
            .map_err(|_| Error::Internal)?
            .into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_pqcUnlockKeys(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    data: JByteArray<'_>,
    password: JByteArray<'_>,
) -> jlong {
    boundary(&mut env, |env| {
        let password = read_password(env, &password)?;
        let data = read_bytes(env, &data, KEY_PACKAGE_BYTES)?;
        with_store(|s| s.pqc_unlock_keys(&data, &password))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_pqcKeyFingerprints(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    key_handle: jlong,
) -> jbyteArray {
    boundary(&mut env, |env| {
        let fingerprints = with_store(|s| s.pqc_key_fingerprints(key_handle))?;
        Ok(env
            .byte_array_from_slice(&fingerprints)
            .map_err(|_| Error::Internal)?
            .into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_pqcCloseKeys(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    key_handle: jlong,
) {
    boundary(&mut env, |_| with_store(|s| s.pqc_close_keys(key_handle)));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_create(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    key_handle: jlong,
) -> jlong {
    boundary(&mut env, |_| with_store(|s| s.create(key_handle)))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_unlock(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    data: JByteArray<'_>,
    key_handle: jlong,
) -> jlong {
    boundary(&mut env, |env| {
        with_store(|s| {
            s.with_keys(key_handle, |s, keys| {
                let data = read_bytes(env, &data, MAX_PQC_FILE_BYTES)?;
                s.unlock_owner(&data, keys)
            })
        })
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_snapshot(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
) -> jstring {
    boundary(&mut env, |env| {
        let snapshot = Zeroizing::new(with_store(|s| s.snapshot(handle))?);
        Ok(env
            .new_string(&*snapshot)
            .map_err(|_| Error::Internal)?
            .into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_upsert(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
    json: JString<'_>,
) {
    boundary(&mut env, |env| {
        let json = read_string(env, &json, MAX_JSON)?;
        with_store(|s| s.upsert(handle, &json))
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_upsertCategory(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
    json: JString<'_>,
) {
    boundary(&mut env, |env| {
        let json = read_string(env, &json, MAX_CATEGORY_JSON)?;
        with_store(|s| s.upsert_category(handle, &json))
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_remove(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
    id: JString<'_>,
) {
    boundary(&mut env, |env| {
        let id = read_string(env, &id, 256)?;
        with_store(|s| s.remove(handle, &id))
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_generatePassword(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    length: jint,
    types: jint,
) -> jbyteArray {
    boundary(&mut env, |env| {
        let length = usize::try_from(length).map_err(|_| Error::InvalidInput)?;
        let types = u8::try_from(types).map_err(|_| Error::InvalidInput)?;
        let bytes = pqvault_core::password::generate_password(length, types).map_err(|error| {
            if matches!(error, pqvault_core::password::GenerationError::Randomness) {
                Error::Internal
            } else {
                Error::InvalidInput
            }
        })?;
        Ok(env
            .byte_array_from_slice(&bytes)
            .map_err(|_| Error::Internal)?
            .into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_reveal(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
    id: JString<'_>,
) -> jbyteArray {
    boundary(&mut env, |env| {
        let id = read_string(env, &id, 256)?;
        let bytes = with_store(|s| s.reveal(handle, &id))?;
        Ok(env
            .byte_array_from_slice(&bytes)
            .map_err(|_| Error::Internal)?
            .into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_save(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
) -> jbyteArray {
    boundary(&mut env, |env| {
        let bytes = with_store(|s| s.save(handle))?;
        Ok(env
            .byte_array_from_slice(&bytes)
            .map_err(|_| Error::Internal)?
            .into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_close(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
) {
    boundary(&mut env, |_| with_store(|s| s.close(handle)));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_addCategory(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
    name: JString<'_>,
) -> jstring {
    boundary(&mut env, |env| {
        let name = read_string(env, &name, 256)?;
        let id = with_store(|s| s.add_category(handle, &name))?;
        Ok(env.new_string(id).map_err(|_| Error::Internal)?.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_share(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
    recipient_public: JByteArray<'_>,
    sender_seed: JByteArray<'_>,
    context: JByteArray<'_>,
) -> jbyteArray {
    boundary(&mut env, |env| {
        let sender_seed = read_secret(env, &sender_seed, 32, 32)?;
        let sender = MlDsaSigningKey::from_seed(&sender_seed).map_err(|_| Error::InvalidInput)?;
        let recipient = KemPublicKey::from_bytes(&read_bytes(env, &recipient_public, 1184)?)
            .map_err(|_| Error::InvalidInput)?;
        let context: [u8; 32] = read_bytes(env, &context, 32)?
            .try_into()
            .map_err(|_| Error::InvalidInput)?;
        let bytes = with_store(|s| s.share(handle, &recipient, &sender, &context))?;
        Ok(env
            .byte_array_from_slice(&bytes)
            .map_err(|_| Error::Internal)?
            .into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_receiveShare(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    data: JByteArray<'_>,
    recipient_seed: JByteArray<'_>,
    trusted_sender_public: JByteArray<'_>,
    context: JByteArray<'_>,
    destination_key_handle: jlong,
) -> jlong {
    boundary(&mut env, |env| {
        // Wipe the caller's secret first, but defer its error until the owner
        // is consumed. All public input validation then runs under that owner.
        let recipient_seed = read_secret(env, &recipient_seed, 64, 64);
        with_store(|s| {
            s.with_keys(destination_key_handle, |s, keys| {
                let recipient =
                    KemPrivateKey::from_seed(&recipient_seed?).map_err(|_| Error::InvalidInput)?;
                let sender =
                    MlDsaVerifyingKey::from_bytes(&read_bytes(env, &trusted_sender_public, 1952)?)
                        .map_err(|_| Error::InvalidInput)?;
                let context: [u8; 32] = read_bytes(env, &context, 32)?
                    .try_into()
                    .map_err(|_| Error::InvalidInput)?;
                let data = read_bytes(env, &data, MAX_PQC_FILE_BYTES)?;
                s.receive_share_owner(&data, &recipient, &sender, &context, keys)
            })
        })
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use pqvault_format::KdfParams;

    #[test]
    fn a_poisoned_native_store_closes_key_and_vault_handles_before_recovery() {
        let package = OwnerKeys::generate()
            .unwrap()
            .seal_package(
                b"synthetic-poison-test",
                KdfParams {
                    memory_kib: 8192,
                    iterations: 1,
                    parallelism: 1,
                },
            )
            .unwrap();
        let (vault, key) = with_store(|store| {
            let key = store.pqc_unlock_keys(&package, b"synthetic-poison-test")?;
            let vault = store.create(key)?;
            let key = store.pqc_unlock_keys(&package, b"synthetic-poison-test")?;
            Ok((vault, key))
        })
        .unwrap();
        assert!(
            std::thread::spawn(|| with_store::<()>(|_| panic!("synthetic poison")))
                .join()
                .is_err()
        );
        assert!(matches!(with_store(|_| Ok(())), Err(Error::Internal)));
        assert!(matches!(
            with_store(|s| s.snapshot(vault)),
            Err(Error::Locked)
        ));
        assert!(matches!(
            with_store(|s| s.pqc_key_fingerprints(key)),
            Err(Error::Locked)
        ));
        let replacement =
            with_store(|s| s.pqc_unlock_keys(&package, b"synthetic-poison-test")).unwrap();
        with_store(|s| s.pqc_close_keys(replacement)).unwrap();
    }
}
