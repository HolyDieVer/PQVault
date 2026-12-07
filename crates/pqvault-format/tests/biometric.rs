use pqvault_core::{Entry, Vault};
use pqvault_crypto::{SecretKey, decrypt, derive_key, encrypt};
use pqvault_format::{
    FormatError, KdfParams, biometric_material, change_password, inspect_header, open,
    open_biometric_session, open_session, seal,
};

const MASTER: &[u8] = b"biometric-synthetic-master";

fn params() -> KdfParams {
    KdfParams {
        memory_kib: 8192,
        iterations: 1,
        parallelism: 1,
    }
}

fn fixture() -> Vault {
    let mut vault = Vault::default();
    vault
        .insert(Entry::new("Synthetic biometric", "fixture", "test-only-secret").unwrap())
        .unwrap();
    vault
}

#[test]
fn material_is_exact_versioned_kek_context_and_v1_password_remains_portable() {
    let vault = fixture();
    let file = seal(&vault, MASTER, params()).unwrap();
    let (_, key) = open_session(&file, MASTER).unwrap();
    let material = biometric_material(&file, MASTER, &key).unwrap();
    assert_eq!(material.len(), 96);
    assert_eq!(&material[..16], b"PQBIOKEY\x01\x00\x01\x00\x01\x00\x01\x00");
    assert_eq!(&material[16..64], &file[..48]);
    let header = inspect_header(&file).unwrap();
    let derived = derive_key(MASTER, &header.salt, header.params).unwrap();
    assert!(material[64..] == derived.as_bytes()[..]);
    assert_eq!(
        &file[..20],
        b"PQVAULT\0\x01\x00\x01\x00\x01\x00\x01\x00\x00\x00\x00\x00"
    );
    assert_eq!(open_biometric_session(&file, &material).unwrap().0, vault);
    assert_eq!(open(&file, MASTER).unwrap(), vault);
}

#[test]
fn enrollment_requires_fresh_master_and_current_authenticated_key_context() {
    let vault = fixture();
    let file = seal(&vault, MASTER, params()).unwrap();
    let (_, key) = open_session(&file, MASTER).unwrap();
    assert!(biometric_material(&file, b"wrong-fresh-master", &key).is_err());
    assert!(biometric_material(&file, b"", &key).is_err());
    assert!(biometric_material(&file, &[42; 1025], &key).is_err());
    let unrelated = seal(&Vault::default(), MASTER, params()).unwrap();
    let (_, other_key) = open_session(&unrelated, MASTER).unwrap();
    assert!(biometric_material(&file, MASTER, &other_key).is_err());
    let mut copied_context = unrelated;
    copied_context[..48].copy_from_slice(&file[..48]);
    assert!(biometric_material(&copied_context, MASTER, &key).is_err());
    // A failed request does not mutate either the file or the retained key.
    assert_eq!(open(&key.seal(&vault).unwrap(), MASTER).unwrap(), vault);
    assert!(biometric_material(&file, MASTER, &key).is_ok());
}

#[test]
fn material_rejects_short_extra_unknown_ids_context_and_wrong_kek() {
    let file = seal(&fixture(), MASTER, params()).unwrap();
    let (_, key) = open_session(&file, MASTER).unwrap();
    let material = biometric_material(&file, MASTER, &key).unwrap();
    for len in [0, 7, 16, 63, 64, 95] {
        assert!(open_biometric_session(&file, &material[..len]).is_err());
    }
    let mut extra = material.to_vec();
    extra.push(0);
    assert!(open_biometric_session(&file, &extra).is_err());
    assert!(open_biometric_session(&file, &vec![42; 1_048_576]).is_err());
    for offset in [0, 8, 10, 12, 14, 16, 24, 26, 28, 30, 32, 34, 36, 48, 64, 95] {
        let mut changed = material.to_vec();
        changed[offset] ^= 2;
        assert!(
            open_biometric_session(&file, &changed).is_err(),
            "accepted material offset {offset}"
        );
    }
    let rotated = change_password(&file, MASTER, b"new-synthetic-master").unwrap();
    assert!(open_biometric_session(&rotated, &material).is_err());
    let other_file = seal(&fixture(), MASTER, params()).unwrap();
    assert!(open_biometric_session(&other_file, &material).is_err());
}

#[test]
fn both_readers_reject_header_wrapper_body_bounds_and_trailing_tampering() {
    let file = seal(&fixture(), MASTER, params()).unwrap();
    let (_, key) = open_session(&file, MASTER).unwrap();
    let material = biometric_material(&file, MASTER, &key).unwrap();
    for offset in [
        0,
        8,
        10,
        12,
        14,
        16,
        18,
        20,
        24,
        28,
        32,
        48,
        60,
        72,
        80,
        127,
        128,
        file.len() - 1,
    ] {
        let mut changed = file.clone();
        changed[offset] ^= 1;
        assert!(
            open_biometric_session(&changed, &material).is_err(),
            "accepted file offset {offset}"
        );
        assert!(biometric_material(&changed, MASTER, &key).is_err());
    }
    for len in [0, 7, 47, 79, 127, 143, file.len() - 1] {
        assert!(open_biometric_session(&file[..len], &material).is_err());
        assert!(biometric_material(&file[..len], MASTER, &key).is_err());
    }
    let mut changed = file.clone();
    changed.push(0);
    assert!(open_biometric_session(&changed, &material).is_err());
    let huge = vec![0; 16 * 1024 * 1024 + 145];
    assert!(open_biometric_session(&huge, &material).is_err());
    let mut same_nonces = file.clone();
    same_nonces[60..72].copy_from_slice(&file[48..60]);
    assert!(open_biometric_session(&same_nonces, &material).is_err());
}

