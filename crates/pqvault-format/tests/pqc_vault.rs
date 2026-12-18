use pqvault_core::{Entry, Vault};
use pqvault_format::{
    FormatError, MAX_PQC_FILE_BYTES, OwnerKeys, inspect_pqc_header, open_pqc, seal_pqc,
};

fn fixture() -> Vault {
    let mut vault = Vault::default();
    let entry: Entry = serde_json::from_str(
        r#"{"id":"11111111-1111-4111-8111-111111111111","title":"Synthetic account","username":"test-user","password":"test-only-password","url":"https://example.invalid","notes":"fixture","category":null,"created_at":1,"modified_at":1}"#,
    )
    .unwrap();
    vault.insert(entry).unwrap();
    vault
}

#[test]
fn vault_data_requires_matching_private_key() {
    let vault = fixture();
    let owner = OwnerKeys::generate().unwrap();
    let file = seal_pqc(&vault, &owner).unwrap();
    assert_eq!(&file[..8], b"PQVAULT\0");
    assert_eq!(&file[8..10], &2_u16.to_le_bytes());
    assert_eq!(&file[10..12], &1_u16.to_le_bytes());
    assert_eq!(&file[24..28], &4565_u32.to_le_bytes());
    assert!(!file.windows(18).any(|w| w == b"test-only-password"));
    assert_eq!(open_pqc(&file, &owner).unwrap(), vault);
    assert!(open_pqc(&file, &OwnerKeys::generate().unwrap()).is_err());
    let mut old_version = file.clone();
    old_version[8..10].copy_from_slice(&1_u16.to_le_bytes());
    assert!(matches!(
        open_pqc(&old_version, &owner),
        Err(FormatError::Unsupported)
    ));
}

#[test]
fn inspection_reports_framing_without_authenticating_it() {
    let owner = OwnerKeys::generate().unwrap();
    let mut file = seal_pqc(&fixture(), &owner).unwrap();
    let header = inspect_pqc_header(&file).unwrap();
    assert_eq!(header.nonce.as_slice(), &file[12..24]);
    assert_eq!(header.generation_id.as_slice(), &file[36..68]);
    assert_eq!(header.ciphertext_bytes, file.len() - 4633);
    file[36] ^= 1;
    assert!(inspect_pqc_header(&file).is_ok());
    assert!(open_pqc(&file, &owner).is_err());
}

#[test]
fn every_outer_envelope_and_body_region_is_authenticated() {
    let owner = OwnerKeys::generate().unwrap();
    let file = seal_pqc(&fixture(), &owner).unwrap();
    let mut offsets = vec![0, 7, 8, 9, 10, 11, 12, 23, 24, 27, 28, 35, 36, 67];
    offsets.extend(
        [
            0, 7, 8, 9, 10, 11, 12, 43, 44, 75, 76, 107, 108, 119, 120, 1207, 1208, 1239, 1240,
            1255, 1256, 4564,
        ]
        .map(|offset| 68 + offset),
    );
    offsets.extend([4633, file.len() - 17, file.len() - 1]);
    for offset in offsets {
        let mut changed = file.clone();
        changed[offset] ^= 1;
        assert!(
            open_pqc(&changed, &owner).is_err(),
            "accepted tamper at {offset}"
        );
    }
}

#[test]
fn truncation_trailing_bytes_and_overflowing_lengths_fail_closed() {
    let owner = OwnerKeys::generate().unwrap();
    let file = seal_pqc(&fixture(), &owner).unwrap();
    for len in 0..file.len() {
        assert!(open_pqc(&file[..len], &owner).is_err(), "length {len}");
    }
    let mut trailing = file.clone();
    trailing.push(0);
    assert!(matches!(
        inspect_pqc_header(&trailing),
        Err(FormatError::Malformed)
    ));
    // Consistent framing still cannot authenticate an altered length/body.
    let length = (trailing.len() - 4633) as u64;
    trailing[28..36].copy_from_slice(&length.to_le_bytes());
    assert!(inspect_pqc_header(&trailing).is_ok());
    assert!(open_pqc(&trailing, &owner).is_err());
    for length in [0, 15, (16 * 1024 * 1024 + 17) as u64, u64::MAX] {
        let mut changed = file.clone();
        changed[28..36].copy_from_slice(&length.to_le_bytes());
        assert!(matches!(
            open_pqc(&changed, &owner),
            Err(FormatError::LimitExceeded)
        ));
    }
    for length in [0_u32, 4564, 4566, u32::MAX] {
        let mut changed = file.clone();
        changed[24..28].copy_from_slice(&length.to_le_bytes());
        assert!(matches!(
            open_pqc(&changed, &owner),
            Err(FormatError::Malformed)
        ));
    }
}

#[test]
fn parser_accepts_exact_file_bound_and_rejects_one_more_byte() {
    let owner = OwnerKeys::generate().unwrap();
    let mut file = seal_pqc(&Vault::default(), &owner).unwrap();
    file.resize(MAX_PQC_FILE_BYTES, 0);
    file[28..36].copy_from_slice(&16_777_232_u64.to_le_bytes());
    assert_eq!(
        inspect_pqc_header(&file).unwrap().ciphertext_bytes,
        16_777_232
    );
    // Inspection is only structural; fabricated ciphertext never opens.
    assert!(open_pqc(&file, &owner).is_err());
    file.push(0);
    assert!(matches!(
        inspect_pqc_header(&file),
        Err(FormatError::LimitExceeded)
    ));
    assert!(matches!(
        open_pqc(&file, &owner),
        Err(FormatError::LimitExceeded)
    ));
}

#[test]
fn each_save_has_fresh_generation_nonce_envelope_and_ciphertext() {
    let owner = OwnerKeys::generate().unwrap();
    let vault = fixture();
    let first = seal_pqc(&vault, &owner).unwrap();
    let second = seal_pqc(&vault, &owner).unwrap();
    assert_ne!(&first[12..24], &second[12..24]);
    assert_ne!(&first[36..68], &second[36..68]);
    assert_ne!(&first[68..4633], &second[68..4633]);
    assert_ne!(&first[4633..], &second[4633..]);
    assert_eq!(open_pqc(&first, &owner).unwrap(), vault);
    assert_eq!(open_pqc(&second, &owner).unwrap(), vault);
}

#[test]
fn deterministic_bounded_hostile_parser_and_mutation_regression() {
    let owner = OwnerKeys::generate().unwrap();
    let file = seal_pqc(&Vault::default(), &owner).unwrap();
    // Fixed xorshift seed and bounded corpus: this is a regression exercise,
    // not a formal fuzz campaign. It uses only the public parser/reader APIs.
    let mut state = 0x7061_7273_6572_7632_u64;
    for case in 0..128 {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        let len = (state as usize) % 5000;
        let mut hostile = vec![0; len];
        for byte in &mut hostile {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            *byte = state as u8;
        }
        assert!(inspect_pqc_header(&hostile).is_err(), "hostile case {case}");
        assert!(open_pqc(&hostile, &owner).is_err(), "hostile case {case}");

        let mut changed = file.clone();
        let offset = (state as usize) % changed.len();
        changed[offset] ^= 1 << (case % 8);
        assert!(open_pqc(&changed, &owner).is_err(), "mutation case {case}");
    }
    assert_eq!(open_pqc(&file, &owner).unwrap(), Vault::default());
}
