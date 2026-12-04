use keepass::config::DatabaseVersion;
use pqvault_core::{Category, Entry, Vault};
use pqvault_kdbx::{Error, ImportPolicy, Warning, export, import};

const DB3: &[u8] = include_bytes!("../../../tests/fixtures/kdbx/test_db_with_password.kdbx");
const ATTACHMENTS: &[u8] =
    include_bytes!("../../../tests/fixtures/kdbx/test_db_kdbx3_with_attachments.kdbx");
const DB4: &[u8] =
    include_bytes!("../../../tests/fixtures/kdbx/test_db_kdbx4_with_password_argon2id.kdbx");
const DB41: &[u8] = include_bytes!("../../../tests/fixtures/kdbx/test_db_kdbx41_features.kdbx");

#[test]
fn upstream_kdbx_31_40_41_password_fixtures_import_without_modifying_source() {
    for (bytes, version, entries) in [
        (DB3, DatabaseVersion::KDB3(1), 6),
        (DB4, DatabaseVersion::KDB4(0), 2),
        (DB41, DatabaseVersion::KDB4(1), 2),
    ] {
        let before = bytes.to_vec();
        let imported = import(bytes, b"demopass", ImportPolicy::TrustedSource).unwrap();
        assert_eq!(imported.version(), version);
        assert_eq!(imported.vault().entries.len(), entries);
        assert_eq!(before, bytes);
        assert!(import(bytes, b"incorrect-synthetic", ImportPolicy::TrustedSource).is_err());
        assert!(matches!(
            import(bytes, b"demopass", ImportPolicy::Untrusted),
            Err(Error::UntrustedSource)
        ));
        imported.vault().validate().unwrap();
    }
}

#[test]
fn oversized_aggregate_export_is_rejected_before_encrypting() {
    let mut vault = Vault::default();
    for title in ["Synthetic one", "Synthetic two"] {
        let mut entry = Entry::new(title, "", "synthetic").unwrap();
        entry.notes = "x".repeat(600_000);
        vault.insert(entry).unwrap();
    }
    assert!(matches!(
        export(&vault, b"synthetic-only", true),
        Err(Error::ResourceLimit)
    ));
}

#[test]
fn invalid_variant_numeric_lengths_are_rejected_before_dependency_parser() {
    let mut malformed = DB4.to_vec();
    let pattern = b"\x05\x01\x00\x00\x00M\x08\x00\x00\x00";
    let pos = malformed
        .windows(pattern.len())
        .position(|w| w == pattern)
        .unwrap();
    malformed[pos] = 4; // UInt32 with an eight-byte payload must fail before read_u32.
    assert!(matches!(
        import(&malformed, b"demopass", ImportPolicy::TrustedSource),
        Err(Error::InvalidHeader)
    ));
}

#[test]
fn preserved_41_model_roundtrips_and_older_sources_do_not_upgrade_silently() {
    let original = import(DB41, b"demopass", ImportPolicy::TrustedSource).unwrap();
    assert!(matches!(
        original.export_preserved(b"demopass", false),
        Err(Error::AcknowledgementRequired)
    ));
    let bytes = original.export_preserved(b"demopass", true).unwrap();
    let reopened = import(&bytes, b"demopass", ImportPolicy::TrustedSource).unwrap();
    assert!(original.preserved() == reopened.preserved());
    let old = import(DB3, b"demopass", ImportPolicy::TrustedSource).unwrap();
    assert!(matches!(
        old.export_preserved(b"demopass", true),
        Err(Error::Unsupported)
    ));
}

