mod common;

use common::{PASSWORD, key, package};
use pqvault_ffi::{Error, SessionStore};
use pqvault_pqc::{KemPrivateKey, MlDsaSigningKey};

#[test]
fn a_real_vault_transfers_to_destination_owner_keys_with_authenticated_pqc() {
    let receiver = KemPrivateKey::generate().unwrap();
    let sender = MlDsaSigningKey::generate().unwrap();
    let context = [17u8; 32];
    let mut sessions = SessionStore::default();
    let source_key = key(&mut sessions);
    let source = sessions.create(source_key).unwrap();
    sessions.upsert(source, r#"{"id":"44444444-4444-4444-8444-444444444444","title":"Transfer fixture","username":"synthetic","password":"synthetic-transferred-password","url":"https://example.invalid","notes":"test-only shared note","category":null,"created_at":1,"modified_at":1}"#).unwrap();
    let bytes = sessions
        .share(source, &receiver.public_key(), &sender, &context)
        .unwrap();
    assert!(
        !bytes
            .windows(b"synthetic-transferred-password".len())
            .any(|w| w == b"synthetic-transferred-password")
    );
    let destination_package = sessions.pqc_create_keys(b"synthetic-destination").unwrap();
    let destination = sessions
        .pqc_unlock_keys(&destination_package, b"synthetic-destination")
        .unwrap();
    let imported = sessions
        .receive_share(
            &bytes,
            &receiver,
            &sender.verifying_key(),
            &context,
            destination,
        )
        .unwrap();
    assert_eq!(
        sessions
            .reveal(imported, "44444444-4444-4444-8444-444444444444")
            .unwrap()
            .as_slice(),
        b"synthetic-transferred-password"
    );
    let local = sessions.save(imported).unwrap();
    sessions.close(imported).unwrap();
    assert_eq!(&local[8..10], &2u16.to_le_bytes());
    let wrong_owner = key(&mut sessions);
    assert!(sessions.unlock(&local, wrong_owner).is_err());
    let restored = sessions
        .pqc_unlock_keys(&destination_package, b"synthetic-destination")
        .unwrap();
    let reopened = sessions.unlock(&local, restored).unwrap();
    assert!(
        sessions
            .snapshot(reopened)
            .unwrap()
            .contains("Transfer fixture")
    );
    let other = KemPrivateKey::generate().unwrap();
    let destination = key(&mut sessions);
    assert!(
        sessions
            .receive_share(
                &bytes,
                &other,
                &sender.verifying_key(),
                &context,
                destination
            )
            .is_err()
    );
    assert!(matches!(
        sessions.pqc_close_keys(destination),
        Err(Error::Locked)
    ));
    let wrong_sender = MlDsaSigningKey::generate().unwrap();
    let destination = key(&mut sessions);
    assert!(
        sessions
            .receive_share(
                &bytes,
                &receiver,
                &wrong_sender.verifying_key(),
                &context,
                destination
            )
            .is_err()
    );
    assert!(matches!(
        sessions.pqc_close_keys(destination),
        Err(Error::Locked)
    ));
    let destination = key(&mut sessions);
    assert!(
        sessions
            .receive_share(
                &bytes,
                &receiver,
                &sender.verifying_key(),
                &[18; 32],
                destination
            )
            .is_err()
    );
    assert!(matches!(
        sessions.pqc_close_keys(destination),
        Err(Error::Locked)
    ));
    for index in [0, 8, 12, 24, 28, 40, bytes.len() - 1] {
        let destination = key(&mut sessions);
        let mut changed = bytes.clone();
        changed[index] ^= 1;
        assert!(
            sessions
                .receive_share(
                    &changed,
                    &receiver,
                    &sender.verifying_key(),
                    &context,
                    destination
                )
                .is_err()
        );
    }
}

#[test]
fn malformed_shares_fail_before_creating_a_session() {
    let receiver = KemPrivateKey::generate().unwrap();
    let sender = MlDsaSigningKey::generate().unwrap();
    let mut sessions = SessionStore::default();
    for bytes in [Vec::new(), vec![0; 36], vec![0; 32 * 1024 * 1024 + 1]] {
        let destination = sessions.pqc_unlock_keys(package(), PASSWORD).unwrap();
        assert!(
            sessions
                .receive_share(
                    &bytes,
                    &receiver,
                    &sender.verifying_key(),
                    &[0; 32],
                    destination
                )
                .is_err()
        );
    }
}

#[test]
fn receiving_at_capacity_consumes_destination_keys_and_preserves_live_sessions() {
    let receiver = KemPrivateKey::generate().unwrap();
    let sender = MlDsaSigningKey::generate().unwrap();
    let mut sessions = SessionStore::default();
    let source_key = key(&mut sessions);
    let source = sessions.create(source_key).unwrap();
    let bytes = sessions
        .share(source, &receiver.public_key(), &sender, &[0; 32])
        .unwrap();
    let before = sessions.snapshot(source).unwrap();
    for _ in 0..7 {
        let owner = key(&mut sessions);
        sessions.create(owner).unwrap();
    }
    let destination = key(&mut sessions);
    assert!(matches!(
        sessions.receive_share(
            &bytes,
            &receiver,
            &sender.verifying_key(),
            &[0; 32],
            destination
        ),
        Err(Error::Limit)
    ));
    assert!(matches!(
        sessions.pqc_close_keys(destination),
        Err(Error::Locked)
    ));
    assert_eq!(sessions.snapshot(source).unwrap(), before);
}
