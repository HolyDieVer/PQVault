use pqvault_ffi::SessionStore;

const ENTRY: &str = r#"{"id":"11111111-1111-4111-8111-111111111111","title":"Synthetic account","username":"test-user","password":"test-only-password","url":"https://example.invalid","notes":"fixture notes","category":null,"created_at":1,"modified_at":1}"#;

#[test]
fn session_persists_crud_but_redacts_passwords() {
    let mut sessions = SessionStore::default();
    let handle = sessions.create(b"test-only-master").unwrap();
    sessions.upsert(handle, ENTRY).unwrap();
    let snapshot = sessions.snapshot(handle).unwrap();
    assert!(snapshot.contains("Synthetic account"));
    assert!(!snapshot.contains("test-only-password"));
    assert!(!snapshot.contains("\"password\""));
    assert_eq!(
        sessions
            .reveal(handle, "11111111-1111-4111-8111-111111111111")
            .unwrap()
            .as_slice(),
        b"test-only-password"
    );
    let bytes = sessions.save(handle).unwrap();
    sessions.close(handle).unwrap();
    assert!(
        sessions
            .reveal(handle, "11111111-1111-4111-8111-111111111111")
            .is_err()
    );
    assert!(sessions.unlock(&bytes, b"wrong").is_err());
    let reopened = sessions.unlock(&bytes, b"test-only-master").unwrap();
    assert_eq!(
        sessions
            .reveal(reopened, "11111111-1111-4111-8111-111111111111")
            .unwrap()
            .as_slice(),
        b"test-only-password"
    );
    sessions
        .remove(reopened, "11111111-1111-4111-8111-111111111111")
        .unwrap();
    assert!(
        !sessions
            .snapshot(reopened)
            .unwrap()
            .contains("11111111-1111-4111-8111-111111111111")
    );
}

#[test]
fn invalid_handles_and_invalid_inputs_fail_without_state_changes() {
    let mut sessions = SessionStore::default();
    assert!(sessions.snapshot(0).is_err());
    assert!(sessions.snapshot(-1).is_err());
    assert!(sessions.create(b"").is_err());
    assert!(sessions.create(&vec![42; 1025]).is_err());
    let handle = sessions.create(b"test-only").unwrap();
    assert!(sessions.upsert(handle, "{invalid").is_err());
    assert!(sessions.upsert(handle, &"x".repeat(1_048_577)).is_err());
    assert_eq!(
        serde_json::from_str::<serde_json::Value>(&sessions.snapshot(handle).unwrap()).unwrap()["entries"],
        serde_json::json!([])
    );
    assert!(sessions.remove(handle, "missing").is_err());
    assert!(sessions.close(handle + 1).is_err());
    sessions.close(handle).unwrap();
    assert!(sessions.save(handle).is_err());
}

#[test]
fn locked_handle_cannot_access_new_session() {
    let mut sessions = SessionStore::default();
    let old = sessions.create(b"test-only").unwrap();
    sessions.close(old).unwrap();
    let current = sessions.create(b"different-test-only").unwrap();
    assert_ne!(old, current);
    assert!(sessions.snapshot(old).is_err());
    assert!(sessions.snapshot(current).is_ok());
}
