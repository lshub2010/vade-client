//! Locator is private and bound by pointer identity to the exact validated snapshot.
use std::{fmt, rc::Rc};

#[cfg(feature = "web")]
use serde_json::Value;

#[cfg(feature = "web")]
use crate::{AttachmentMetadata, AttachmentKind};

#[cfg(feature = "web")]
pub(crate) const MAX_STORED_IMAGE: u64 = 5 * 1024 * 1024;

struct StoredImage {
    id: String,
    mime: &'static str,
    size: usize,
    digest: String,
}

/// Read-only exact-snapshot reference; no printable/persistable locator, path, or URL.
#[derive(Clone)]
pub struct StoredImageTarget(Rc<StoredImage>);

impl PartialEq for StoredImageTarget {
    fn eq(&self, other: &Self) -> bool { Rc::ptr_eq(&self.0, &other.0) }
}
impl Eq for StoredImageTarget {}
impl fmt::Debug for StoredImageTarget {
    fn fmt(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result { out.write_str("StoredImageTarget(<redacted>)") }
}

impl StoredImageTarget {
    pub(crate) fn id(&self) -> &str { &self.0.id }
    pub(crate) fn mime(&self) -> &'static str { self.0.mime }
    pub(crate) fn size(&self) -> usize { self.0.size }
    pub(crate) fn digest(&self) -> &str { &self.0.digest }
    pub(crate) fn safe_filename(&self) -> &'static str {
        match self.mime() {
            "image/jpeg" => "vade-image.jpg",
            "image/png" => "vade-image.png",
            "image/webp" => "vade-image.webp",
            _ => unreachable!("all target types are constructed locally"),
        }
    }
}

#[cfg(feature = "web")]
pub(crate) fn target(part: &Value, metadata: &AttachmentMetadata) -> Option<StoredImageTarget> {
    if part["type"].as_str()? != "image" || metadata.kind != AttachmentKind::Image
        || !(1..=MAX_STORED_IMAGE).contains(&metadata.size)
        || !(1..=2048).contains(&part["width"].as_u64()?) || !(1..=2048).contains(&part["height"].as_u64()?)
    { return None; }
    let mime = match part["mime"].as_str()? {
        "image/png" => "image/png",
        "image/jpeg" => "image/jpeg",
        "image/webp" => "image/webp",
        _ => return None,
    };
    let digest = part["sha256"].as_str()?;
    if digest.len() != 64 || !digest.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c)) {
        return None;
    }
    // display_attachment already validated ID shape, metadata size and name. Keep the
    // repeated locator check here too: this constructor can never accept a URL.
    let id = part["file_id"].as_str()?;
    if !id.strip_prefix("blb_").is_some_and(|s| s.len() == 26 &&
        s.bytes().all(|c| c.is_ascii_digit() || c.is_ascii_lowercase())) { return None; }
    Some(StoredImageTarget(Rc::new(StoredImage { id: id.into(), mime, size: metadata.size as usize, digest: digest.into() })))
}

#[cfg(all(test, feature = "web"))]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn a_duplicate_snapshot_never_reuses_an_old_read_target_and_no_id_is_printed() {
        let row = json!({"type":"image","file_id":"blb_0123456789abcdefghijklmnop","mime":"image/png","width":1,"height":1,"sha256":"ab".repeat(32)});
        let display = AttachmentMetadata { kind: AttachmentKind::Image, size: 70, name: "<plain>.png".into() };
        let first = target(&row, &display).unwrap();
        assert_eq!(first, first.clone());
        assert_ne!(first, target(&row, &display).unwrap());
        assert!(!format!("{first:?}").contains("blb_"));
        assert_eq!(first.id(), "blb_0123456789abcdefghijklmnop");
        assert_eq!(first.digest(), "ab".repeat(32));
        assert_eq!(first.size(), 70);
        assert_eq!(first.safe_filename(), "vade-image.png");
        assert!(target(&json!({"type":"file","mime":"image/png"}), &display).is_none());
        assert!(target(&row, &AttachmentMetadata { size: MAX_STORED_IMAGE + 1, ..display }).is_none());
    }
}
