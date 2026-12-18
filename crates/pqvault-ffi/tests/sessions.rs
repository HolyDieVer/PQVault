mod common;

use common::{PASSWORD, key, package};
use pqvault_ffi::SessionStore;

const ENTRY: &str = r#"{"id":"11111111-1111-4111-8111-111111111111","title":"Synthetic account","username":"test-user","password":"test-only-password","url":"https://example.invalid","notes":"fixture notes","category":null,"created_at":1,"modified_at":1}"#;

#[test]
fn session_persists_crud_but_redacts_passwords() {
    let mut sessions = SessionStore::default();
    let owner = key(&mut sessions);
    let handle = sessions.create(owner).unwrap();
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
    assert!(sessions.pqc_unlock_keys(package(), b"wrong").is_err());
    let owner = key(&mut sessions);
    let reopened = sessions.unlock(&bytes, owner).unwrap();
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
    assert!(sessions.create(0).is_err());
    assert!(sessions.create(-1).is_err());
    let owner = key(&mut sessions);
    let handle = sessions.create(owner).unwrap();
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
    let owner = key(&mut sessions);
    let old = sessions.create(owner).unwrap();
    sessions.close(old).unwrap();
    let owner = key(&mut sessions);
    let current = sessions.create(owner).unwrap();
    assert_ne!(old, current);
    assert!(sessions.snapshot(old).is_err());
    assert!(sessions.snapshot(current).is_ok());
}

#[test]
fn group_edits_membership_and_icons_roundtrip_and_locked_handle_refuses_edits() {
    let group_id = "33333333-3333-4333-8333-333333333333";
    let entry_id = "11111111-1111-4111-8111-111111111111";
    let mut sessions = SessionStore::default();
    let owner = key(&mut sessions);
    let handle = sessions.create(owner).unwrap();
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
    let owner = key(&mut sessions);
    let reopened = sessions.unlock(&file, owner).unwrap();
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
    let owner = key(&mut sessions);
    let handle = sessions.create(owner).unwrap();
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
fn session_saves_rotate_the_pqc_envelope_without_password_input() {
    use pqvault_core::Vault;
    use pqvault_format::{inspect_pqc_header, open_owner_keys, open_pqc, seal_pqc};
    let owner = open_owner_keys(package(), PASSWORD).unwrap();
    let original = seal_pqc(&Vault::default(), &owner).unwrap();
    let original_header = inspect_pqc_header(&original).unwrap();
    let mut sessions = SessionStore::default();
    let key_handle = key(&mut sessions);
    let handle = sessions.unlock(&original, key_handle).unwrap();
    sessions.upsert(handle, ENTRY).unwrap();
    let first = sessions.save(handle).unwrap();
    let first_header = inspect_pqc_header(&first).unwrap();
    assert_ne!(
        first_header.ciphertext_bytes,
        original_header.ciphertext_bytes
    );
    assert_eq!(
        open_pqc(&first, &owner).unwrap().entries[0].password,
        "test-only-password"
    );
    let second = sessions.save(handle).unwrap();
    let second_header = inspect_pqc_header(&second).unwrap();
    assert_ne!(first_header.nonce, second_header.nonce);
    assert_ne!(first_header.generation_id, second_header.generation_id);
    assert_ne!(&first[68..4633], &second[68..4633]);
    assert_eq!(
        open_pqc(&first, &owner).unwrap(),
        open_pqc(&second, &owner).unwrap()
    );
    assert_eq!(open_pqc(&original, &owner).unwrap(), Vault::default());
}

#[test]
fn invalid_backup_unlock_never_replaces_an_existing_session() {
    let mut sessions = SessionStore::default();
    let owner = key(&mut sessions);
    let current = sessions.create(owner).unwrap();
    sessions.upsert(current, ENTRY).unwrap();
    let before = sessions.snapshot(current).unwrap();
    let backup = sessions.save(current).unwrap();
    assert!(
        sessions
            .pqc_unlock_keys(package(), b"wrong-test-only")
            .is_err()
    );
    let mut damaged = backup.clone();
    let last = damaged.len() - 1;
    damaged[last] ^= 1;
    let owner = key(&mut sessions);
    assert!(sessions.unlock(&damaged, owner).is_err());
    assert!(sessions.pqc_key_fingerprints(owner).is_err());
    assert_eq!(sessions.snapshot(current).unwrap(), before);
    assert_eq!(
        sessions
            .reveal(current, "11111111-1111-4111-8111-111111111111")
            .unwrap()
            .as_slice(),
        b"test-only-password"
    );
    let mut other_device = SessionStore::default();
    let owner = key(&mut other_device);
    let restored = other_device.unlock(&backup, owner).unwrap();
    assert_eq!(other_device.snapshot(restored).unwrap(), before);
    let new_save = other_device.save(restored).unwrap();
    let owner = key(&mut other_device);
    assert!(other_device.unlock(&new_save, owner).is_ok());
    assert_eq!(sessions.snapshot(current).unwrap(), before);
}
