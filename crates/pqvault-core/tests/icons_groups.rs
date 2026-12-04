use pqvault_core::{Category, Entry, Vault};
use serde_json::json;

const GROUP_ID: &str = "550e8400-e29b-41d4-a716-446655440000";
const ENTRY_ID: &str = "11111111-1111-4111-8111-111111111111";

fn old_entry() -> serde_json::Value {
    json!({"id":ENTRY_ID,"title":"Synthetic","username":"","password":"test-only",
        "url":"","notes":"","category":GROUP_ID,"created_at":1,"modified_at":1})
}

#[test]
fn legacy_json_without_icons_gets_context_defaults() {
    let vault: Vault = serde_json::from_value(json!({
        "entries":[old_entry()],"categories":[{"id":GROUP_ID,"name":"Synthetic group"}]
    }))
    .unwrap();
    vault.validate().unwrap();
    let serialized = serde_json::to_value(&vault).unwrap();
    assert_eq!(serialized["entries"][0]["icon_id"], "key");
    assert_eq!(serialized["categories"][0]["icon_id"], "folder");
    assert_eq!(
        serde_json::to_value(Entry::new("New", "", "test-only").unwrap()).unwrap()["icon_id"],
        "key"
    );
}

#[test]
fn known_and_future_icon_ids_survive_model_serialization() {
    for icon in ["discord", "steam", "future-provider_2"] {
        let mut entry = old_entry();
        entry["icon_id"] = json!(icon);
        let vault: Vault = serde_json::from_value(json!({
            "entries":[entry],"categories":[{"id":GROUP_ID,"name":"Synthetic","icon_id":icon}]
        }))
        .unwrap();
        vault.validate().unwrap();
        let serialized = serde_json::to_value(&vault).unwrap();
        assert_eq!(serialized["entries"][0]["icon_id"], icon);
        assert_eq!(serialized["categories"][0]["icon_id"], icon);
    }
}

#[test]
fn unsafe_or_unbounded_icon_ids_are_rejected_by_validation() {
    for icon in [
        "".to_owned(),
        "x".repeat(65),
        "../key".into(),
        "🔑".into(),
        "key\n".into(),
    ] {
        let mut entry = old_entry();
        entry["icon_id"] = json!(icon);
        let model: Entry = serde_json::from_value(entry).unwrap();
        assert!(model.validate().is_err());
        let group: Category =
            serde_json::from_value(json!({"id":GROUP_ID,"name":"Synthetic","icon_id":icon}))
                .unwrap();
        assert!(group.validate().is_err());
    }
}

#[test]
fn group_rename_and_icon_edit_keep_every_entry_and_membership() {
    let mut vault = Vault::default();
    let group: Category =
        serde_json::from_value(json!({"id":GROUP_ID,"name":"Before","icon_id":"folder"})).unwrap();
    vault.upsert_category(group).unwrap();
    let assigned: Entry = serde_json::from_value(old_entry()).unwrap();
    vault.insert(assigned).unwrap();
    let mut unassigned = Entry::new("Ungrouped", "", "test-only").unwrap();
    unassigned.id = "22222222-2222-4222-8222-222222222222".into();
    vault.insert(unassigned).unwrap();
    let before = vault.entries.clone();
    let edited: Category =
        serde_json::from_value(json!({"id":GROUP_ID,"name":"After","icon_id":"steam"})).unwrap();
    vault.upsert_category(edited).unwrap();
    assert_eq!(vault.entries, before);
    assert_eq!(vault.categories.len(), 1);
    assert_eq!(vault.categories[0].name, "After");
    assert_eq!(vault.categories[0].icon_id, "steam");
    vault.validate().unwrap();
}

#[test]
fn changing_membership_and_leaving_a_group_preserves_entry_fields() {
    let second_id = "33333333-3333-4333-8333-333333333333";
    let mut vault = Vault::default();
    for id in [GROUP_ID, second_id] {
        let group: Category = serde_json::from_value(json!({"id":id,"name":"Synthetic"})).unwrap();
        vault.upsert_category(group).unwrap();
    }
    vault
        .insert(serde_json::from_value(old_entry()).unwrap())
        .unwrap();
    let mut edited = vault.entry(ENTRY_ID).unwrap().clone();
    edited.category = Some(second_id.into());
    edited.icon_id = "discord".into();
    vault.upsert(edited).unwrap();
    assert_eq!(
        vault.entry(ENTRY_ID).unwrap().category.as_deref(),
        Some(second_id)
    );
    let mut edited = vault.entry(ENTRY_ID).unwrap().clone();
    edited.category = None;
    vault.upsert(edited).unwrap();
    let stored = vault.entry(ENTRY_ID).unwrap();
    assert_eq!(stored.category, None);
    assert_eq!(stored.password, "test-only");
    assert_eq!(stored.icon_id, "discord");
    assert_eq!(vault.categories.len(), 2);
}

#[test]
fn invalid_group_edit_does_not_mutate_name_icon_or_records() {
    let mut vault: Vault = serde_json::from_value(json!({
        "entries":[old_entry()],"categories":[{"id":GROUP_ID,"name":"Original","icon_id":"mail"}]
    }))
    .unwrap();
    let before = vault.clone();
    for patch in [
        json!({"id":GROUP_ID,"name":"","icon_id":"steam"}),
        json!({"id":GROUP_ID,"name":"Changed","icon_id":"../folder"}),
        json!({"id":"not-a-uuid","name":"Changed","icon_id":"steam"}),
    ] {
        let invalid: Category = serde_json::from_value(patch).unwrap();
        assert!(vault.upsert_category(invalid).is_err());
        assert_eq!(vault, before);
    }
}

#[test]
fn group_updates_at_the_limit_are_allowed_but_new_groups_are_bounded() {
    let mut vault = Vault::default();
    for index in 1..=pqvault_core::MAX_CATEGORIES {
        vault
            .upsert_category(Category {
                id: format!("{index:08x}-0000-4000-8000-000000000001"),
                name: "Synthetic".into(),
                icon_id: "folder".into(),
            })
            .unwrap();
    }
    let id = vault.categories[0].id.clone();
    vault
        .upsert_category(Category {
            id,
            name: "Changed at limit".into(),
            icon_id: "x".repeat(64),
        })
        .unwrap();
    assert_eq!(vault.categories[0].name, "Changed at limit");
    assert_eq!(vault.categories[0].icon_id, "x".repeat(64));
    let before = vault.clone();
    assert_eq!(
        vault.upsert_category(Category {
            id: GROUP_ID.into(),
            name: "One too many".into(),
            icon_id: "key".into(),
        }),
        Err(pqvault_core::CoreError::LimitExceeded)
    );
    assert_eq!(vault, before);
}
