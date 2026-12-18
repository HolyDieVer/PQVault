use pqvault_ffi::SessionStore;

#[test]
fn main_session_saves_only_pqc_and_reopens_with_the_same_key_package() {
    let mut sessions = SessionStore::default();
    let package = sessions.pqc_create_keys(b"synthetic-master").unwrap();
    let key = sessions
        .pqc_unlock_keys(&package, b"synthetic-master")
        .unwrap();
    let handle = sessions.create(key).unwrap();
    let file = sessions.save(handle).unwrap();
    assert_eq!(&file[8..10], &2u16.to_le_bytes());
    sessions.close(handle).unwrap();
    assert!(sessions.save(handle).is_err());
    assert!(sessions.pqc_unlock_keys(&package, b"wrong").is_err());
    let restored = sessions
        .pqc_unlock_keys(&package, b"synthetic-master")
        .unwrap();
    let reopened = sessions.unlock(&file, restored).unwrap();
    assert!(sessions.snapshot(reopened).is_ok());
}

mod common;

use common::{PASSWORD, key, package};
use pqvault_ffi::Error;
use pqvault_format::{MAX_PQC_FILE_BYTES, open_owner_keys};

#[test]
fn key_package_defaults_and_public_fingerprints_are_authenticated() {
    let mut sessions = SessionStore::default();
    let package = sessions.pqc_create_keys(PASSWORD).unwrap();
    assert_eq!(package.len(), 320);
    assert_eq!(&package[20..32], &[0, 0, 1, 0, 3, 0, 0, 0, 1, 0, 0, 0]);
    let handle = sessions.pqc_unlock_keys(&package, PASSWORD).unwrap();
    let expected = open_owner_keys(&package, PASSWORD).unwrap().fingerprints();
    assert_eq!(sessions.pqc_key_fingerprints(handle).unwrap(), expected);
    sessions.pqc_close_keys(handle).unwrap();
    assert!(matches!(
        sessions.pqc_key_fingerprints(handle),
        Err(Error::Locked)
    ));
    assert!(matches!(
        sessions.pqc_close_keys(handle),
        Err(Error::Locked)
    ));
}

#[test]
fn key_store_is_bounded_and_uses_ids_distinct_from_vault_sessions() {
    let mut sessions = SessionStore::default();
    let first_key = key(&mut sessions);
    let vault = sessions.create(first_key).unwrap();
    assert!(vault > 0);
    assert_ne!(vault, first_key);
    let mut handles = Vec::new();
    for _ in 0..8 {
        let handle = key(&mut sessions);
        assert!(handle > 0);
        assert_ne!(handle, vault);
        assert!(!handles.contains(&handle));
        handles.push(handle);
    }
    assert!(matches!(
        sessions.pqc_unlock_keys(package(), PASSWORD),
        Err(Error::Limit)
    ));
    sessions.pqc_close_keys(handles.pop().unwrap()).unwrap();
    assert!(sessions.pqc_unlock_keys(package(), PASSWORD).is_ok());
    assert!(sessions.snapshot(vault).is_ok());
}

#[test]
fn consumed_closed_and_foreign_key_handles_cannot_authorize_sessions() {
    let mut sessions = SessionStore::default();
    for handle in [0, -1, i64::MAX] {
        assert!(matches!(sessions.create(handle), Err(Error::Locked)));
        assert!(matches!(sessions.unlock(&[], handle), Err(Error::Locked)));
    }
    let handle = key(&mut sessions);
    let mut foreign = SessionStore::default();
    assert!(matches!(foreign.create(handle), Err(Error::Locked)));
    let vault = sessions.create(handle).unwrap();
    assert!(matches!(sessions.create(handle), Err(Error::Locked)));
    assert!(matches!(
        sessions.pqc_key_fingerprints(handle),
        Err(Error::Locked)
    ));
    assert!(matches!(sessions.create(vault), Err(Error::Locked)));
    assert!(matches!(sessions.pqc_close_keys(vault), Err(Error::Locked)));
    let closed = key(&mut sessions);
    sessions.pqc_close_keys(closed).unwrap();
    assert!(matches!(sessions.create(closed), Err(Error::Locked)));
    assert!(sessions.snapshot(vault).is_ok());
}

#[test]
fn invalid_files_and_wrong_owner_consume_keys_without_registering_sessions() {
    let mut sessions = SessionStore::default();
    let first = key(&mut sessions);
    let vault = sessions.create(first).unwrap();
    let file = sessions.save(vault).unwrap();
    let other_package = sessions.pqc_create_keys(b"synthetic-other").unwrap();
    let other = sessions
        .pqc_unlock_keys(&other_package, b"synthetic-other")
        .unwrap();
    assert!(sessions.unlock(&file, other).is_err());
    assert!(matches!(
        sessions.pqc_key_fingerprints(other),
        Err(Error::Locked)
    ));
    for invalid in [Vec::new(), vec![0; MAX_PQC_FILE_BYTES + 1], {
        let mut changed = file.clone();
        changed[8..10].copy_from_slice(&1u16.to_le_bytes());
        changed
    }] {
        let handle = key(&mut sessions);
        assert!(sessions.unlock(&invalid, handle).is_err());
        assert!(matches!(
            sessions.pqc_key_fingerprints(handle),
            Err(Error::Locked)
        ));
        assert!(sessions.snapshot(vault).is_ok());
    }
    // Seven successes still fit: the failed attempts never created a session.
    for _ in 0..7 {
        let handle = key(&mut sessions);
        sessions.unlock(&file, handle).unwrap();
    }
}

#[test]
fn full_session_store_consumes_keys_for_create_and_unlock_failures() {
    let mut sessions = SessionStore::default();
    let first = key(&mut sessions);
    let vault = sessions.create(first).unwrap();
    let file = sessions.save(vault).unwrap();
    for _ in 0..7 {
        let handle = key(&mut sessions);
        sessions.create(handle).unwrap();
    }
    let creating = key(&mut sessions);
    assert!(matches!(sessions.create(creating), Err(Error::Limit)));
    assert!(matches!(
        sessions.pqc_close_keys(creating),
        Err(Error::Locked)
    ));
    let opening = key(&mut sessions);
    assert!(matches!(sessions.unlock(&file, opening), Err(Error::Limit)));
    assert!(matches!(
        sessions.pqc_close_keys(opening),
        Err(Error::Locked)
    ));
    sessions.close(vault).unwrap();
    let replacement = key(&mut sessions);
    assert!(sessions.unlock(&file, replacement).is_ok());
}

#[test]
fn rejected_passwords_and_package_lengths_leave_key_capacity_available() {
    let mut sessions = SessionStore::default();
    for password in [Vec::new(), vec![42; 1025]] {
        assert!(matches!(
            sessions.pqc_create_keys(&password),
            Err(Error::InvalidInput)
        ));
        assert!(matches!(
            sessions.pqc_unlock_keys(package(), &password),
            Err(Error::InvalidInput)
        ));
    }
    for bytes in [Vec::new(), vec![0; 319], vec![0; 321], vec![0; 1_048_576]] {
        assert!(sessions.pqc_unlock_keys(&bytes, PASSWORD).is_err());
    }
    assert!(sessions.pqc_unlock_keys(package(), b"wrong").is_err());
    for _ in 0..8 {
        key(&mut sessions);
    }
}
