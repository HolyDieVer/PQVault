use pqvault_crypto::{CryptoError, MAX_PASSWORD_BYTES, decrypt, derive_key};
use pqvault_format::{FormatError, KdfParams, OwnerKeys, open_owner_keys};

const PASSWORD: &[u8] = b"synthetic-master";

fn params() -> KdfParams {
    KdfParams {
        memory_kib: 8192,
        iterations: 1,
        parallelism: 1,
    }
}

#[test]
fn package_authenticates_password_and_restores_public_keys() {
    let keys = OwnerKeys::generate().unwrap();
    let package = keys.seal_package(PASSWORD, params()).unwrap();
    assert_eq!(package.len(), 320);
    assert_eq!(&package[..8], b"PQKEYB01");
    assert!(open_owner_keys(&package, b"wrong").is_err());
    let restored = open_owner_keys(&package, PASSWORD).unwrap();
    assert_eq!(keys.fingerprints(), restored.fingerprints());
    let mut damaged = package.clone();
    damaged[319] ^= 1;
    assert!(open_owner_keys(&damaged, PASSWORD).is_err());
}

#[test]
fn package_rejects_truncation_trailing_bytes_and_declared_lengths() {
    let keys = OwnerKeys::generate().unwrap();
    let package = keys.seal_package(PASSWORD, params()).unwrap();
    for len in [0, 7, 79, 127, 319] {
        assert!(matches!(
            open_owner_keys(&package[..len], PASSWORD),
            Err(FormatError::Malformed)
        ));
    }
    let mut trailing = package.clone();
    trailing.push(0);
    assert!(matches!(
        open_owner_keys(&trailing, PASSWORD),
        Err(FormatError::Malformed)
    ));
    for length in [0_u64, 16, 176, 191, 193, u64::MAX] {
        let mut changed = package.clone();
        changed[72..80].copy_from_slice(&length.to_le_bytes());
        assert!(matches!(
            open_owner_keys(&changed, PASSWORD),
            Err(FormatError::Malformed)
        ));
    }
}

#[test]
fn package_rejects_unknown_outer_ids_and_equal_nonces() {
    let keys = OwnerKeys::generate().unwrap();
    let package = keys.seal_package(PASSWORD, params()).unwrap();
    let mut bad_magic = package.clone();
    bad_magic[0] ^= 1;
    assert!(matches!(
        open_owner_keys(&bad_magic, PASSWORD),
        Err(FormatError::Malformed)
    ));
    for offset in [8, 10, 12, 14, 16, 18] {
        let mut changed = package.clone();
        changed[offset..offset + 2].copy_from_slice(&999_u16.to_le_bytes());
        assert!(matches!(
            open_owner_keys(&changed, PASSWORD),
            Err(FormatError::Unsupported)
        ));
    }
    let mut equal_nonces = package.clone();
    equal_nonces[60..72].copy_from_slice(&package[48..60]);
    assert!(matches!(
        open_owner_keys(&equal_nonces, PASSWORD),
        Err(FormatError::Malformed)
    ));
}

#[test]
fn package_authenticates_salt_kdf_nonces_wrapped_dek_and_body() {
    let keys = OwnerKeys::generate().unwrap();
    let package = keys.seal_package(PASSWORD, params()).unwrap();
    for offset in [20, 24, 28, 32, 47, 48, 59, 60, 71, 80, 127, 128, 319] {
        let mut changed = package.clone();
        changed[offset] ^= if matches!(offset, 24 | 28) { 3 } else { 1 };
        assert!(matches!(
            open_owner_keys(&changed, PASSWORD),
            Err(FormatError::Crypto(CryptoError::Authentication))
        ));
    }
}

#[test]
fn package_rejects_kdf_costs_before_derivation() {
    let keys = OwnerKeys::generate().unwrap();
    let package = keys.seal_package(PASSWORD, params()).unwrap();
    for (offset, costs) in [
        (20, &[0, 8191, 131_073, u32::MAX][..]),
        (24, &[0, 11, u32::MAX][..]),
        (28, &[0, 5, u32::MAX][..]),
    ] {
        for cost in costs {
            let mut changed = package.clone();
            changed[offset..offset + 4].copy_from_slice(&cost.to_le_bytes());
            assert!(matches!(
                open_owner_keys(&changed, PASSWORD),
                Err(FormatError::Crypto(CryptoError::InvalidParameters))
            ));
        }
    }
    for bad_params in [
        KdfParams {
            memory_kib: 8191,
            ..params()
        },
        KdfParams {
            iterations: 0,
            ..params()
        },
        KdfParams {
            parallelism: 5,
            ..params()
        },
    ] {
        assert!(matches!(
            keys.seal_package(PASSWORD, bad_params),
            Err(FormatError::Crypto(CryptoError::InvalidParameters))
        ));
    }
}

#[test]
fn package_sealing_uses_independent_salts_deks_and_distinct_nonces() {
    let keys = OwnerKeys::generate().unwrap();
    let first = keys.seal_package(PASSWORD, params()).unwrap();
    let second = keys.seal_package(PASSWORD, params()).unwrap();
    assert_ne!(&first[32..48], &second[32..48]);
    assert_ne!(&first[48..60], &first[60..72]);
    assert_ne!(&second[48..60], &second[60..72]);
    assert_ne!(&first[48..72], &second[48..72]);
    let mut deks = Vec::new();
    for package in [&first, &second] {
        assert_eq!(
            open_owner_keys(package, PASSWORD).unwrap().fingerprints(),
            keys.fingerprints()
        );
        let salt = package[32..48].try_into().unwrap();
        let nonce = package[48..60].try_into().unwrap();
        let kek = derive_key(PASSWORD, &salt, params()).unwrap();
        deks.push(decrypt(&kek, &nonce, &package[..80], &package[80..128]).unwrap());
    }
    assert!(deks[0].as_slice() != deks[1].as_slice());
    assert_ne!(
        keys.fingerprints(),
        OwnerKeys::generate().unwrap().fingerprints()
    );
}

#[test]
fn package_validates_password_bounds() {
    let keys = OwnerKeys::generate().unwrap();
    let package = keys.seal_package(PASSWORD, params()).unwrap();
    let excessive = vec![b'x'; MAX_PASSWORD_BYTES + 1];
    for password in [b"".as_slice(), excessive.as_slice()] {
        assert!(matches!(
            keys.seal_package(password, params()),
            Err(FormatError::Crypto(CryptoError::InvalidPassword))
        ));
        assert!(matches!(
            open_owner_keys(&package, password),
            Err(FormatError::Crypto(CryptoError::InvalidPassword))
        ));
    }
}
