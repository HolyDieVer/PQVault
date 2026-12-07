//! Bounded native sessions and the Android JNI boundary. Never log secrets.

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
use pqvault_core::{Category, Entry, Vault};
use pqvault_format::{
    BIOMETRIC_MATERIAL_BYTES, KdfParams, MAX_FILE_BYTES, VaultKey, biometric_material,
    open_biometric_session, open_session,
};
use pqvault_pqc::{KemPrivateKey, KemPublicKey, MlDsaSigningKey, MlDsaVerifyingKey};
use rand::{RngCore, rngs::OsRng};
use serde::Serialize;
use thiserror::Error;
use zeroize::Zeroizing;

const MAX_PASSWORD: usize = 1024;
const MAX_JSON: usize = 1_048_576;
const MAX_CATEGORY_JSON: usize = 4096;
const MAX_FILE: usize = 32 * 1024 * 1024;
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
    key: VaultKey,
}

#[derive(Default)]
pub struct SessionStore {
    sessions: HashMap<i64, Session>,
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
        password: &[u8],
    ) -> Result<i64, Error> {
        validate_password(password)?;
        if self.sessions.len() >= MAX_SESSIONS {
            return Err(Error::Limit);
        }
        let vault = sharing::import(bytes, recipient, sender, context)?;
        let key = VaultKey::new(password, KdfParams::default()).map_err(|_| Error::Crypto)?;
        self.insert(vault, key)
    }
    fn insert(&mut self, vault: Vault, key: VaultKey) -> Result<i64, Error> {
        if self.sessions.len() >= MAX_SESSIONS {
            return Err(Error::Limit);
        }
        for _ in 0..16 {
            let mut bytes = [0u8; 8];
            OsRng
                .try_fill_bytes(&mut bytes)
                .map_err(|_| Error::Internal)?;
            let handle = i64::from_le_bytes(bytes) & i64::MAX;
            if handle > 0 && !self.sessions.contains_key(&handle) {
                self.sessions.insert(handle, Session { vault, key });
                return Ok(handle);
            }
        }
        Err(Error::Internal)
    }

    pub fn create(&mut self, password: &[u8]) -> Result<i64, Error> {
        validate_password(password)?;
        if self.sessions.len() >= MAX_SESSIONS {
            return Err(Error::Limit);
        }
        let key = VaultKey::new(password, KdfParams::default()).map_err(|_| Error::Crypto)?;
        self.insert(Vault::default(), key)
    }

    pub fn unlock(&mut self, bytes: &[u8], password: &[u8]) -> Result<i64, Error> {
        validate_password(password)?;
        if bytes.len() > MAX_FILE {
            return Err(Error::Limit);
        }
        if self.sessions.len() >= MAX_SESSIONS {
            return Err(Error::Limit);
        }
        let (vault, key) = open_session(bytes, password).map_err(|_| Error::Crypto)?;
        self.insert(vault, key)
    }

    pub fn biometric_enroll(
        &self,
        handle: i64,
        bytes: &[u8],
        password: &[u8],
    ) -> Result<Zeroizing<Vec<u8>>, Error> {
        validate_password(password)?;
        let session = self.session(handle)?;
        if bytes.len() > MAX_FILE_BYTES {
            return Err(Error::Limit);
        }
        biometric_material(bytes, password, &session.key).map_err(|_| Error::Crypto)
    }

    pub fn biometric_unlock(&mut self, bytes: &[u8], material: &[u8]) -> Result<i64, Error> {
        if material.len() != BIOMETRIC_MATERIAL_BYTES {
            return Err(Error::InvalidInput);
        }
        if bytes.len() > MAX_FILE_BYTES || self.sessions.len() >= MAX_SESSIONS {
            return Err(Error::Limit);
        }
        let (vault, key) = open_biometric_session(bytes, material).map_err(|_| Error::Crypto)?;
        self.insert(vault, key)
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
        session.key.seal(&session.vault).map_err(|_| Error::Crypto)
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
            poisoned.into_inner().sessions.clear();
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
pub extern "system" fn Java_org_pqvault_app_NativeBridge_create(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    password: JByteArray<'_>,
) -> jlong {
    boundary(&mut env, |env| {
        let password = read_password(env, &password)?;
        with_store(|s| s.create(&password))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_unlock(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    data: JByteArray<'_>,
    password: JByteArray<'_>,
) -> jlong {
    boundary(&mut env, |env| {
        let password = read_password(env, &password)?;
        let data = read_bytes(env, &data, MAX_FILE)?;
        with_store(|s| s.unlock(&data, &password))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_biometricEnroll(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    handle: jlong,
    data: JByteArray<'_>,
    password: JByteArray<'_>,
) -> jbyteArray {
    boundary(&mut env, |env| {
        let password = read_password(env, &password)?;
        let data = read_bytes(env, &data, MAX_FILE_BYTES)?;
        let material = with_store(|s| s.biometric_enroll(handle, &data, &password))?;
        Ok(env
            .byte_array_from_slice(&material)
            .map_err(|_| Error::Internal)?
            .into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_pqvault_app_NativeBridge_biometricUnlock(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    data: JByteArray<'_>,
    material: JByteArray<'_>,
) -> jlong {
    boundary(&mut env, |env| {
        let material = read_secret(
            env,
            &material,
            BIOMETRIC_MATERIAL_BYTES,
            BIOMETRIC_MATERIAL_BYTES,
        )?;
        let data = read_bytes(env, &data, MAX_FILE_BYTES)?;
        with_store(|s| s.biometric_unlock(&data, &material))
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
        let sender_seed = read_password(env, &sender_seed)?;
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
    password: JByteArray<'_>,
) -> jlong {
    boundary(&mut env, |env| {
        let password = read_password(env, &password)?;
        let recipient_seed = read_password(env, &recipient_seed)?;
        let recipient =
            KemPrivateKey::from_seed(&recipient_seed).map_err(|_| Error::InvalidInput)?;
        let sender = MlDsaVerifyingKey::from_bytes(&read_bytes(env, &trusted_sender_public, 1952)?)
            .map_err(|_| Error::InvalidInput)?;
        let context: [u8; 32] = read_bytes(env, &context, 32)?
            .try_into()
            .map_err(|_| Error::InvalidInput)?;
        let bytes = read_bytes(env, &data, MAX_FILE)?;
        with_store(|s| s.receive_share(&bytes, &recipient, &sender, &context, &password))
    })
}
