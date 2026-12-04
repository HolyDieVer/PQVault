use pqvault_core::{Category, Entry, Vault};
use pqvault_format::{KdfParams, change_password, open, seal};

fn params() -> KdfParams {
    KdfParams {
        memory_kib: 8192,
        iterations: 1,
        parallelism: 1,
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
    let mut entry = Entry::new("Synthetic account", "fixture user", "fixture password").unwrap();
    entry.url = "https://example.invalid/fixture".to_owned();
    entry.notes = "Synthetic note with a newline\nand Unicode: тест".to_owned();
    entry.category = Some(category_id);
    vault.insert(entry).unwrap();
    vault
}

#[test]
fn encrypted_vault_restores_all_entry_fields_and_hides_plaintext() {
    let vault = fixture();
    let file = seal(&vault, b"test-only master", params()).unwrap();
    assert_eq!(open(&file, b"test-only master").unwrap(), vault);
    assert!(
        !file
            .windows(b"fixture password".len())
            .any(|w| w == b"fixture password")
    );
    assert!(open(&file, b"incorrect fixture").is_err());
}

#[test]
fn password_rotation_preserves_records_and_invalidates_old_password() {
    let vault = fixture();
    let old = seal(&vault, b"old test-only", params()).unwrap();
    let new = change_password(&old, b"old test-only", b"new test-only").unwrap();
    assert_eq!(open(&new, b"new test-only").unwrap(), vault);
    assert!(open(&new, b"old test-only").is_err());
    assert_eq!(open(&old, b"old test-only").unwrap(), vault);
    assert!(change_password(&old, b"incorrect", b"new test-only").is_err());
}

#[test]
fn header_wrapping_key_and_body_tampering_are_rejected() {
    let file = seal(&fixture(), b"test-only master", params()).unwrap();
    for index in [32, 48, 60, 80, 127, 128, file.len() - 1] {
        let mut changed = file.clone();
        changed[index] ^= 1;
        assert!(
            open(&changed, b"test-only master").is_err(),
            "accepted tamper at {index}"
        );
    }
}

#[test]
fn malformed_versions_algorithms_kdf_and_lengths_fail_closed() {
    let file = seal(&Vault::default(), b"fixture", params()).unwrap();
    for offset in [8, 10, 12, 14, 16, 18] {
        let mut changed = file.clone();
        changed[offset..offset + 2].copy_from_slice(&999_u16.to_le_bytes());
        assert!(open(&changed, b"fixture").is_err());
    }
    let mut expensive = file.clone();
    expensive[20..24].copy_from_slice(&u32::MAX.to_le_bytes());
    assert!(open(&expensive, b"fixture").is_err());
    let mut excessive_length = file.clone();
    excessive_length[72..80].copy_from_slice(&u64::MAX.to_le_bytes());
    assert!(open(&excessive_length, b"fixture").is_err());
    for len in [0, 7, 79, 127, file.len() - 1] {
        assert!(open(&file[..len], b"fixture").is_err());
    }
    let mut trailing = file;
    trailing.push(0);
    assert!(open(&trailing, b"fixture").is_err());
}

#[test]
fn independent_saves_use_new_salts_and_nonces() {
    let first = seal(&Vault::default(), b"fixture", params()).unwrap();
    let second = seal(&Vault::default(), b"fixture", params()).unwrap();
    assert_ne!(&first[32..48], &second[32..48]);
    assert_ne!(&first[48..60], &second[48..60]);
    assert_ne!(&first[60..72], &second[60..72]);
    assert_ne!(&first[48..60], &first[60..72]);
}

#[test]
fn serialization_rejects_invalid_vault_models() {
    let mut vault = fixture();
    vault.entries[0].id.clear();
    assert!(seal(&vault, b"fixture", params()).is_err());
    assert!(seal(&Vault::default(), b"", params()).is_err());
}

#[test]
fn oversized_plaintext_is_rejected_during_serialization() {
    let mut vault = Vault::default();
    for index in 0..17 {
        let mut entry = Entry::new(format!("Fixture {index}"), "", "fixture").unwrap();
        entry.notes = "x".repeat(1_048_576);
        vault.insert(entry).unwrap();
    }
    assert!(seal(&vault, b"fixture", params()).is_err());
}

#[test]
fn password_rotation_rewraps_the_same_database_key() {
    use pqvault_crypto::{decrypt, derive_key};
    let old = seal(&Vault::default(), b"old fixture", params()).unwrap();
    let new = change_password(&old, b"old fixture", b"new fixture").unwrap();
    let old_kek = derive_key(b"old fixture", old[32..48].try_into().unwrap(), params()).unwrap();
    let new_kek = derive_key(b"new fixture", new[32..48].try_into().unwrap(), params()).unwrap();
    let old_dek = decrypt(
        &old_kek,
        old[48..60].try_into().unwrap(),
        &old[..80],
        &old[80..128],
    )
    .unwrap();
    let new_dek = decrypt(
        &new_kek,
        new[48..60].try_into().unwrap(),
        &new[..80],
        &new[80..128],
    )
    .unwrap();
    assert_eq!(old_dek.as_slice(), new_dek.as_slice());
    assert_ne!(&old[32..48], &new[32..48]);
    assert_ne!(&old[60..72], &new[60..72]);
}

#[test]
fn selected_and_future_icons_survive_authenticated_save_and_reopen() {
    let mut vault = fixture();
    vault.categories[0].icon_id = "discord".into();
    vault.entries[0].icon_id = "steam".into();
    let mut ungrouped = Entry::new("Synthetic future", "", "test-only").unwrap();
    ungrouped.icon_id = "future-provider_2".into();
    vault.insert(ungrouped).unwrap();
    let bytes = seal(&vault, b"test-only master", params()).unwrap();
    let reopened = open(&bytes, b"test-only master").unwrap();
    assert_eq!(reopened, vault);
    assert_eq!(reopened.categories[0].icon_id, "discord");
    assert_eq!(reopened.entries[0].icon_id, "steam");
    assert_eq!(reopened.entries[1].icon_id, "future-provider_2");
    assert_eq!(reopened.entries[1].category, None);
    let mut tampered = bytes;
    let last = tampered.len() - 1;
    tampered[last] ^= 1;
    assert!(open(&tampered, b"test-only master").is_err());
}

#[test]
fn actual_pre_icon_encrypted_fixture_opens_and_resaves_with_default_icons() {
    // Produced by the unmodified 0.3.0 model, before adding icon_id fields.
    let bytes = include_bytes!("../../../tests/fixtures/legacy-icons-0.3.pqv");
    let vault = open(bytes, b"legacy-test-only").unwrap();
    assert_eq!(vault.entries.len(), 1);
    assert_eq!(vault.categories.len(), 1);
    assert_eq!(vault.entries[0].title, "Synthetic account");
    assert_eq!(vault.entries[0].password, "fixture password");
    assert_eq!(vault.entries[0].icon_id, "key");
    assert_eq!(vault.categories[0].icon_id, "folder");
    assert_eq!(
        vault.entries[0].category.as_deref(),
        Some("33333333-3333-4333-8333-333333333333")
    );
    let updated = seal(&vault, b"legacy-test-only", params()).unwrap();
    assert_eq!(open(&updated, b"legacy-test-only").unwrap(), vault);
    assert!(open(bytes, b"wrong-test-only").is_err());
}

#[test]
fn working_key_rebuilds_both_aad_layers_and_rotates_the_dek() {
    use pqvault_crypto::{decrypt, derive_key};
    use pqvault_format::{inspect_header, open_session};
    let old = seal(&Vault::default(), b"key-test-only", params()).unwrap();
    let (mut vault, key) = open_session(&old, b"key-test-only").unwrap();
    vault
        .insert(Entry::new("Changed size", "", "synthetic secret").unwrap())
        .unwrap();
    let saved = key.seal(&vault).unwrap();
    let header = inspect_header(&old).unwrap();
    assert_eq!(inspect_header(&saved).unwrap().salt, header.salt);
    assert_eq!(open(&saved, b"key-test-only").unwrap(), vault);
    let kek = derive_key(b"key-test-only", &header.salt, header.params).unwrap();
    let dek = |file: &[u8]| {
        decrypt(
            &kek,
            file[48..60].try_into().unwrap(),
            &file[..80],
            &file[80..128],
        )
        .unwrap()
    };
    assert_ne!(dek(&old).as_slice(), dek(&saved).as_slice());
    for offset in [20, 24, 28, 32, 48, 60, 80, 127, 128, saved.len() - 1] {
        let mut tampered = saved.clone();
        tampered[offset] ^= 1;
        assert!(open_session(&tampered, b"key-test-only").is_err());
    }
    // This length is structurally consistent, so authentication must still reject it.
    let mut resized = saved.clone();
    resized.push(0);
    let len = (resized.len() - pqvault_format::HEADER_BYTES) as u64;
    resized[72..80].copy_from_slice(&len.to_le_bytes());
    assert!(inspect_header(&resized).is_ok());
    assert!(open_session(&resized, b"key-test-only").is_err());
    assert!(open_session(&saved, b"wrong-test-only").is_err());
    assert_eq!(open(&old, b"key-test-only").unwrap(), Vault::default());
}

#[test]
fn legacy_working_key_saves_growing_and_shrinking_models_without_migration() {
    use pqvault_format::open_session;
    let old = include_bytes!("../../../tests/fixtures/legacy-icons-0.3.pqv");
    let (mut vault, key) = open_session(old, b"legacy-test-only").unwrap();
    let original = vault.clone();
    vault
        .insert(Entry::new("Additional", "", "test-only").unwrap())
        .unwrap();
    let grown = key.seal(&vault).unwrap();
    assert_eq!(open(&grown, b"legacy-test-only").unwrap(), vault);
    vault.entries.clear();
    let shrunk = key.seal(&vault).unwrap();
    assert!(shrunk.len() < grown.len());
    assert_eq!(open(&shrunk, b"legacy-test-only").unwrap(), vault);
    assert_eq!(open(old, b"legacy-test-only").unwrap(), original);
    assert_eq!(u16::from_le_bytes(shrunk[8..10].try_into().unwrap()), 1);
    assert_eq!(&shrunk[16..20], &[0, 0, 0, 0]);
}
