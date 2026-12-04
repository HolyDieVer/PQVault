//! Validated, serializable vault models. Debug output intentionally excludes fields.

use rand::{RngCore, rngs::OsRng};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashSet,
    fmt,
    time::{SystemTime, UNIX_EPOCH},
};
use thiserror::Error;
use uuid::Uuid;
use zeroize::{Zeroize, ZeroizeOnDrop};

pub mod password;

pub const MAX_ENTRIES: usize = 10_000;
pub const MAX_CATEGORIES: usize = 1_000;
pub const MAX_PASSWORD_BYTES: usize = 65_536;
pub const MAX_NOTES_BYTES: usize = 1_048_576;
pub const MAX_ICON_ID_BYTES: usize = 64;

fn default_entry_icon() -> String {
    "key".into()
}

fn default_category_icon() -> String {
    "folder".into()
}

#[derive(Debug, Error, PartialEq, Eq)]
pub enum CoreError {
    #[error("invalid entry or category")]
    InvalidModel,
    #[error("vault contains duplicate identifiers")]
    DuplicateId,
    #[error("entry category does not exist")]
    MissingCategory,
    #[error("entry does not exist")]
    NotFound,
    #[error("vault exceeds supported size")]
    LimitExceeded,
    #[error("system clock is unavailable")]
    Clock,
    #[error("operating system randomness is unavailable")]
    Randomness,
}

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize, Zeroize, ZeroizeOnDrop)]
#[serde(deny_unknown_fields)]
pub struct Entry {
    pub id: String,
    pub title: String,
    pub username: String,
    pub password: String,
    pub url: String,
    pub notes: String,
    pub category: Option<String>,
    #[serde(default = "default_entry_icon")]
    pub icon_id: String,
    pub created_at: u64,
    pub modified_at: u64,
}

impl fmt::Debug for Entry {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Entry")
            .field("fields", &"[REDACTED]")
            .finish()
    }
}

impl Entry {
    pub fn new(
        title: impl Into<String>,
        username: impl Into<String>,
        password: impl Into<String>,
    ) -> Result<Self, CoreError> {
        let now = now()?;
        let mut id_bytes = [0; 16];
        OsRng
            .try_fill_bytes(&mut id_bytes)
            .map_err(|_| CoreError::Randomness)?;
        let entry = Self {
            id: uuid::Builder::from_random_bytes(id_bytes)
                .into_uuid()
                .to_string(),
            title: title.into(),
            username: username.into(),
            password: password.into(),
            url: String::new(),
            notes: String::new(),
            category: None,
            icon_id: default_entry_icon(),
            created_at: now,
            modified_at: now,
        };
        entry.validate()?;
        Ok(entry)
    }

    pub fn validate(&self) -> Result<(), CoreError> {
        if !valid_id(&self.id)
            || self.title.trim().is_empty()
            || self.title.len() > 512
            || self.username.len() > 8192
            || self.password.len() > MAX_PASSWORD_BYTES
            || self.url.len() > 8192
            || self.notes.len() > MAX_NOTES_BYTES
            || self.created_at > self.modified_at
            || self.category.as_ref().is_some_and(|id| !valid_id(id))
            || !valid_icon_id(&self.icon_id)
        {
            return Err(CoreError::InvalidModel);
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Zeroize, ZeroizeOnDrop)]
#[serde(deny_unknown_fields)]
pub struct Category {
    pub id: String,
    pub name: String,
    #[serde(default = "default_category_icon")]
    pub icon_id: String,
}

impl Category {
    pub fn validate(&self) -> Result<(), CoreError> {
        if !valid_id(&self.id)
            || self.name.trim().is_empty()
            || self.name.len() > 512
            || !valid_icon_id(&self.icon_id)
        {
            return Err(CoreError::InvalidModel);
        }
        Ok(())
    }
}

#[derive(Clone, Default, PartialEq, Eq, Serialize, Deserialize, Zeroize, ZeroizeOnDrop)]
#[serde(deny_unknown_fields)]
pub struct Vault {
    pub entries: Vec<Entry>,
    pub categories: Vec<Category>,
}

impl fmt::Debug for Vault {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Vault")
            .field("entry_count", &self.entries.len())
            .field("category_count", &self.categories.len())
            .finish()
    }
}

