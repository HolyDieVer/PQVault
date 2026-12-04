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

#[test]
fn group_edits_membership_and_icons_roundtrip_and_locked_handle_refuses_edits() {
    let group_id = "33333333-3333-4333-8333-333333333333";
    let entry_id = "11111111-1111-4111-8111-111111111111";
    let mut sessions = SessionStore::default();
    let handle = sessions.create(b"test-only-master").unwrap();
    let category = serde_json::json!({"id":group_id,"name":"Before","icon_id":"folder"});
    sessions
        .upsert_category(handle, &category.to_string())
        .unwrap();
    let mut entry: serde_json::Value = serde_json::from_str(ENTRY).unwrap();
    entry["category"] = serde_json::json!(group_id);
    entry["icon_id"] = serde_json::json!("discord");
    sessions.upsert(handle, &entry.to_string()).unwrap();
    let renamed = serde_json::json!({"id":group_id,"name":"After","icon_id":"steam"}).to_string();
    sessions.upsert_category(handle, &renamed).unwrap();
    let snapshot: serde_json::Value =
        serde_json::from_str(&sessions.snapshot(handle).unwrap()).unwrap();
    assert_eq!(snapshot["entries"][0]["category"], group_id);
    assert_eq!(snapshot["entries"][0]["icon_id"], "discord");
    assert_eq!(snapshot["categories"][0]["name"], "After");
    assert_eq!(snapshot["categories"][0]["icon_id"], "steam");
    assert_eq!(
        sessions.reveal(handle, entry_id).unwrap().as_slice(),
        b"test-only-password"
    );
    let file = sessions.save(handle).unwrap();
    sessions.close(handle).unwrap();
    assert!(sessions.upsert_category(handle, &renamed).is_err());
    assert!(sessions.upsert(handle, &entry.to_string()).is_err());
    assert!(sessions.reveal(handle, entry_id).is_err());
    let reopened = sessions.unlock(&file, b"test-only-master").unwrap();
    let restored: serde_json::Value =
        serde_json::from_str(&sessions.snapshot(reopened).unwrap()).unwrap();
    assert_eq!(restored, snapshot);
    entry["category"] = serde_json::Value::Null;
    entry["icon_id"] = serde_json::json!("future-provider_2");
    sessions.upsert(reopened, &entry.to_string()).unwrap();
    let snapshot: serde_json::Value =
        serde_json::from_str(&sessions.snapshot(reopened).unwrap()).unwrap();
    assert_eq!(snapshot["entries"][0]["category"], serde_json::Value::Null);
    assert_eq!(snapshot["entries"][0]["icon_id"], "future-provider_2");
    assert_eq!(snapshot["categories"][0]["name"], "After");
    assert_eq!(
        sessions.reveal(reopened, entry_id).unwrap().as_slice(),
        b"test-only-password"
    );
}

#[test]
fn invalid_and_oversized_group_payloads_leave_the_vault_unchanged() {
    let mut sessions = SessionStore::default();
    let handle = sessions.create(b"test-only").unwrap();
    let id = sessions.add_category(handle, "Existing").unwrap();
    let snapshot = sessions.snapshot(handle).unwrap();
    for payload in [
        "{".to_owned(),
        "x".repeat(4097),
        serde_json::json!({"id":id,"name":"","icon_id":"folder"}).to_string(),
        serde_json::json!({"id":id,"name":"Edited","icon_id":"../folder"}).to_string(),
        serde_json::json!({"id":id,"name":"Edited","icon_id":"folder","unexpected":true})
            .to_string(),
    ] {
        assert!(sessions.upsert_category(handle, &payload).is_err());
        assert_eq!(sessions.snapshot(handle).unwrap(), snapshot);
    }
    let old_category = serde_json::json!({"id":id,"name":"Renamed without icon"}).to_string();
    sessions.upsert_category(handle, &old_category).unwrap();
    let updated: serde_json::Value =
        serde_json::from_str(&sessions.snapshot(handle).unwrap()).unwrap();
    assert_eq!(updated["categories"][0]["icon_id"], "folder");
    assert_eq!(updated["categories"].as_array().unwrap().len(), 1);
}

#[test]
fn session_saves_preserve_the_authenticated_kdf_context_without_password_input() {
    use pqvault_core::Vault;
    use pqvault_format::{KdfParams, inspect_header, open, seal};
    let params = KdfParams {
        memory_kib: 8192,
        iterations: 2,
        parallelism: 2,
    };
    let original = seal(&Vault::default(), b"test-only-master", params).unwrap();
    let original_header = inspect_header(&original).unwrap();
    let mut sessions = SessionStore::default();
    let mut password = b"test-only-master".to_vec();
    let handle = sessions.unlock(&original, &password).unwrap();
    password.fill(0);
    sessions.upsert(handle, ENTRY).unwrap();
    let first = sessions.save(handle).unwrap();
    let first_header = inspect_header(&first).unwrap();
    assert_eq!(first_header.params, params);
    assert_eq!(first_header.salt, original_header.salt);
    assert_ne!(first_header.payload_bytes, original_header.payload_bytes);
    assert_eq!(
        open(&first, b"test-only-master").unwrap().entries[0].password,
        "test-only-password"
    );
    let second = sessions.save(handle).unwrap();
    assert_ne!(&first[48..72], &second[48..72]);
    assert_ne!(&first[80..128], &second[80..128]);
    assert_eq!(
        open(&first, b"test-only-master").unwrap(),
        open(&second, b"test-only-master").unwrap()
    );
    assert!(open(&second, b"wrong").is_err());
    assert_eq!(
        open(&original, b"test-only-master").unwrap(),
        Vault::default()
    );
}

#[test]
fn invalid_backup_unlock_never_replaces_an_existing_session() {
    let mut sessions = SessionStore::default();
    let current = sessions.create(b"current-test-only").unwrap();
    sessions.upsert(current, ENTRY).unwrap();
    let before = sessions.snapshot(current).unwrap();
    let backup = sessions.save(current).unwrap();
    assert!(sessions.unlock(&backup, b"wrong-test-only").is_err());
    let mut damaged = backup.clone();
    let last = damaged.len() - 1;
    damaged[last] ^= 1;
    assert!(sessions.unlock(&damaged, b"current-test-only").is_err());
    assert_eq!(sessions.snapshot(current).unwrap(), before);
    assert_eq!(
        sessions
            .reveal(current, "11111111-1111-4111-8111-111111111111")
            .unwrap()
            .as_slice(),
        b"test-only-password"
    );
    let mut other_device = SessionStore::default();
    let restored = other_device.unlock(&backup, b"current-test-only").unwrap();
    assert_eq!(other_device.snapshot(restored).unwrap(), before);
    let new_save = other_device.save(restored).unwrap();
    assert!(other_device.unlock(&new_save, b"current-test-only").is_ok());
    assert_eq!(sessions.snapshot(current).unwrap(), before);
}
