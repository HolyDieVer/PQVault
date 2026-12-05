//! KeePass exchange with explicit trust and data-loss gates. No source file writes.

mod preflight;

use keepass::{
    Database, DatabaseKey,
    config::{CompressionConfig, DatabaseConfig, DatabaseVersion, KdfConfig},
    db::{EntryId, EntryRef, GroupId, fields},
};
use pqvault_core::{Category, Entry, Vault};
use std::{
    collections::HashMap,
    panic::{AssertUnwindSafe, catch_unwind},
};
use thiserror::Error;
use uuid::Uuid;
use zeroize::{Zeroize, Zeroizing};

pub const MAX_FILE_BYTES: usize = 16 * 1024 * 1024;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum Error {
    #[error("KDBX input is not from a trusted source; bounded decompression is unavailable")]
    UntrustedSource,
    #[error("KDBX resource limit exceeded")]
    ResourceLimit,
    #[error("Malformed or unsupported KDBX header")]
    InvalidHeader,
    #[error("Unsupported KDBX version or algorithm")]
    Unsupported,
    #[error("Cannot unlock or parse KDBX")]
    Unlock,
    #[error("KDBX model cannot be represented without unsupported values")]
    InvalidModel,
    #[error("Explicit acknowledgement of conversion/writer warnings is required")]
    AcknowledgementRequired,
    #[error("Cannot write KDBX")]
    Save,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImportPolicy {
    /// Refuses parsing: upstream decompression and XML parsing are not bounded.
    Untrusted,
    /// Caller has independently vetted the database's origin and accepts upstream parser limits.
    TrustedSource,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Warning {
    DatabaseMetadata,
    GroupHierarchy,
    GroupMetadata,
    CustomFields,
    Attachments,
    History,
    EntryMetadata,
    RecycleBinAndDeletedObjects,
    MissingOrInvalidTimestamps,
    MissingTitle,
    ExperimentalKdbx41Writer,
}

impl Warning {
    pub fn description(self) -> &'static str {
        match self {
            Self::DatabaseMetadata => {
                "Database metadata, custom icons and plugin configuration are not part of the PQVault projection."
            }
            Self::GroupHierarchy => {
                "Nested groups become flat categories; parent relationships are not retained in the projection."
            }
            Self::GroupMetadata => {
                "Group notes, tags, custom data, icons and group settings are not retained in the projection."
            }
            Self::CustomFields => "Nonstandard entry fields are not retained in the projection.",
            Self::Attachments => {
                "Attachments are retained only in the preserved KeePass model, not the PQVault projection."
            }
            Self::History => {
                "Entry history is retained only in the preserved KeePass model, not the PQVault projection."
            }
            Self::EntryMetadata => {
                "Entry tags, autotype, icons, expiry, custom data and advanced settings are not retained in the projection."
            }
            Self::RecycleBinAndDeletedObjects => {
                "Recycle-bin/deleted-object metadata is not retained; recycled entries are represented as ordinary category entries."
            }
            Self::MissingOrInvalidTimestamps => {
                "Missing, pre-epoch or reversed timestamps are normalized in the projection."
            }
            Self::MissingTitle => {
                "Untitled entries are assigned an explicit synthetic label in the projection."
            }
            Self::ExperimentalKdbx41Writer => {
                "keepass-rs 0.18.5 describes KDBX 4.1 writing as experimental; no complete client compatibility is claimed."
            }
        }
    }
}

/// Preserves the parsed original separately from a lossy PQVault view.
/// Deliberately has no Debug implementation: the upstream Database Debug exposes fields.
pub struct ImportedDatabase {
    original: Database,
    vault: Vault,
    warnings: Vec<Warning>,
}

impl Drop for ImportedDatabase {
    fn drop(&mut self) {
        self.original.foreach_entry_mut(|mut entry| {
            for value in entry.fields.values_mut() {
                if let keepass::db::Value::Unprotected(text) = value {
                    text.zeroize();
                }
            }
        });
        self.original.foreach_attachment_mut(|mut attachment| {
            if let keepass::db::Value::Unprotected(data) = &mut attachment.data {
                data.zeroize();
            }
        });
    }
}

impl ImportedDatabase {
    pub fn version(&self) -> DatabaseVersion {
        self.original.config.version.clone()
    }
    pub fn vault(&self) -> &Vault {
        &self.vault
    }
    pub fn warnings(&self) -> &[Warning] {
        &self.warnings
    }
    pub fn preserved(&self) -> &Database {
        &self.original
    }

    /// Returns a model clone only after conversion losses have been acknowledged.
    pub fn project(&self, acknowledge_loss: bool) -> Result<Vault, Error> {
        if !self.warnings.is_empty() && !acknowledge_loss {
            return Err(Error::AcknowledgementRequired);
        }
        Ok(self.vault.clone())
    }

    /// Saves the retained model without applying PQVault edits. Only 4.1 is supported.
    /// Older sources are not upgraded silently, and original bytes are never modified.
    pub fn export_preserved(
        &self,
        password: &[u8],
        acknowledge_writer: bool,
    ) -> Result<Vec<u8>, Error> {
        if !acknowledge_writer {
            return Err(Error::AcknowledgementRequired);
        }
        if self.original.config.version != DatabaseVersion::KDB4(1) {
            return Err(Error::Unsupported);
        }
        save_database(&self.original, password)
    }
}

pub fn import(
    bytes: &[u8],
    password: &[u8],
    policy: ImportPolicy,
) -> Result<ImportedDatabase, Error> {
    if policy != ImportPolicy::TrustedSource {
        return Err(Error::UntrustedSource);
    }
    preflight::validate(bytes)?;
    let password = password_string(password)?;
    let original = catch_unwind(AssertUnwindSafe(|| {
        Database::open(
            &mut std::io::Cursor::new(bytes),
            DatabaseKey::new().with_password(&password),
        )
    }))
    .map_err(|_| Error::Unlock)?
    .map_err(|_| Error::Unlock)?;
    let (vault, warnings) = project_database(&original)?;
    Ok(ImportedDatabase {
        original,
        vault,
        warnings,
    })
}

fn warn(warnings: &mut Vec<Warning>, warning: Warning) {
    if !warnings.contains(&warning) {
        warnings.push(warning);
    }
}

fn project_database(db: &Database) -> Result<(Vault, Vec<Warning>), Error> {
    if db.num_entries() > pqvault_core::MAX_ENTRIES
        || db.num_groups() > pqvault_core::MAX_CATEGORIES + 1
    {
        return Err(Error::ResourceLimit);
    }
    let mut vault = Vault::default();
    let mut warnings = vec![Warning::DatabaseMetadata, Warning::GroupMetadata];
    let root_id = db.root().id();
    project_categories(db, &mut vault, &mut warnings)?;
    if db.num_attachments() > 0 {
        warn(&mut warnings, Warning::Attachments);
    }
    if db.meta.recyclebin_enabled == Some(true) || !db.deleted_objects.is_empty() {
        warn(&mut warnings, Warning::RecycleBinAndDeletedObjects);
    }
    for source in db.iter_all_entries() {
        vault
            .insert(project_entry(source, root_id, &mut warnings))
            .map_err(|_| Error::InvalidModel)?;
    }
    vault.entries.sort_by(|a, b| a.id.cmp(&b.id));
    vault.categories.sort_by(|a, b| a.id.cmp(&b.id));
    vault.validate().map_err(|_| Error::InvalidModel)?;
    Ok((vault, warnings))
}

fn project_categories(
    db: &Database,
    vault: &mut Vault,
    warnings: &mut Vec<Warning>,
) -> Result<(), Error> {
    let root_id = db.root().id();
    for group in db.iter_all_groups() {
        if group.id() == root_id {
            continue;
        }
        if group.parent().is_some_and(|p| p.id() != root_id) {
            warn(warnings, Warning::GroupHierarchy);
        }
        if group.notes.as_ref().is_some_and(|n| !n.is_empty())
            || !group.tags.is_empty()
            || !group.custom_data.is_empty()
        {
            warn(warnings, Warning::GroupMetadata);
        }
        let name = if group.name.trim().is_empty() {
            "Untitled group".to_owned()
        } else {
            group.name.clone()
        };
        vault
            .add_category(Category {
                id: group.id().uuid().to_string(),
                name,
                icon_id: "folder".into(),
            })
            .map_err(|_| Error::InvalidModel)?;
    }
    Ok(())
}

fn project_entry(source: EntryRef<'_>, root_id: GroupId, warnings: &mut Vec<Warning>) -> Entry {
    if source
        .history
        .as_ref()
        .is_some_and(|h| !h.get_entries().is_empty())
    {
        warn(warnings, Warning::History);
    }
    if source.fields.keys().any(|key| {
        ![
            fields::TITLE,
            fields::USERNAME,
            fields::PASSWORD,
            fields::URL,
            fields::NOTES,
        ]
        .contains(&key.as_str())
    }) {
        warn(warnings, Warning::CustomFields);
    }
    // KeePass carries settings beyond the primary model even if defaults are used.
    warn(warnings, Warning::EntryMetadata);
    let mut title = source.get_title().unwrap_or("").to_owned();
    if title.trim().is_empty() {
        title = "Untitled imported entry".to_owned();
        warn(warnings, Warning::MissingTitle);
    }
    let created = source
        .times
        .creation
        .and_then(|t| u64::try_from(t.and_utc().timestamp()).ok());
    let modified = source
        .times
        .last_modification
        .and_then(|t| u64::try_from(t.and_utc().timestamp()).ok());
    let created_at = created.unwrap_or(0);
    let modified_at = modified.unwrap_or(created_at).max(created_at);
    if created.is_none() || modified.is_none() || modified.is_some_and(|m| m < created_at) {
        warn(warnings, Warning::MissingOrInvalidTimestamps);
    }
    let parent = source.parent().id();
    Entry {
        id: source.id().uuid().to_string(),
        title,
        username: source.get_username().unwrap_or("").to_owned(),
        password: source.get_password().unwrap_or("").to_owned(),
        url: source.get_url().unwrap_or("").to_owned(),
        notes: source.get(fields::NOTES).unwrap_or("").to_owned(),
        category: if parent == root_id {
            None
        } else {
            Some(parent.uuid().to_string())
        },
        created_at,
        modified_at,
        icon_id: "key".into(),
    }
}

/// Export uses established KeePass ciphers but requires acknowledgement of the upstream writer status.
pub fn export(vault: &Vault, password: &[u8], acknowledge_writer: bool) -> Result<Vec<u8>, Error> {
    if !acknowledge_writer {
        return Err(Error::AcknowledgementRequired);
    }
    vault.validate().map_err(|_| Error::InvalidModel)?;
    // Bound inputs before the dependency builds its complete XML/plaintext buffers.
    if vault.entries.len() > 1000 || vault.categories.len() > 100 {
        return Err(Error::ResourceLimit);
    }
    let mut text_bytes = 0usize;
    for category in &vault.categories {
        text_bytes = text_bytes
            .checked_add(category.name.len())
            .ok_or(Error::ResourceLimit)?;
    }
    for entry in &vault.entries {
        for field in [
            &entry.title,
            &entry.username,
            &entry.password,
            &entry.url,
            &entry.notes,
        ] {
            text_bytes = text_bytes
                .checked_add(field.len())
                .ok_or(Error::ResourceLimit)?;
        }
    }
    if text_bytes > 1024 * 1024 {
        return Err(Error::ResourceLimit);
    }
    let mut config = DatabaseConfig::default();
    let version = match config.kdf_config {
        KdfConfig::Argon2 { version, .. } => version,
        _ => return Err(Error::Unsupported),
    };
    config.version = DatabaseVersion::KDB4(1);
    config.compression_config = CompressionConfig::None;
    config.kdf_config = KdfConfig::Argon2id {
        iterations: 3,
        memory: 64 * 1024 * 1024,
        parallelism: 1,
        version,
    };
    let mut db = Database::with_config(config);
    db.root_mut().name = "PQVault".into();
    let mut groups = HashMap::new();
    for category in &vault.categories {
        let id =
            GroupId::from_uuid(Uuid::parse_str(&category.id).map_err(|_| Error::InvalidModel)?);
        let mut root = db.root_mut();
        let mut group = root
            .add_group_with_id(id)
            .map_err(|_| Error::InvalidModel)?;
        group.name = category.name.clone();
        groups.insert(category.id.as_str(), id);
    }
    for entry in &vault.entries {
        let id = EntryId::from_uuid(Uuid::parse_str(&entry.id).map_err(|_| Error::InvalidModel)?);
        let parent_id = entry
            .category
            .as_ref()
            .map_or(db.root().id(), |c| groups[c.as_str()]);
        let mut parent = db.group_mut(parent_id).ok_or(Error::InvalidModel)?;
        let mut output = parent
            .add_entry_with_id(id)
            .map_err(|_| Error::InvalidModel)?;
        output.set_unprotected(fields::TITLE, &entry.title);
        output.set_unprotected(fields::USERNAME, &entry.username);
        output.set_protected(fields::PASSWORD, &entry.password);
        output.set_unprotected(fields::URL, &entry.url);
        output.set_protected(fields::NOTES, &entry.notes);
        output.times.creation = Some(
            chrono::DateTime::from_timestamp(
                i64::try_from(entry.created_at).map_err(|_| Error::InvalidModel)?,
                0,
            )
            .ok_or(Error::InvalidModel)?
            .naive_utc(),
        );
        output.times.last_modification = Some(
            chrono::DateTime::from_timestamp(
                i64::try_from(entry.modified_at).map_err(|_| Error::InvalidModel)?,
                0,
            )
            .ok_or(Error::InvalidModel)?
            .naive_utc(),
        );
    }
    save_database(&db, password)
}

fn password_string(password: &[u8]) -> Result<Zeroizing<String>, Error> {
    if password.is_empty() || password.len() > 65_536 {
        return Err(Error::InvalidModel);
    }
    Ok(Zeroizing::new(
        std::str::from_utf8(password)
            .map_err(|_| Error::InvalidModel)?
            .to_owned(),
    ))
}

fn save_database(db: &Database, password: &[u8]) -> Result<Vec<u8>, Error> {
    let password = password_string(password)?;
    let mut bytes = Vec::new();
    catch_unwind(AssertUnwindSafe(|| {
        db.save(&mut bytes, DatabaseKey::new().with_password(&password))
    }))
    .map_err(|_| Error::Save)?
    .map_err(|_| Error::Save)?;
    if bytes.len() > MAX_FILE_BYTES {
        return Err(Error::ResourceLimit);
    }
    Ok(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn projection_keeps_nested_categories_and_warns_on_normalized_entries() {
        let mut db = Database::new();
        let nested_id = {
            let mut root = db.root_mut();
            let mut parent = root.add_group();
            parent.name = "Synthetic parent".into();
            let mut nested = parent.add_group();
            nested.name = " ".into();
            let mut entry = nested.add_entry();
            entry.set_unprotected(fields::TITLE, " ");
            entry.set_unprotected("Synthetic custom field", "synthetic");
            entry.times.creation = chrono::DateTime::from_timestamp(100, 0).map(|t| t.naive_utc());
            entry.times.last_modification =
                chrono::DateTime::from_timestamp(99, 0).map(|t| t.naive_utc());
            nested.id()
        };
        {
            let mut root = db.root_mut();
            let mut entry = root.add_entry();
            entry.times.creation = chrono::DateTime::from_timestamp(-1, 0).map(|t| t.naive_utc());
            entry.times.last_modification = None;
        }
        let (vault, warnings) = project_database(&db).unwrap();
        assert_eq!(vault.categories.len(), 2);
        let category = vault
            .categories
            .iter()
            .find(|c| c.id == nested_id.uuid().to_string())
            .unwrap();
        assert_eq!(category.name, "Untitled group");
        let nested = vault.entries.iter().find(|e| e.category.is_some()).unwrap();
        assert_eq!(nested.category.as_deref(), Some(category.id.as_str()));
        assert_eq!((nested.created_at, nested.modified_at), (100, 100));
        let root = vault.entries.iter().find(|e| e.category.is_none()).unwrap();
        assert_eq!((root.created_at, root.modified_at), (0, 0));
        assert_eq!(root.title, "Untitled imported entry");
        for warning in [
            Warning::GroupHierarchy,
            Warning::GroupMetadata,
            Warning::CustomFields,
            Warning::EntryMetadata,
            Warning::MissingTitle,
            Warning::MissingOrInvalidTimestamps,
        ] {
            assert_eq!(warnings.iter().filter(|&&w| w == warning).count(), 1);
        }
        vault.validate().unwrap();
    }
}