// Build authenticated malicious plaintext so failure cannot be attributed to AEAD.
fn authenticated_payload(file: &[u8], payload: &[u8]) -> Vec<u8> {
    let header = inspect_header(file).unwrap();
    let kek = derive_key(MASTER, &header.salt, header.params).unwrap();
    let raw_dek = decrypt(&kek, &header.wrapping_nonce, &file[..80], &file[80..128]).unwrap();
    let dek = SecretKey::from_bytes(raw_dek.as_slice().try_into().unwrap());
    let mut result = file[..80].to_vec();
    result[72..80].copy_from_slice(&((payload.len() + 16) as u64).to_le_bytes());
    let wrapped = encrypt(&kek, &header.wrapping_nonce, &result, dek.as_bytes()).unwrap();
    result.extend_from_slice(&wrapped);
    let body = encrypt(&dek, &header.payload_nonce, &result, payload).unwrap();
    result.extend_from_slice(&body);
    result
}

#[test]
fn copied_context_with_valid_fresh_master_cannot_bypass_current_session_kek() {
    let vault = fixture();
    let original = seal(&vault, MASTER, params()).unwrap();
    let (_, key) = open_session(&original, MASTER).unwrap();
    let header = inspect_header(&original).unwrap();
    let alternative_master = b"unrelated-synthetic-master";
    let alternative_kek = derive_key(alternative_master, &header.salt, header.params).unwrap();
    let dek = SecretKey::random().unwrap();
    let mut malicious = original[..80].to_vec();
    let payload = serde_json::to_vec(&vault).unwrap();
    malicious[72..80].copy_from_slice(&((payload.len() + 16) as u64).to_le_bytes());
    let wrapped = encrypt(
        &alternative_kek,
        &header.wrapping_nonce,
        &malicious,
        dek.as_bytes(),
    )
    .unwrap();
    malicious.extend_from_slice(&wrapped);
    let ciphertext = encrypt(&dek, &header.payload_nonce, &malicious, &payload).unwrap();
    malicious.extend_from_slice(&ciphertext);
    assert_eq!(&malicious[..48], &original[..48]);
    assert_eq!(open(&malicious, alternative_master).unwrap(), vault);
    assert!(biometric_material(&malicious, alternative_master, &key).is_err());
    assert!(biometric_material(&original, MASTER, &key).is_ok());
}

#[test]
fn authenticated_invalid_json_and_model_never_release_a_key() {
    let file = seal(&fixture(), MASTER, params()).unwrap();
    let (_, key) = open_session(&file, MASTER).unwrap();
    let material = biometric_material(&file, MASTER, &key).unwrap();
    let mut model = serde_json::to_value(fixture()).unwrap();
    model["entries"][0]["id"] = serde_json::json!("");
    for payload in [
        b"{invalid".to_vec(),
        serde_json::to_vec(&model).unwrap(),
        b"{\"entries\":[],\"categories\":[],\"unknown\":true}".to_vec(),
    ] {
        let malicious = authenticated_payload(&file, &payload);
        assert!(matches!(
            open(&malicious, MASTER),
            Err(FormatError::InvalidModel)
        ));
        assert!(matches!(
            open_biometric_session(&malicious, &material),
            Err(FormatError::InvalidModel)
        ));
        assert!(matches!(
            biometric_material(&malicious, MASTER, &key),
            Err(FormatError::InvalidModel)
        ));
    }
}

#[test]
fn original_material_reopens_growing_shrinking_saves_with_fresh_dek() {
    let vault = fixture();
    let initial = seal(&vault, MASTER, params()).unwrap();
    let (_, key) = open_session(&initial, MASTER).unwrap();
    let material = biometric_material(&initial, MASTER, &key).unwrap();
    let (mut current, biometric_key) = open_biometric_session(&initial, &material).unwrap();
    current.entries[0].notes = "synthetic longer payload".repeat(128);
    let larger = biometric_key.seal(&current).unwrap();
    assert!(larger.len() > initial.len());
    current.entries[0].notes.clear();
    current.entries.clear();
    let smaller = biometric_key.seal(&current).unwrap();
    assert!(smaller.len() < initial.len());
    let first_header = inspect_header(&initial).unwrap();
    let kek = derive_key(MASTER, &first_header.salt, first_header.params).unwrap();
    let first_dek = decrypt(
        &kek,
        &first_header.wrapping_nonce,
        &initial[..80],
        &initial[80..128],
    )
    .unwrap();
    for file in [&larger, &smaller] {
        assert_eq!(&file[..48], &initial[..48]);
        let header = inspect_header(file).unwrap();
        let dek = decrypt(&kek, &header.wrapping_nonce, &file[..80], &file[80..128]).unwrap();
        assert!(dek.as_slice() != first_dek.as_slice());
        assert_eq!(
            open_biometric_session(file, &material).unwrap().0,
            open(file, MASTER).unwrap()
        );
    }
    assert_eq!(
        open_biometric_session(&smaller, &material).unwrap().0,
        current
    );
}
