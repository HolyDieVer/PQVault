use pqvault_crypto::{KdfParams, SecretKey, decrypt, derive_key, encrypt};

fn params() -> KdfParams {
    KdfParams {
        memory_kib: 8192,
        iterations: 1,
        parallelism: 1,
    }
}

#[test]
fn encryption_authenticates_ciphertext_nonce_and_associated_data() {
    let key = SecretKey::from_bytes([7; 32]);
    let nonce = [5; 12];
    let ciphertext = encrypt(&key, &nonce, b"header", b"fixture plaintext").unwrap();
    assert_eq!(
        &*decrypt(&key, &nonce, b"header", &ciphertext).unwrap(),
        b"fixture plaintext"
    );
    assert!(decrypt(&key, &nonce, b"altered", &ciphertext).is_err());
    assert!(decrypt(&key, &[6; 12], b"header", &ciphertext).is_err());
    let mut altered = ciphertext;
    altered[0] ^= 1;
    assert!(decrypt(&key, &nonce, b"header", &altered).is_err());
}

#[test]
fn argon2_is_salt_and_password_specific() {
    let first = derive_key(b"fixture password", &[1; 16], params()).unwrap();
    let same = derive_key(b"fixture password", &[1; 16], params()).unwrap();
    let other_salt = derive_key(b"fixture password", &[2; 16], params()).unwrap();
    let other_password = derive_key(b"another fixture", &[1; 16], params()).unwrap();
    assert_eq!(first.as_bytes(), same.as_bytes());
    assert_ne!(first.as_bytes(), other_salt.as_bytes());
    assert_ne!(first.as_bytes(), other_password.as_bytes());
}

#[test]
fn kdf_rejects_resource_exhaustion_and_empty_passwords_before_derivation() {
    for invalid in [
        KdfParams {
            memory_kib: u32::MAX,
            ..params()
        },
        KdfParams {
            iterations: u32::MAX,
            ..params()
        },
        KdfParams {
            parallelism: 0,
            ..params()
        },
        KdfParams {
            memory_kib: 1,
            ..params()
        },
    ] {
        assert!(derive_key(b"fixture", &[1; 16], invalid).is_err());
    }
    assert!(derive_key(b"", &[1; 16], params()).is_err());
    assert!(derive_key(&vec![1; 65537], &[1; 16], params()).is_err());
}

#[test]
fn aes_256_gcm_matches_nist_zero_key_vector() {
    // NIST GCM example: 256-bit zero key, 96-bit zero IV, 128-bit zero message, no AAD.
    let expected = [
        0xce, 0xa7, 0x40, 0x3d, 0x4d, 0x60, 0x6b, 0x6e, 0x07, 0x4e, 0xc5, 0xd3, 0xba, 0xf3, 0x9d,
        0x18, 0xd0, 0xd1, 0xc8, 0xa7, 0x99, 0x99, 0x6b, 0xf0, 0x26, 0x5b, 0x98, 0xb5, 0xd4, 0x8a,
        0xb9, 0x19,
    ];
    let ciphertext = encrypt(&SecretKey::from_bytes([0; 32]), &[0; 12], b"", &[0; 16]).unwrap();
    assert_eq!(ciphertext, expected);
}
