use pqvault_core::Vault;
use pqvault_ffi::{Error, SessionStore};
use pqvault_format::{KdfParams, seal};

const MASTER: &[u8] = b"biometric-ffi-synthetic";
const ID: &str = "11111111-1111-4111-8111-111111111111";
const ENTRY: &str = r#"{"id":"11111111-1111-4111-8111-111111111111","title":"Synthetic biometric","username":"","password":"test-only-secret","url":"","notes":"","category":null,"created_at":1,"modified_at":1}"#;

fn file() -> Vec<u8> {
    seal(
        &Vault::default(),
        MASTER,
        KdfParams {
            memory_kib: 8192,
            iterations: 1,
            parallelism: 1,
        },
    )
    .unwrap()
}

#[test]
fn enrollment_requires_fresh_master_current_handle_and_same_database() {
    let mut store = SessionStore::default();
    let file = file();
    let handle = store.unlock(&file, MASTER).unwrap();
    store.upsert(handle, ENTRY).unwrap();
    let before = store.snapshot(handle).unwrap();
    assert!(store.biometric_enroll(handle, &file, b"wrong").is_err());
    assert!(store.biometric_enroll(handle, &file, b"").is_err());
    assert!(store.biometric_enroll(handle, &file, &[42; 1025]).is_err());
    assert_eq!(store.snapshot(handle).unwrap(), before);
    let unrelated = store.unlock(&self::file(), MASTER).unwrap();
    assert!(store.biometric_enroll(unrelated, &file, MASTER).is_err());
    assert!(matches!(
        store.biometric_enroll(0, &file, MASTER),
        Err(Error::Locked)
    ));
    let material = store.biometric_enroll(handle, &file, MASTER).unwrap();
    assert_eq!(material.len(), 96);
    assert_eq!(store.snapshot(handle).unwrap(), before);
    store.close(handle).unwrap();
    assert!(matches!(
        store.biometric_enroll(handle, &file, MASTER),
        Err(Error::Locked)
    ));
    let reopened = store.biometric_unlock(&file, &material).unwrap();
    assert_ne!(handle, reopened);
    assert!(store.snapshot(reopened).unwrap().contains("\"entries\":[]"));
    assert!(store.snapshot(handle).is_err());
}

#[test]
fn biometric_key_save_rotates_dek_and_preserves_password_recovery() {
    let mut store = SessionStore::default();
    let initial = file();
    let handle = store.unlock(&initial, MASTER).unwrap();
    let material = store.biometric_enroll(handle, &initial, MASTER).unwrap();
    store.close(handle).unwrap();
    let handle = store.biometric_unlock(&initial, &material).unwrap();
    store.upsert(handle, ENTRY).unwrap();
    let bigger = store.save(handle).unwrap();
    assert!(bigger.len() > initial.len());
    store.remove(handle, ID).unwrap();
    let smaller = store.save(handle).unwrap();
    assert!(smaller.len() < bigger.len());
    store.close(handle).unwrap();
    for file in [&bigger, &smaller] {
        let biometric = store.biometric_unlock(file, &material).unwrap();
        let password = store.unlock(file, MASTER).unwrap();
        assert_eq!(
            store.snapshot(biometric).unwrap(),
            store.snapshot(password).unwrap()
        );
        store.close(biometric).unwrap();
        store.close(password).unwrap();
    }
}

#[test]
fn failures_do_not_register_sessions_and_the_eight_session_limit_is_preserved() {
    let mut store = SessionStore::default();
    let file = file();
    let first = store.unlock(&file, MASTER).unwrap();
    let material = store.biometric_enroll(first, &file, MASTER).unwrap();
    for length in [0, 95, 97, 1_048_576] {
        assert!(store.biometric_unlock(&file, &vec![42; length]).is_err());
    }
    for offset in [8, 20, 48, 80, 128, file.len() - 1] {
        let mut changed = file.clone();
        changed[offset] ^= 1;
        assert!(store.biometric_unlock(&changed, &material).is_err());
        assert!(store.biometric_enroll(first, &changed, MASTER).is_err());
    }
    assert!(
        store
            .biometric_unlock(&vec![0; 16 * 1024 * 1024 + 145], &material)
            .is_err()
    );
    let mut handles = vec![first];
    for _ in 0..7 {
        handles.push(store.biometric_unlock(&file, &material).unwrap());
    }
    assert!(matches!(
        store.biometric_unlock(&file, &material),
        Err(Error::Limit)
    ));
    assert!(matches!(store.unlock(&file, MASTER), Err(Error::Limit)));
    assert!(store.biometric_enroll(first, &file, MASTER).is_ok());
    store.close(handles.pop().unwrap()).unwrap();
    let replacement = store.biometric_unlock(&file, &material).unwrap();
    assert!(store.snapshot(replacement).is_ok());
    for handle in handles {
        assert!(store.snapshot(handle).is_ok());
    }
}
