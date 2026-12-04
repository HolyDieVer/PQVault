use pqvault_core::password::{GenerationError, generate_password};

const TYPES: [&[u8]; 4] = [
    b"abcdefghijklmnopqrstuvwxyz",
    b"ABCDEFGHIJKLMNOPQRSTUVWXYZ",
    b"0123456789",
    b"!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~",
];

#[test]
fn every_valid_length_and_type_combination_has_exact_length_allowed_bytes_and_all_types() {
    for mask in 1_u8..=15 {
        for length in mask.count_ones() as usize..=30 {
            for _ in 0..8 {
                let password = generate_password(length, mask).unwrap();
                assert_eq!(password.len(), length);
                assert!(password.iter().all(|byte| {
                    TYPES.iter().enumerate().any(|(index, alphabet)| {
                        mask & (1 << index) != 0 && alphabet.contains(byte)
                    })
                }));
                for (index, alphabet) in TYPES.iter().enumerate() {
                    if mask & (1 << index) != 0 {
                        assert!(password.iter().any(|byte| alphabet.contains(byte)));
                    }
                }
            }
        }
    }
}

#[test]
fn length_one_works_for_each_single_type() {
    for mask in [1, 2, 4, 8] {
        assert_eq!(generate_password(1, mask).unwrap().len(), 1);
    }
}

#[test]
fn invalid_settings_are_rejected_without_adjustment() {
    for length in [0, 31, usize::MAX] {
        assert!(matches!(
            generate_password(length, 1),
            Err(GenerationError::InvalidLength)
        ));
    }
    assert!(matches!(
        generate_password(30, 0),
        Err(GenerationError::NoTypes)
    ));
    for mask in [16, 17, 255] {
        assert!(matches!(
            generate_password(30, mask),
            Err(GenerationError::InvalidTypes)
        ));
    }
    for (length, mask) in [(1, 3), (2, 7), (3, 15)] {
        assert!(matches!(
            generate_password(length, mask),
            Err(GenerationError::TooShort)
        ));
    }
}
