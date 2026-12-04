use pqvault_ffi::SessionStore;
use pqvault_pqc::{KemPrivateKey, MlDsaSigningKey};

#[test]
fn a_real_vault_transfers_to_a_new_master_password_with_authenticated_pqc() {
    let receiver = KemPrivateKey::generate().unwrap();
    let sender = MlDsaSigningKey::generate().unwrap();
    let context = [17u8; 32];
    let mut sessions = SessionStore::default();
    let source = sessions.create(b"synthetic-source-master").unwrap();
    sessions.upsert(source, r#"{"id":"44444444-4444-4444-8444-444444444444","title":"Transfer fixture","username":"synthetic","password":"synthetic-transferred-password","url":"https://example.invalid","notes":"test-only shared note","category":null,"created_at":1,"modified_at":1}"#).unwrap();
    let bytes = sessions
        .share(source, &receiver.public_key(), &sender, &context)
        .unwrap();
    assert!(
        !bytes
            .windows(b"synthetic-transferred-password".len())
            .any(|w| w == b"synthetic-transferred-password")
    );
    let imported = sessions
        .receive_share(
            &bytes,
            &receiver,
            &sender.verifying_key(),
            &context,
            b"synthetic-new-master",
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
    assert!(sessions.unlock(&local, b"synthetic-source-master").is_err());
    let reopened = sessions.unlock(&local, b"synthetic-new-master").unwrap();
    assert!(
        sessions
            .snapshot(reopened)
            .unwrap()
            .contains("Transfer fixture")
    );
    let other = KemPrivateKey::generate().unwrap();
    assert!(
        sessions
            .receive_share(
                &bytes,
                &other,
                &sender.verifying_key(),
                &context,
                b"test-only"
            )
            .is_err()
    );
    let wrong_sender = MlDsaSigningKey::generate().unwrap();
    assert!(
        sessions
            .receive_share(
                &bytes,
                &receiver,
                &wrong_sender.verifying_key(),
                &context,
                b"test-only"
            )
            .is_err()
    );
    assert!(
        sessions
            .receive_share(
                &bytes,
                &receiver,
                &sender.verifying_key(),
                &[18; 32],
                b"test-only"
            )
            .is_err()
    );
    for index in [0, 8, 12, 24, 28, 40, bytes.len() - 1] {
        let mut changed = bytes.clone();
        changed[index] ^= 1;
        assert!(
            sessions
                .receive_share(
                    &changed,
                    &receiver,
                    &sender.verifying_key(),
                    &context,
                    b"test-only"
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
        assert!(
            sessions
                .receive_share(
                    &bytes,
                    &receiver,
                    &sender.verifying_key(),
                    &[0; 32],
                    b"test-only"
                )
                .is_err()
        );
    }
}
