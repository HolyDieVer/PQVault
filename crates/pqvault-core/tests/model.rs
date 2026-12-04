use pqvault_core::{Category, Entry, Vault};

#[test]
fn crud_preserves_creation_time_and_rejects_duplicate_entries() {
    let mut vault = Vault::default();
    let entry = Entry::new("Test website", "test user", "fixture password").unwrap();
    let id = entry.id.clone();
    let created = entry.created_at;
    vault.insert(entry.clone()).unwrap();
    assert!(vault.insert(entry).is_err());
    let mut edited = vault.entry(&id).unwrap().clone();
    edited.title = "Edited website".into();
    edited.created_at = 0;
    vault.upsert(edited).unwrap();
    assert_eq!(vault.entry(&id).unwrap().created_at, created);
    assert_eq!(vault.entry(&id).unwrap().title, "Edited website");
    assert_eq!(vault.remove(&id).unwrap().id, id);
    assert!(vault.entry(&id).is_none());
    assert!(vault.remove(&id).is_err());
}

#[test]
fn validation_rejects_missing_categories_and_invalid_timestamps() {
    let mut vault = Vault::default();
    let mut entry = Entry::new("Test", "", "fixture").unwrap();
    entry.category = Some("550e8400-e29b-41d4-a716-446655440000".into());
    assert!(vault.insert(entry.clone()).is_err());
    vault
        .add_category(Category {
            id: "550e8400-e29b-41d4-a716-446655440000".into(),
            name: "Personal".into(),
            icon_id: "folder".into(),
        })
        .unwrap();
    vault.insert(entry).unwrap();
    vault.entries[0].modified_at = 0;
    assert!(vault.validate().is_err());
}

#[test]
fn malformed_ids_oversized_fields_and_duplicate_categories_are_rejected() {
    let mut vault = Vault::default();
    let mut entry = Entry::new("Test", "", "fixture").unwrap();
    entry.id = "not-an-id".into();
    assert!(vault.insert(entry).is_err());
    assert!(Entry::new("x".repeat(513), "", "fixture").is_err());
    let category = Category {
        id: "550e8400-e29b-41d4-a716-446655440000".into(),
        name: "Personal".into(),
        icon_id: "folder".into(),
    };
    vault.add_category(category.clone()).unwrap();
    assert!(vault.add_category(category).is_err());
}

#[test]
fn debug_does_not_display_sensitive_fields() {
    let entry = Entry::new("Test", "private username", "fixture password").unwrap();
    let debug = format!("{entry:?}");
    assert!(!debug.contains("fixture password"));
    assert!(!debug.contains("private username"));
}

#[test]
fn deserialization_rejects_unrecognized_fields() {
    assert!(
        serde_json::from_str::<Vault>(r#"{"entries":[],"categories":[],"unexpected":true}"#)
            .is_err()
    );
}

#[test]
fn identifiers_use_a_single_canonical_representation() {
    let mut vault = Vault::default();
    let mut entry = Entry::new("Test", "", "fixture").unwrap();
    entry.id = "550E8400-E29B-41D4-A716-446655440000".into();
    assert!(vault.insert(entry).is_err());
}