#[test]
fn history_and_attachments_warn_before_projection_and_stay_in_retained_model() {
    let mut config = keepass::config::DatabaseConfig::default();
    // Cheap KDF for this synthetic fixture only.
    config.kdf_config = keepass::config::KdfConfig::Aes { rounds: 100 };
    let mut db = keepass::Database::with_config(config);
    let id = {
        let mut root = db.root_mut();
        let mut entry = root.add_entry();
        entry.set_unprotected("Title", "Synthetic history");
        entry.set_protected("Password", "synthetic-old-secret");
        entry.add_attachment(
            "fixture.txt",
            keepass::db::Value::unprotected(b"synthetic attachment".to_vec()),
        );
        entry.id()
    };
    db.entry_mut(id)
        .unwrap()
        .edit_tracking(|entry| entry.set_protected("Password", "synthetic-new-secret"));
    let mut bytes = Vec::new();
    db.save(
        &mut bytes,
        keepass::DatabaseKey::new().with_password("synthetic-only"),
    )
    .unwrap();
    let imported = import(&bytes, b"synthetic-only", ImportPolicy::TrustedSource).unwrap();
    assert!(imported.warnings().contains(&Warning::History));
    assert!(imported.warnings().contains(&Warning::Attachments));
    assert!(matches!(
        imported.project(false),
        Err(Error::AcknowledgementRequired)
    ));
    let retained = imported.preserved().entry(id).unwrap();
    assert_eq!(retained.get_password(), Some("synthetic-new-secret"));
    assert_eq!(
        retained.history.as_ref().unwrap().get_entries()[0].get_password(),
        Some("synthetic-old-secret")
    );
    assert_eq!(
        retained
            .attachments_named()
            .next()
            .unwrap()
            .1
            .data
            .get()
            .as_slice(),
        b"synthetic attachment"
    );
    let exported = imported.export_preserved(b"synthetic-only", true).unwrap();
    let reopened = import(&exported, b"synthetic-only", ImportPolicy::TrustedSource).unwrap();
    assert!(imported.preserved() == reopened.preserved());
}

#[test]
fn attachment_projection_requires_acknowledgement_and_original_stays_available() {
    let imported = import(ATTACHMENTS, b"demopass", ImportPolicy::TrustedSource).unwrap();
    assert!(imported.warnings().contains(&Warning::Attachments));
    let root = imported.preserved().root();
    let first = root
        .entries()
        .find(|e| e.get_title() == Some("first"))
        .unwrap();
    let a = first
        .attachments_named()
        .find(|(name, _)| *name == "a.txt")
        .unwrap()
        .1;
    assert_eq!(a.data.get().as_slice(), b"alpha");
    assert!(matches!(
        imported.project(false),
        Err(Error::AcknowledgementRequired)
    ));
    let vault = imported.project(true).unwrap();
    assert_eq!(vault.entries.len(), 2);
    assert!(vault.entries.iter().any(|e| e.title == "first"));
}

#[test]
fn export_requires_writer_warning_acknowledgement_and_preserves_supported_fields() {
    let mut vault = Vault::default();
    let cat = Category {
        id: "55555555-5555-4555-8555-555555555555".into(),
        name: "Synthetic category".into(),
        icon_id: "folder".into(),
    };
    vault.add_category(cat).unwrap();
    let mut entry = Entry::new("Synthetic account", "test-user", "synthetic-password").unwrap();
    entry.url = "https://example.invalid".into();
    entry.notes = "Unicode fixture: тест\nSecond line".into();
    entry.category = Some("55555555-5555-4555-8555-555555555555".into());
    entry.created_at = 1_700_000_000;
    entry.modified_at = 1_700_000_100;
    vault.insert(entry).unwrap();
    assert!(matches!(
        export(&vault, b"synthetic-export-master", false),
        Err(Error::AcknowledgementRequired)
    ));
    let bytes = export(&vault, b"synthetic-export-master", true).unwrap();
    let reopened = import(
        &bytes,
        b"synthetic-export-master",
        ImportPolicy::TrustedSource,
    )
    .unwrap();
    assert_eq!(reopened.version(), DatabaseVersion::KDB4(1));
    assert_eq!(reopened.vault().entries, vault.entries);
    assert_eq!(reopened.vault().categories, vault.categories);
}

#[test]
fn malformed_files_and_excessive_kdf_costs_fail_preflight() {
    assert!(import(&[], b"demopass", ImportPolicy::TrustedSource).is_err());
    assert!(
        import(
            &vec![0; 16 * 1024 * 1024 + 1],
            b"demopass",
            ImportPolicy::TrustedSource
        )
        .is_err()
    );
    let mut expensive = DB3.to_vec();
    let mut pos = 12;
    loop {
        let id = expensive[pos];
        let len = u16::from_le_bytes(expensive[pos + 1..pos + 3].try_into().unwrap()) as usize;
        pos += 3;
        if id == 6 {
            expensive[pos..pos + 8].copy_from_slice(&u64::MAX.to_le_bytes());
            break;
        }
        pos += len;
    }
    assert!(matches!(
        import(&expensive, b"demopass", ImportPolicy::TrustedSource),
        Err(Error::ResourceLimit)
    ));
    for len in [7, 11, 20, 80] {
        assert!(import(&DB3[..len], b"demopass", ImportPolicy::TrustedSource).is_err());
    }
}
