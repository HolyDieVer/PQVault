use pqvault_pqc::{
    Error, HybridKeyExchange, KemPrivateKey, KemPublicKey, MlDsaSigningKey, MlDsaVerifyingKey,
    SlhDsaSignature, UnsupportedHybrid, UnsupportedSlhDsa, receive_dek, share_dek,
};

#[test]
fn ml_kem_roundtrip_and_implicit_rejection() {
    let recipient = KemPrivateKey::generate().unwrap();
    let public = recipient.public_key();
    let (ciphertext, sender_secret) = public.encapsulate().unwrap();
    let receiver_secret = recipient.decapsulate(&ciphertext).unwrap();
    assert_eq!(sender_secret.as_bytes(), receiver_secret.as_bytes());
    let mut corrupted = ciphertext;
    corrupted[0] ^= 1;
    // FIPS 203 requires implicit rejection, not an observable validity error.
    let rejected = recipient.decapsulate(&corrupted).unwrap();
    assert_ne!(sender_secret.as_bytes(), rejected.as_bytes());
    assert!(recipient.decapsulate(&corrupted[..1087]).is_err());
    assert!(KemPrivateKey::from_seed(&[0; 63]).is_err());
    assert!(KemPublicKey::from_bytes(&[0; 1183]).is_err());
    assert!(KemPublicKey::from_bytes(&[255; 1184]).is_err());
}

#[test]
fn ml_dsa_authenticates_message_and_context() {
    let signer = MlDsaSigningKey::generate().unwrap();
    let verifier = signer.verifying_key();
    let signature = signer.sign(b"synthetic message", b"test-context").unwrap();
    verifier
        .verify(b"synthetic message", b"test-context", &signature)
        .unwrap();
    assert!(
        verifier
            .verify(b"changed", b"test-context", &signature)
            .is_err()
    );
    assert!(
        verifier
            .verify(b"synthetic message", b"changed-context", &signature)
            .is_err()
    );
    let wrong = MlDsaSigningKey::generate().unwrap().verifying_key();
    assert!(
        wrong
            .verify(b"synthetic message", b"test-context", &signature)
            .is_err()
    );
    assert!(MlDsaVerifyingKey::from_bytes(&[0; 1951]).is_err());
    assert!(MlDsaSigningKey::from_seed(&[0; 31]).is_err());
    assert!(signer.sign(b"message", &[0; 256]).is_err());
    assert!(verifier.verify(b"message", b"context", &[0; 3308]).is_err());
}

#[test]
fn signed_transfer_releases_only_authenticated_recipient_dek() {
    let recipient = KemPrivateKey::generate().unwrap();
    let signer = MlDsaSigningKey::generate().unwrap();
    let trusted_sender = signer.verifying_key();
    let context = [7; 32];
    let dek = [19; 32]; // Synthetic fixture, never a real user key.
    let envelope = share_dek(&dek, &recipient.public_key(), &signer, &context).unwrap();
    assert_eq!(
        receive_dek(&envelope, &recipient, &trusted_sender, &context)
            .unwrap()
            .as_bytes(),
        &dek
    );
    let wrong_recipient = KemPrivateKey::generate().unwrap();
    assert!(receive_dek(&envelope, &wrong_recipient, &trusted_sender, &context).is_err());
    let untrusted_sender = MlDsaSigningKey::generate().unwrap().verifying_key();
    assert!(receive_dek(&envelope, &recipient, &untrusted_sender, &context).is_err());
    assert!(receive_dek(&envelope, &recipient, &trusted_sender, &[8; 32]).is_err());
    // Every wire region, including version/suite/context/KEM/tag/signature, is bound.
    for offset in [
        0,
        8,
        10,
        12,
        44,
        76,
        108,
        120,
        1207,
        1208,
        1255,
        envelope.len() - 1,
    ] {
        let mut modified = envelope.clone();
        modified[offset] ^= 1;
        assert!(
            receive_dek(&modified, &recipient, &trusted_sender, &context).is_err(),
            "tamper offset {offset}"
        );
    }
    assert!(
        receive_dek(
            &envelope[..envelope.len() - 1],
            &recipient,
            &trusted_sender,
            &context
        )
        .is_err()
    );
    let mut appended = envelope.clone();
    appended.push(0);
    assert!(receive_dek(&appended, &recipient, &trusted_sender, &context).is_err());
}

#[test]
fn a_valid_sender_signature_does_not_bypass_wrapping_authentication() {
    let recipient = KemPrivateKey::generate().unwrap();
    let sender = MlDsaSigningKey::generate().unwrap();
    let context = [29; 32];
    let original = share_dek(&[17; 32], &recipient.public_key(), &sender, &context).unwrap();
    for offset in [120, 1208, 1255] {
        let mut envelope = original.clone();
        envelope[offset] ^= 1;
        // Model a trusted sender supplying a malformed KEM/AEAD payload. AEAD
        // still gates DEK release even after its outer signature is valid.
        let signature = sender
            .sign(&envelope[..1256], b"PQVault DEK transfer v1")
            .unwrap();
        envelope[1256..].copy_from_slice(&signature);
        assert!(matches!(
            receive_dek(&envelope, &recipient, &sender.verifying_key(), &context),
            Err(Error::Authentication)
        ));
    }
}

#[test]
fn exported_seeds_restore_the_same_recipient_and_sender() {
    let recipient = KemPrivateKey::generate().unwrap();
    let sender = MlDsaSigningKey::generate().unwrap();
    let recipient_seed = recipient.export_seed().unwrap();
    let sender_seed = sender.export_seed();
    let restored_recipient = KemPrivateKey::from_seed(&*recipient_seed).unwrap();
    let restored_sender = MlDsaSigningKey::from_seed(&*sender_seed).unwrap();
    assert_eq!(
        restored_recipient.public_key().as_bytes(),
        recipient.public_key().as_bytes()
    );
    assert_eq!(
        restored_sender.verifying_key().as_bytes(),
        sender.verifying_key().as_bytes()
    );
    let context = [23; 32];
    let envelope = share_dek(&[11; 32], &recipient.public_key(), &sender, &context).unwrap();
    assert_eq!(
        receive_dek(
            &envelope,
            &restored_recipient,
            &restored_sender.verifying_key(),
            &context
        )
        .unwrap()
        .as_bytes(),
        &[11; 32]
    );
}

#[test]
fn unsupported_schemes_never_fall_back() {
    assert!(matches!(
        UnsupportedHybrid.exchange(&[], &[]),
        Err(Error::UnsupportedAlgorithm)
    ));
    assert!(matches!(
        UnsupportedSlhDsa.sign(&[], b"message"),
        Err(Error::UnsupportedAlgorithm)
    ));
    assert!(matches!(
        UnsupportedSlhDsa.verify(&[], b"message", &[]),
        Err(Error::UnsupportedAlgorithm)
    ));
}
