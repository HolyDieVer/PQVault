use pqvault_core::{Category, Entry, Vault};
use pqvault_format::{
    FormatError, MAX_PQC_FILE_BYTES, MAX_VAULT_BYTES, OwnerKeys, inspect_pqc_header, open_pqc,
    seal_pqc,
};

fn entry(index: usize) -> Entry {
    Entry {
        id: format!("{index:08x}-1111-4111-8111-111111111111"),
        title: format!("Synthetic {index}"),
        username: "fixture user".into(),
        password: "fixture password".into(),
        url: "https://example.invalid/fixture".into(),
        notes: "Synthetic note with a newline\nand Unicode: тест".into(),
        category: None,
        icon_id: "key".into(),
        created_at: 1,
        modified_at: 1,
    }
}

fn fixture() -> Vault {
    let mut vault = Vault::default();
    let category_id = "33333333-3333-4333-8333-333333333333".to_owned();
    vault
        .add_category(Category {
            id: category_id.clone(),
            name: "Synthetic group".to_owned(),
            icon_id: "folder".to_owned(),
        })
        .unwrap();
    let mut fixture_entry = entry(1);
    fixture_entry.category = Some(category_id);
    vault.insert(fixture_entry).unwrap();
    vault
}

#[test]
fn encrypted_vault_restores_every_entry_category_and_icon_field() {
    let mut vault = fixture();
    vault.categories[0].icon_id = "discord".into();
    vault.entries[0].icon_id = "steam".into();
    let mut ungrouped = entry(2);
    ungrouped.icon_id = "future-provider_2".into();
    vault.insert(ungrouped).unwrap();
    let owner = OwnerKeys::generate().unwrap();
    let file = seal_pqc(&vault, &owner).unwrap();
    assert_eq!(open_pqc(&file, &owner).unwrap(), vault);
    for text in [b"fixture password".as_slice(), b"Synthetic group"] {
        assert!(!file.windows(text.len()).any(|window| window == text));
    }
}

#[test]
fn saves_support_growing_and_shrinking_models_and_keep_original_copies_openable() {
    let owner = OwnerKeys::generate().unwrap();
    let mut vault = fixture();
    let original = vault.clone();
    let first = seal_pqc(&vault, &owner).unwrap();
    vault.insert(entry(2)).unwrap();
    let grown = seal_pqc(&vault, &owner).unwrap();
    assert_eq!(open_pqc(&grown, &owner).unwrap(), vault);
    vault.entries.clear();
    let shrunk = seal_pqc(&vault, &owner).unwrap();
    assert!(shrunk.len() < grown.len());
    assert_eq!(open_pqc(&shrunk, &owner).unwrap(), vault);
    assert_eq!(open_pqc(&first, &owner).unwrap(), original);
}

#[test]
fn invalid_models_are_rejected_before_saving() {
    let owner = OwnerKeys::generate().unwrap();
    let mut vault = fixture();
    vault.entries[0].id.clear();
    assert!(matches!(
        seal_pqc(&vault, &owner),
        Err(FormatError::InvalidModel)
    ));
    let mut vault = fixture();
    vault.entries.push(vault.entries[0].clone());
    assert!(matches!(
        seal_pqc(&vault, &owner),
        Err(FormatError::InvalidModel)
    ));
    let mut vault = fixture();
    vault.categories.clear();
    assert!(matches!(
        seal_pqc(&vault, &owner),
        Err(FormatError::InvalidModel)
    ));
}

#[test]
fn model_serializer_accepts_exactly_16_mib_and_rejects_one_byte_more() {
    let owner = OwnerKeys::generate().unwrap();
    let mut vault = Vault::default();
    for index in 1..=16 {
        let mut fixture_entry = entry(index);
        fixture_entry.notes.clear();
        vault.insert(fixture_entry).unwrap();
    }
    let overhead = serde_json::to_vec(&vault).unwrap().len();
    for fixture_entry in &mut vault.entries[..15] {
        fixture_entry.notes = "x".repeat(1_048_576);
    }
    vault.entries[15].notes = "x".repeat(1_048_576 - overhead);
    assert_eq!(serde_json::to_vec(&vault).unwrap().len(), MAX_VAULT_BYTES);
    let file = seal_pqc(&vault, &owner).unwrap();
    assert_eq!(file.len(), MAX_PQC_FILE_BYTES);
    assert_eq!(
        inspect_pqc_header(&file).unwrap().ciphertext_bytes,
        MAX_VAULT_BYTES + 16
    );
    assert_eq!(open_pqc(&file, &owner).unwrap(), vault);
    vault.entries[15].notes.push('x');
    assert_eq!(
        serde_json::to_vec(&vault).unwrap().len(),
        MAX_VAULT_BYTES + 1
    );
    assert!(matches!(
        seal_pqc(&vault, &owner),
        Err(FormatError::LimitExceeded)
    ));
}

#[test]
fn old_development_files_are_rejected_without_a_v1_reader() {
    let old = include_bytes!("../../../tests/fixtures/legacy-icons-0.3.pqv");
    let owner = OwnerKeys::generate().unwrap();
    assert!(open_pqc(old, &owner).is_err());
    assert!(inspect_pqc_header(old).is_err());
}
