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
