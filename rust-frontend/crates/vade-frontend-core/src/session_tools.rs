//! Typed, read/write session-management requests, without a generic RPC or credentials.
use crate::{ClientError, SessionId, valid_identifier};
use std::fmt;

#[cfg(feature = "web")]
pub(crate) const SEARCH_PAGE_SIZE: u32 = 20;

#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub struct SessionGroupId(String);
impl SessionGroupId {
    pub fn new(value: impl Into<String>) -> Result<Self, ClientError> {
        let value = value.into();
        if !valid_identifier(&value) {
            return Err(ClientError::InvalidArgument);
        }
        Ok(Self(value))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionGroup {
    pub id: SessionGroupId,
    pub name: String,
    pub session_count: u32,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionGroupName(String);
impl SessionGroupName {
    pub fn from_text(value: &str) -> Result<Self, ClientError> {
        let value = value.trim();
        if value.is_empty() || value.chars().take(65).count() > 64 || value.chars().any(char::is_control) {
            return Err(ClientError::InvalidArgument);
        }
        Ok(Self(value.to_owned()))
    }
    pub fn as_str(&self) -> &str { &self.0 }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum SessionGroupEdit {
    Create(SessionGroupName),
    Rename { group: SessionGroupId, old_name: String, name: SessionGroupName },
}
impl SessionGroupEdit {
    pub fn rename(row: &SessionGroup, name: SessionGroupName) -> Self {
        Self::Rename { group: row.id.clone(), old_name: row.name.clone(), name }
    }

    /// This is just a visibility witness; the transport must fetch it on the current connection again.
    pub fn can_apply_to(&self, rows: &[SessionGroup]) -> bool {
        match self {
            Self::Create(name) => !rows.iter().any(|row| row.name == name.as_str()),
            Self::Rename { group, old_name, name } => name.as_str() != old_name
                && rows.iter().any(|row| &row.id == group && &row.name == old_name),
        }
    }

    pub(crate) fn name(&self) -> &SessionGroupName {
        match self { Self::Create(name) | Self::Rename { name, .. } => name }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionTitle(String);
impl SessionTitle {
    /// The pinned Core requires a nonblank title after trimming.
    pub fn from_text(value: &str) -> Result<Self, ClientError> {
        let value = value.trim();
        if value.is_empty() || value.chars().take(201).count() > 200 || value.chars().any(char::is_control) {
            return Err(ClientError::InvalidArgument);
        }
        Ok(Self(value.to_owned()))
    }
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum SessionEdit {
    Rename(SessionTitle),
    Pin(bool),
    Archive(bool),
    AssignGroup(Option<SessionGroupId>),
}

#[derive(Clone, PartialEq, Eq)]
pub struct SearchRequest {
    query: String,
    offset: u32,
}
impl SearchRequest {
    pub fn new(value: &str, offset: u32) -> Result<Self, ClientError> {
        let value = value.trim();
        if value.is_empty() || value.chars().take(201).count() > 200
            || value.chars().any(char::is_control) || offset > i32::MAX as u32
        {
            return Err(ClientError::InvalidArgument);
        }
        Ok(Self { query: value.to_owned(), offset })
    }
    pub fn query(&self) -> &str { &self.query }
    pub fn offset(&self) -> u32 { self.offset }
}

#[derive(Clone, PartialEq, Eq)]
pub struct SessionSearchHit {
    pub id: SessionId,
    pub title: Option<String>,
    pub snippet: Option<String>,
    pub archived: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionSearchPage {
    pub hits: Vec<SessionSearchHit>,
    pub total: u32,
    pub next_offset: Option<u32>,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn typed_requests_keep_unicode_and_reject_empty_title_or_search() {
        assert_eq!(SessionTitle::from_text(" 已归档 ").unwrap().as_str(), "已归档");
        assert_eq!(SessionTitle::from_text(" "), Err(ClientError::InvalidArgument));
        assert_eq!(SearchRequest::new(" 查找 ", 20).unwrap().query(), "查找");
        assert_eq!(SearchRequest::new(" ", 0), Err(ClientError::InvalidArgument));
        assert_eq!(SessionTitle::from_text(&"字".repeat(201)), Err(ClientError::InvalidArgument));
    }
}

impl fmt::Debug for SearchRequest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("SearchRequest").field("offset", &self.offset).finish_non_exhaustive()
    }
}
impl fmt::Debug for SessionSearchHit {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("SessionSearchHit").field("archived", &self.archived).finish_non_exhaustive()
    }
}