impl Vault {
    pub fn validate(&self) -> Result<(), CoreError> {
        if self.entries.len() > MAX_ENTRIES || self.categories.len() > MAX_CATEGORIES {
            return Err(CoreError::LimitExceeded);
        }
        let mut categories = HashSet::with_capacity(self.categories.len());
        for category in &self.categories {
            category.validate()?;
            if !categories.insert(category.id.as_str()) {
                return Err(CoreError::DuplicateId);
            }
        }
        let mut entries = HashSet::with_capacity(self.entries.len());
        for entry in &self.entries {
            entry.validate()?;
            if !entries.insert(entry.id.as_str()) {
                return Err(CoreError::DuplicateId);
            }
            if entry
                .category
                .as_ref()
                .is_some_and(|id| !categories.contains(id.as_str()))
            {
                return Err(CoreError::MissingCategory);
            }
        }
        Ok(())
    }

    fn validate_entry(&self, entry: &Entry) -> Result<(), CoreError> {
        entry.validate()?;
        if entry
            .category
            .as_ref()
            .is_some_and(|id| !self.categories.iter().any(|c| c.id == *id))
        {
            return Err(CoreError::MissingCategory);
        }
        Ok(())
    }

    pub fn entry(&self, id: &str) -> Option<&Entry> {
        self.entries.iter().find(|entry| entry.id == id)
    }

    pub fn insert(&mut self, entry: Entry) -> Result<(), CoreError> {
        self.validate_entry(&entry)?;
        if self.entry(&entry.id).is_some() {
            return Err(CoreError::DuplicateId);
        }
        if self.entries.len() >= MAX_ENTRIES {
            return Err(CoreError::LimitExceeded);
        }
        self.entries.push(entry);
        Ok(())
    }

    pub fn upsert(&mut self, mut entry: Entry) -> Result<(), CoreError> {
        if let Some(index) = self
            .entries
            .iter()
            .position(|existing| existing.id == entry.id)
        {
            entry.created_at = self.entries[index].created_at;
            entry.modified_at = now()?.max(entry.created_at);
            self.validate_entry(&entry)?;
            self.entries[index] = entry;
            Ok(())
        } else {
            self.insert(entry)
        }
    }

    pub fn remove(&mut self, id: &str) -> Result<Entry, CoreError> {
        let index = self
            .entries
            .iter()
            .position(|entry| entry.id == id)
            .ok_or(CoreError::NotFound)?;
        Ok(self.entries.remove(index))
    }

    pub fn add_category(&mut self, category: Category) -> Result<(), CoreError> {
        category.validate()?;
        if self.categories.iter().any(|c| c.id == category.id) {
            return Err(CoreError::DuplicateId);
        }
        if self.categories.len() >= MAX_CATEGORIES {
            return Err(CoreError::LimitExceeded);
        }
        self.categories.push(category);
        Ok(())
    }

    /// Updates a flat group's presentation without changing its ID or entries.
    pub fn upsert_category(&mut self, category: Category) -> Result<(), CoreError> {
        category.validate()?;
        if let Some(existing) = self.categories.iter_mut().find(|c| c.id == category.id) {
            *existing = category;
            Ok(())
        } else {
            self.add_category(category)
        }
    }
}

fn valid_icon_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= MAX_ICON_ID_BYTES
        && id
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'-'))
}

fn valid_id(id: &str) -> bool {
    id.len() == 36
        && Uuid::parse_str(id).is_ok_and(|parsed| !parsed.is_nil() && parsed.to_string() == id)
}

fn now() -> Result<u64, CoreError> {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_secs())
        .map_err(|_| CoreError::Clock)
}
