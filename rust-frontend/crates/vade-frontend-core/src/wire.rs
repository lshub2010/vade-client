//! Private projection of the pinned Core's typed data-plane frames.
#![cfg_attr(not(any(target_arch = "wasm32", test)), allow(dead_code))]

use crate::*;
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};

const BAD: ClientError = ClientError::ProtocolMismatch;
const PAGE_CAP: usize = 50;

#[derive(Clone, Copy)]
pub(crate) enum Method {
    SessionList,
    SessionGroups,
    SessionGroupCreate,
    SessionGroupUpdate,
    SessionSearch,
    SessionRename,
    SessionPin,
    SessionArchive,
    SessionClose,
    SessionAssign,
    TaskList,
    ModuleList,
    ModuleSchema,
    ModuleState,
    ModelList,
    SessionModelGet,
    SessionModelSet,
    SessionUsageGet,
    Attach,
    Interrupt,
    QueueCancel,
    Submit,
}
impl Method {
    pub(crate) const fn wire(self) -> &'static str {
        match self {
            Self::SessionList => "session/list",
            Self::SessionGroups => "session/group.list",
            Self::SessionGroupCreate => "session/group.create",
            Self::SessionGroupUpdate => "session/group.update",
            Self::SessionSearch => "session/search",
            Self::SessionRename => "session/rename",
            Self::SessionPin => "session/pin",
            Self::SessionArchive => "session/archive",
            Self::SessionClose => "session/close",
            Self::SessionAssign => "session/group.assign",
            Self::TaskList => "task/list",
            Self::ModuleList => "ui/modules",
            Self::ModuleSchema => "ui/page.get",
            Self::ModuleState => "ui/state.get",
            Self::ModelList => "model/list",
            Self::SessionModelGet => "session/model.get",
            Self::SessionModelSet => "session/model.set",
            Self::SessionUsageGet => "session/usage.get",
            Self::Attach => "ui/attach",
            Self::Interrupt => "ui/interrupt",
            Self::QueueCancel => "ui/queue.cancel",
            Self::Submit => "ui/submit",
        }
    }
}

pub(crate) fn page_request(query: SessionQuery, limit: u32) -> Result<Value, ClientError> {
    let mut fields = serde_json::Map::from_iter([("limit".into(), json!(limit))]);
    if let Some(cursor) = query.cursor {
        if cursor > i32::MAX as u32 {
            return Err(ClientError::InvalidArgument);
        }
        fields.insert("cursor".into(), json!(cursor));
    }
    if let Some(archived) = query.archived {
        fields.insert("archived".into(), json!(archived));
    }
    Ok(Value::Object(fields))
}

pub(crate) fn attach_request(id: Option<&SessionId>) -> Value {
    match id {
        Some(id) => json!({"session_id": id.as_str(), "text_outbox_v1": true}),
        None => json!({"session_id": null}),
    }
}

pub(crate) fn submit_request(input: &Submission, proof: &str) -> Value {
    json!({"session_id": input.session_id().as_str(), "client_msg_id": input.client_message_id(),
        "content": [{"type":"text","text":input.text()}], "text_outbox_v1": true, "csrf": proof})
}

pub(crate) fn page(value: &Value) -> Result<SessionPage, ClientError> {
    let raw = value["sessions"].as_array().ok_or(BAD)?;
    if raw.len() > PAGE_CAP {
        return Err(BAD);
    }
    let next_cursor = opt_uint(&value["next_cursor"])?;
    let sessions = raw
        .iter()
        .map(|row| {
            Ok(SessionSummary {
                id: session(&row["session_id"])?,
                title: nullable_string(&row["title"])?,
                updated_at_ms: row["updated_at"].as_u64().ok_or(BAD)?,
                archived: opt_number(&row["archived_at"])?.is_some(),
                pinned: opt_number(&row["pinned_at"])?.is_some(),
                unread: unsigned(&row["unread"])?,
                closed: closed(&row["state"])?,
                group_id: group_id(&row["group_id"])?,
            })
        })
        .collect::<Result<Vec<_>, _>>()?;
    Ok(SessionPage {
        sessions,
        next_cursor,
    })
}

fn group_id(value: &Value) -> Result<Option<SessionGroupId>, ClientError> {
    nullable_string(value)?.map(|raw| SessionGroupId::new(raw).map_err(|_| BAD)).transpose()
}

pub(crate) fn session_groups(value: &Value) -> Result<Vec<SessionGroup>, ClientError> {
    let rows = value["groups"].as_array().ok_or(BAD)?;
    if rows.len() > 2000 { return Err(BAD); }
    let mut seen = HashSet::new();
    rows.iter().map(|row| {
        let id = group_id(&row["group_id"])?.ok_or(BAD)?;
        if !seen.insert(id.clone()) { return Err(BAD); }
        let name = row["name"].as_str().filter(|name| !name.trim().is_empty() && name.len() <= 400).ok_or(BAD)?;
        Ok(SessionGroup { id, name: name.to_owned(), session_count: unsigned(&row["session_count"])? })
    }).collect()
}

pub(crate) fn group_edit(edit: &SessionGroupEdit, proof: &str) -> (Method, Value) {
    match edit {
        SessionGroupEdit::Create(name) =>
            (Method::SessionGroupCreate, json!({"name": name.as_str(), "csrf": proof})),
        SessionGroupEdit::Rename { group, name, .. } =>
            (Method::SessionGroupUpdate, json!({"group_id": group.as_str(), "name": name.as_str(), "csrf": proof})),
    }
}

pub(crate) fn group_edit_ack(value: &Value, edit: &SessionGroupEdit, before: &[SessionGroup]) -> Result<SessionGroupId, ClientError> {
    let row = &value["group"];
    let id = group_id(&row["group_id"])?.ok_or(BAD)?;
    if row["name"].as_str() != Some(edit.name().as_str())
        || row["sort_order"].as_u64().is_none() || row["created_at"].as_u64().is_none() {
        return Err(BAD);
    }
    match edit {
        SessionGroupEdit::Create(_) if id.as_str().len() == 32
            && id.as_str().bytes().all(|c| c.is_ascii_digit() || matches!(c, b'a'..=b'f'))
            && !before.iter().any(|row| row.id == id) => Ok(id),
        SessionGroupEdit::Rename { group, .. } if &id == group => Ok(id),
        _ => Err(BAD),
    }
}

pub(crate) fn search_request(request: &SearchRequest) -> Value {
    json!({"query":request.query(),"offset":request.offset(),"limit":crate::session_tools::SEARCH_PAGE_SIZE})
}

pub(crate) fn search_results(value: &Value, offset: u32) -> Result<SessionSearchPage, ClientError> {
    let raw = value["results"].as_array().ok_or(BAD)?;
    if raw.len() > crate::session_tools::SEARCH_PAGE_SIZE as usize { return Err(BAD); }
    let total = unsigned(&value["total"])?;
    let mut seen = HashSet::new();
    let hits: Vec<_> = raw.iter().map(|row| {
        let id = session(&row["session_id"])?;
        if !seen.insert(id.clone()) || !matches!(row["matched_in"].as_str(), Some("title" | "body")) {
            return Err(BAD);
        }
        let snippet = nullable_string(&row["snippet"])?;
        if snippet.as_ref().is_some_and(|v| v.chars().take(121).count() > 120) { return Err(BAD); }
        Ok(SessionSearchHit {
            id,
            title: nullable_string(&row["title"])?,
            snippet,
            archived: row["archived"].as_bool().ok_or(BAD)?,
        })
    }).collect::<Result<Vec<_>, ClientError>>()?;
    let next_offset = offset.checked_add(hits.len() as u32)
        .filter(|n| !hits.is_empty() && *n < total && *n <= i32::MAX as u32);
    Ok(SessionSearchPage { hits, total, next_offset })
}

pub(crate) fn session_edit(id: &SessionId, edit: &SessionEdit, proof: &str) -> (Method, Value) {
    let mut body = json!({"session_id": id.as_str(), "csrf": proof});
    let method = match edit {
        SessionEdit::Rename(title) => { body["title"] = json!(title.as_str()); Method::SessionRename }
        SessionEdit::Pin(pinned) => { body["pinned"] = json!(pinned); Method::SessionPin }
        SessionEdit::Archive(archived) => { body["archived"] = json!(archived); Method::SessionArchive }
        SessionEdit::AssignGroup(id) => {
            body["group_id"] = json!(id.as_ref().map(SessionGroupId::as_str));
            Method::SessionAssign
        }
    };
    (method, body)
}

pub(crate) fn session_edit_ack(value: &Value, id: &SessionId, edit: &SessionEdit) -> Result<(), ClientError> {
    if value["ok"].as_bool() != Some(true) { return Err(BAD); }
    let exact = match edit {
        SessionEdit::Rename(title) => value.get("session").is_some_and(|row|
            row["session_id"].as_str() == Some(id.as_str()) && row["title"].as_str() == Some(title.as_str())),
        SessionEdit::Pin(pinned) => value.get("pinned_at")
            .is_some_and(|v| if *pinned { v.as_u64().is_some() } else { v.is_null() }),
        SessionEdit::Archive(archived) => value.get("archived_at")
            .is_some_and(|v| if *archived { v.as_u64().is_some() } else { v.is_null() }),
        SessionEdit::AssignGroup(id) => value.get("group_id")
            .is_some_and(|v| id.as_ref().map_or_else(|| v.is_null(), |id| v.as_str() == Some(id.as_str()))),
    };
    if exact { Ok(()) } else { Err(BAD) }
}

pub(crate) fn receipt(value: &Value) -> Result<SendReceipt, ClientError> {
    Ok(SendReceipt {
        turn_id: identifier(&value["turn_id"])?,
        queue_position: unsigned(&value["queue_pos"])?,
    })
}

pub(crate) fn auth_error(value: &Value) -> ClientError {
    if value.as_i64() == Some(-32601) { return ClientError::Unsupported; }
    match value.as_str() {
        Some("CODE_INVALID" | "CODE_USED" | "AUTH_FAILED") => ClientError::PairingRejected,
        Some("CODE_EXPIRED") => ClientError::PairingExpired,
        Some("ORIGIN_MISMATCH") => ClientError::SameOriginRequired,
        Some("PERMISSION_DENIED" | "APPROVER_INVALID") => ClientError::PermissionDenied,
        Some("READ_ONLY_SESSION" | "SESSION_CLOSED") => ClientError::ReadOnlySession,
        Some("NOT_FOUND") => ClientError::NotFound,
        Some("BUSY") => ClientError::Busy,
        Some("QUEUE_FULL") => ClientError::QueueFull,
        Some("UNSUPPORTED") => ClientError::Unsupported,
        Some("INVALID_ARGUMENT") => ClientError::InvalidArgument,
        Some("TIMEOUT") => ClientError::Timeout,
        _ => ClientError::CoreUnavailable,
    }
}

pub(crate) struct Notice {
    pub(crate) turn_id: String,
    pub(crate) expires: u64,
}

pub(crate) struct Attached {
    pub(crate) transcript: Transcript,
    pub(crate) notices: HashMap<String, Notice>,
}

fn display_attachment(part: &Value) -> Option<AttachmentMetadata> {
    let id = part["file_id"].as_str()?.strip_prefix("blb_")?;
    // Check the Core part shape but never retain the locator for rendering.
    if id.len() != 26 || !id.bytes().all(|c| c.is_ascii_digit() || c.is_ascii_lowercase()) {
        return None;
    }
    let mime = part["mime"].as_str()?;
    let (family, subtype) = mime.split_once('/')?;
    if mime.len() > 255 || [family, subtype].into_iter().any(|component| {
        component.is_empty() || !component.bytes().all(|c| c.is_ascii_alphanumeric() || matches!(c, b'.' | b'+' | b'_' | b'-'))
    }) { return None; }
    let kind = match (part["type"].as_str()?, mime) {
        ("image" | "file", "image/jpeg" | "image/png" | "image/webp") => AttachmentKind::Image,
        ("file", "application/pdf" | "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            | "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            | "application/vnd.openxmlformats-officedocument.presentationml.presentation") => AttachmentKind::Document,
        ("file", "application/zip" | "application/x-zip-compressed") => AttachmentKind::Archive,
        ("file", _) if family == "text" => AttachmentKind::Text,
        ("file", _) => AttachmentKind::File,
        _ => return None,
    };
    let name = part["name"].as_str()?;
    if name.len() > 1020 || name.trim().is_empty() || name.chars().take(256).count() > 255
        || name.chars().any(|c| c.is_control() || matches!(c, '/' | '\\' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'))
    {
        return None;
    }
    let size = part["size"].as_u64().filter(|size| *size > 0)?;
    Some(AttachmentMetadata { kind, name: name.into(), size })
}

fn display_content(row: &Value) -> (String, Vec<TranscriptPart>) {
    let Some(parts) = row["parts"].as_array() else {
        // Legacy snapshots and C-05 text de-duplication both project text here.
        return (row["content"].as_str().unwrap_or_default().into(), Vec::new());
    };
    let display_parts: Vec<_> = parts.iter().take(20).filter_map(|part| match part["type"].as_str()? {
        "text" => part["text"].as_str().filter(|s| !s.is_empty()).map(|text| TranscriptPart::Text(text.into())),
        "image" | "file" => display_attachment(part).map(|metadata| {
            if let Some(target) = crate::stored_image::target(part, &metadata) {
                TranscriptPart::StoredImage(metadata, target)
            } else {
                TranscriptPart::Attachment(metadata)
            }
        }),
        _ => None,
    }).collect();
    let text = display_parts.iter().filter_map(|part| match part {
        TranscriptPart::Text(text) => Some(text.as_str()),
        _ => None,
    }).collect::<Vec<_>>().join("\n");
    if display_parts.iter().any(|part| matches!(part, TranscriptPart::Attachment(_) | TranscriptPart::StoredImage(..))) {
        (text, display_parts)
    } else if !text.is_empty() {
        (text, Vec::new())
    } else if parts.iter().any(|part| matches!(part["type"].as_str(), Some("image" | "file"))) {
        // Do not recreate a file card from a text projection when its metadata is malformed.
        (String::new(), Vec::new())
    } else {
        (row["content"].as_str().unwrap_or_default().into(), Vec::new())
    }
}

pub(crate) fn attachment(
    answer: &Value,
    wanted: Option<&SessionId>,
    now_ms: u64,
) -> Result<Attached, ClientError> {
    let id = session(&answer["session_id"])?;
    if wanted.is_some_and(|expected| &id != expected) {
        return Err(BAD);
    }
    let snapshot = answer["snapshot"].as_object().ok_or(BAD)?;
    let owner = snapshot.get("session").ok_or(BAD)?;
    if owner["id"].as_str() != Some(id.as_str()) {
        return Err(BAD);
    }
    let cursor = snapshot
        .get("from_seq")
        .and_then(Value::as_u64)
        .ok_or(BAD)?;
    let is_closed = closed(&owner["state"])?;
    let writable = wanted.is_some()
        && !is_closed
        && answer["text_outbox_v1"].as_bool() == Some(true)
        && answer["from_seq"].as_u64() == Some(cursor)
        && snapshot.get("turns").is_some_and(Value::is_array);
    let rows = snapshot
        .get("messages")
        .and_then(Value::as_array)
        .ok_or(BAD)?;
    let mut seen = HashSet::new();
    let messages = rows
        .iter()
        .filter_map(|row| {
            let row_id = identifier(&row["id"]).ok()?;
            if row
                .get("session_id")
                .is_some_and(|owner| owner.as_str() != Some(id.as_str()))
                || !seen.insert(row_id.clone())
            {
                return None;
            }
            let role = match row["role"].as_str()? {
                "user" => MessageRole::User,
                "assistant" => MessageRole::Assistant,
                "system" => MessageRole::System,
                _ => return None,
            };
            let (text, display_parts) = display_content(row);
            let state = if row["partial"].as_bool() == Some(true) {
                MessageState::Interrupted
            } else {
                MessageState::Completed
            };
            Some(Message {
                id: row_id,
                role,
                text,
                state,
                display_parts,
            })
        })
        .collect();
    let mut notices = HashMap::new();
    let mut visited = HashSet::new();
    if !is_closed && let Some(rows) = snapshot.get("pending_approvals").and_then(Value::as_array) {
        for row in rows.iter().take(256) {
            if row["session_id"].as_str() != Some(id.as_str()) {
                continue;
            }
            let Ok(request) = identifier(&row["request_id"]) else {
                continue;
            };
            if !visited.insert(request.clone()) {
                notices.remove(&request);
                continue;
            }
            if let Some(n) = notice(row, now_ms) {
                notices.insert(request, n);
            }
        }
    }
    Ok(Attached {
        transcript: Transcript {
            session_id: id,
            messages,
            closed: is_closed,
            writable,
            cursor,
        },
        notices,
    })
}

pub(crate) struct EventFrame<'a> {
    pub(crate) kind: &'a str,
    pub(crate) seq: u64,
    pub(crate) owner: SessionId,
    pub(crate) payload: &'a Value,
}

pub(crate) fn event_frame(frame: &Value) -> Option<EventFrame<'_>> {
    if frame["jsonrpc"].as_str()? != "2.0"
        || frame["method"].as_str()? != "event"
        || frame.get("id").is_some()
    {
        return None;
    }
    let params = frame.get("params")?;
    let owner = session(&params["session_id"]).ok()?;
    let payload = params.get("payload").filter(|p| p.is_object())?;
    if payload
        .get("session_id")
        .is_some_and(|id| id.as_str() != Some(owner.as_str()))
    {
        return None;
    }
    let seq = params["seq"].as_u64().filter(|n| *n > 0)?;
    Some(EventFrame {
        kind: params["type"].as_str()?,
        seq,
        owner,
        payload,
    })
}

pub(crate) fn turn_event(frame: &EventFrame<'_>) -> Option<ClientEvent> {
    let turn_id = identifier(&frame.payload["turn_id"]).ok()?;
    if frame.kind == "turn.delta" {
        if frame
            .payload
            .get("kind")
            .is_some_and(|kind| kind.as_str() != Some("text"))
        {
            return None;
        }
        let part_index = frame
            .payload
            .get("part_index")
            .map(unsigned)
            .transpose()
            .ok()?
            .unwrap_or(0);
        return Some(ClientEvent::TextDelta {
            session_id: frame.owner.clone(),
            seq: frame.seq,
            turn_id,
            part_index,
            text: frame.payload["text"].as_str()?.into(),
        });
    }
    let name = frame.payload["state"].as_str()?;
    let state = match (frame.kind, name) {
        ("turn.completed", "completed") => MessageState::Completed,
        ("turn.failed", "failed") => MessageState::Failed,
        ("turn.interrupted", "interrupted") => MessageState::Interrupted,
        ("turn.cancelled", "cancelled") => MessageState::Cancelled,
        _ => return None,
    };
    Some(ClientEvent::TurnFinished {
        session_id: frame.owner.clone(),
        seq: frame.seq,
        turn_id,
        state,
    })
}

pub(crate) fn notice(payload: &Value, now_ms: u64) -> Option<Notice> {
    let turn_id = identifier(&payload["turn_id"]).ok()?;
    if turn_id.starts_with("page:") || payload["tool"].as_str()?.trim().is_empty() {
        return None;
    }
    let expires = payload["expires_at"].as_u64().filter(|t| *t > now_ms)?;
    Some(Notice { turn_id, expires })
}

pub(crate) fn identifier(value: &Value) -> Result<String, ClientError> {
    let id = value.as_str().filter(|v| valid_identifier(v)).ok_or(BAD)?;
    Ok(id.into())
}
fn session(value: &Value) -> Result<SessionId, ClientError> {
    SessionId::new(identifier(value)?).map_err(|_| BAD)
}
fn closed(value: &Value) -> Result<bool, ClientError> {
    match value.as_str() {
        Some("open") => Ok(false),
        Some("closed") => Ok(true),
        _ => Err(BAD),
    }
}
fn nullable_string(value: &Value) -> Result<Option<String>, ClientError> {
    if value.is_null() {
        Ok(None)
    } else {
        Ok(Some(value.as_str().ok_or(BAD)?.into()))
    }
}
fn unsigned(value: &Value) -> Result<u32, ClientError> {
    value.as_u64().and_then(|n| n.try_into().ok()).ok_or(BAD)
}
fn opt_uint(value: &Value) -> Result<Option<u32>, ClientError> {
    if value.is_null() {
        Ok(None)
    } else {
        unsigned(value).map(Some)
    }
}
fn opt_number(value: &Value) -> Result<Option<u64>, ClientError> {
    if value.is_null() {
        Ok(None)
    } else {
        value.as_u64().map(Some).ok_or(BAD)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metadata_ack_must_match_the_intended_value() {
        let id = SessionId::new("s").unwrap();
        let group = SessionGroupId::new("g").unwrap();
        let (method, request) = session_edit(&id, &SessionEdit::AssignGroup(Some(group.clone())), "fixture-proof");
        assert_eq!(method.wire(), "session/group.assign");
        assert_eq!(request, json!({"session_id":"s","group_id":"g","csrf":"fixture-proof"}));
        assert!(session_edit_ack(&json!({"ok":true,"group_id":"g"}), &id, &SessionEdit::AssignGroup(Some(group.clone()))).is_ok());
        assert_eq!(session_edit_ack(&json!({"ok":true,"group_id":"other"}), &id, &SessionEdit::AssignGroup(Some(group))), Err(BAD));
        assert!(session_edit_ack(&json!({"ok":true,"archived_at":null}), &id, &SessionEdit::Archive(false)).is_ok());
        assert_eq!(session_edit_ack(&json!({"ok":true}), &id, &SessionEdit::Archive(false)), Err(BAD));
    }

    #[test]
    fn full_search_pages_are_checked_and_page_offset_never_loops() {
        let valid = json!({"total":3,"results":[{"session_id":"s","title":"命中","matched_in":"body","archived":false,"snippet":"一行"}]});
        assert_eq!(search_results(&valid, 1).unwrap().next_offset, Some(2));
        assert_eq!(search_results(&valid, 2).unwrap().next_offset, None);
        assert_eq!(search_results(&json!({"total":5,"results":[]}), 0).unwrap().next_offset, None);
        let invalid = json!({"total":1,"results":[{"session_id":"s","title":"命中","matched_in":"unknown","archived":false,"snippet":null}]});
        assert_eq!(search_results(&invalid, 0), Err(BAD));
    }

    fn snapshot(id: &str, cursor: u64, grant: bool) -> Value {
        json!({"session_id":id, "from_seq": cursor, "text_outbox_v1":grant,
            "snapshot":{"from_seq":cursor,"session":{"id":id,"state":"open"},"turns":[],"messages":[
                {"session_id":id,"id":"m","role":"assistant","content":"fixture"},
                {"session_id":"different","id":"n","role":"user","content":"discard"}]}})
    }
    #[test]
    fn attachment_history_follows_exact_snapshot_without_acquiring_a_write_grant() {
        let id = SessionId::new("mine").unwrap();
        let mut frame = snapshot("mine", 3, false);
        let valid = |kind, mime, name, size| json!({
            "type":kind, "file_id":"blb_0123456789abcdefghijklmnop",
            "mime":mime, "name":name, "size":size, "url":"https://ignored.example/",
        });
        frame["snapshot"]["messages"][0]["parts"] = json!([
            {"type":"text","text":"开始"},
            valid("image", "image/png", "<标签>.png", 1024),
            {"type":"text","text":"继续"},
            valid("file", "application/pdf", "规格.pdf", 1200),
            valid("file", "text/plain", "../private", 200),
            valid("image", "image/svg+xml", "bad.svg", 200),
            valid("file", "text/plain", "empty.txt", 0),
            {"type":"file","file_id":"foreign","mime":"text/plain","name":"other.txt","size":1},
        ]);
        frame["snapshot"]["messages"][1]["parts"] = json!([valid("file", "text/plain", "outside.txt", 512)]);
        let received = attachment(&frame, Some(&id), 0).unwrap().transcript;
        assert!(!received.writable);
        assert_eq!(received.messages.len(), 1);
        assert_eq!(received.messages[0].text, "开始\n继续");
        assert_eq!(received.messages[0].display_parts, vec![
            TranscriptPart::Text("开始".into()),
            TranscriptPart::Attachment(AttachmentMetadata { kind: AttachmentKind::Image, name: "<标签>.png".into(), size: 1024 }),
            TranscriptPart::Text("继续".into()),
            TranscriptPart::Attachment(AttachmentMetadata { kind: AttachmentKind::Document, name: "规格.pdf".into(), size: 1200 }),
        ]);
        let other = SessionId::new("other").unwrap();
        assert!(matches!(attachment(&frame, Some(&other), 0), Err(ClientError::ProtocolMismatch)));
    }

    #[test]
    fn attachment_projection_is_bounded_and_does_not_infer_file_cards_from_text() {
        let mut item = json!({"type":"file","file_id":"blb_0123456789abcdefghijklmnop","mime":"text/plain","name":"file.txt","size":1});
        let parts = vec![item.clone(); 30];
        assert_eq!(display_content(&json!({"parts":parts})).1.len(), 20);
        for bad in ["", "..\\file.txt", "name\u{202e}.txt", "name\u{0000}.txt"] {
            item["name"] = bad.into();
            assert!(display_attachment(&item).is_none());
        }
        assert_eq!(display_content(&json!({"content":"[文件: a.txt]"})), ("[文件: a.txt]".into(), Vec::new()));
        assert_eq!(display_content(&json!({"parts":[{"type":"file"}],"content":"[文件: a.txt]"})), (String::new(), Vec::new()));
    }

    #[test]
    fn group_names_and_receipts_are_exact_and_never_generic() {
        assert!(SessionGroupName::from_text(" ").is_err());
        assert!(SessionGroupName::from_text(&"群".repeat(65)).is_err());
        assert!(SessionGroupName::from_text("坏\n群").is_err());
        let name = SessionGroupName::from_text("  设计组  ").unwrap();
        assert_eq!(name.as_str(), "设计组");
        let existing = SessionGroup {
            id: SessionGroupId::new("existing").unwrap(), name: "旧名".to_owned(), session_count: 2,
        };
        let new_id = "11111111111141118111111111111111";
        let create = SessionGroupEdit::Create(name.clone());
        let (method, params) = group_edit(&create, "only-fixture");
        assert_eq!(method.wire(), "session/group.create");
        assert_eq!(params, json!({"name":"设计组","csrf":"only-fixture"}));
        let ack = |id| json!({"group":{"group_id":id,"name":"设计组","created_at":42,"sort_order":0}});
        assert_eq!(group_edit_ack(&ack(new_id), &create, std::slice::from_ref(&existing)).unwrap().as_str(), new_id);
        assert!(group_edit_ack(&ack("arbitrary"), &create, &[]).is_err());
        let rename = SessionGroupEdit::rename(&existing, name);
        assert!(!rename.can_apply_to(&[]));
        assert!(rename.can_apply_to(std::slice::from_ref(&existing)));
        let (method, params) = group_edit(&rename, "only-fixture");
        assert_eq!(method.wire(), "session/group.update");
        assert_eq!(params, json!({"group_id":"existing","name":"设计组","csrf":"only-fixture"}));
        assert!(group_edit_ack(&ack(new_id), &rename, &[]).is_err());
        assert_eq!(group_edit_ack(&ack("existing"), &rename, &[]).unwrap(), existing.id);
    }

    #[test]
    fn exact_write_grant_cannot_move_between_sessions() {
        let a = SessionId::new("a").unwrap();
        assert!(
            attachment(&snapshot("a", 3, true), Some(&a), 0)
                .unwrap()
                .transcript
                .writable
        );
        assert!(matches!(
            attachment(&snapshot("b", 3, true), Some(&a), 0),
            Err(ClientError::ProtocolMismatch)
        ));
        assert!(
            !attachment(&snapshot("a", 3, true), None, 0)
                .unwrap()
                .transcript
                .writable
        );
        let mut mismatched = snapshot("a", 3, true);
        mismatched["from_seq"] = 7.into();
        assert!(
            !attachment(&mismatched, Some(&a), 0)
                .unwrap()
                .transcript
                .writable
        );
        assert_eq!(
            attachment(&snapshot("a", 3, true), Some(&a), 0)
                .unwrap()
                .transcript
                .messages
                .len(),
            1
        );
    }

    #[test]
    fn rejects_foreign_hidden_or_unnamed_events() {
        let mut frame = json!({"jsonrpc":"2.0","method":"event","params":{"type":"turn.delta","seq":3,
            "session_id":"owner","payload":{"turn_id":"t","text":"text","kind":"text"}}});
        assert!(turn_event(&event_frame(&frame).unwrap()).is_some());
        frame["params"]["payload"]["kind"] = "reasoning".into();
        assert!(turn_event(&event_frame(&frame).unwrap()).is_none());
        frame["params"]["payload"]["session_id"] = "another".into();
        assert!(event_frame(&frame).is_none());
    }

    #[test]
    fn browser_requests_and_approval_notices_match_exact_contract() {
        let id = SessionId::new("a").unwrap();
        assert_eq!(Method::SessionList.wire(), "session/list");
        assert_eq!(Method::Attach.wire(), "ui/attach");
        assert_eq!(Method::Submit.wire(), "ui/submit");
        assert_eq!(
            page_request(
                SessionQuery {
                    archived: Some(false),
                    cursor: Some(3)
                },
                50
            )
            .unwrap(),
            json!({"limit":50,"cursor":3,"archived":false})
        );
        assert!(
            page_request(
                SessionQuery {
                    archived: None,
                    cursor: Some(u32::MAX)
                },
                50
            )
            .is_err()
        );
        assert_eq!(
            attach_request(Some(&id)),
            json!({"session_id":"a","text_outbox_v1":true})
        );
        assert_eq!(attach_request(None), json!({"session_id":null}));
        let input = Submission::new(id.clone(), "user-id", "fixture").unwrap();
        assert_eq!(
            submit_request(&input, "test-proof"),
            json!({
                "session_id":"a","client_msg_id":"user-id","content":[{"type":"text","text":"fixture"}],
                "text_outbox_v1":true,"csrf":"test-proof"
            })
        );
        let result = page(
            &json!({"sessions":[{"session_id":"a","title":null,"updated_at":70,
            "archived_at":null,"pinned_at":4,"unread":1,"state":"open"}], "next_cursor":1}),
        )
        .unwrap();
        assert!(result.sessions[0].pinned);
        assert_eq!(result.next_cursor, Some(1));
        let mut fixture = snapshot("a", 3, true);
        fixture["snapshot"]["pending_approvals"] = json!([
            {"session_id":"a","request_id":"duplicate","turn_id":"t","expires_at":60,"tool":"fixture","args":{"hidden":1}},
            {"session_id":"a","request_id":"duplicate","turn_id":"t","expires_at":60,"tool":"fixture","args":{"hidden":2}},
            {"session_id":"a","request_id":"safe","turn_id":"review","expires_at":60,"tool":"fixture","args":{"hidden":3}}
        ]);
        let notices = attachment(&fixture, Some(&id), 25).unwrap().notices;
        assert_eq!(notices.len(), 1);
        assert_eq!(notices["safe"].turn_id, "review");
        assert_eq!(notices["safe"].expires, 60);
    }

    #[test]
    fn only_curated_codes_and_strict_receipts_escape() {
        assert_eq!(
            auth_error(&json!("raw detail not for UI")),
            ClientError::CoreUnavailable
        );
        assert!(receipt(&json!({"turn_id":"t","queue_pos":"0"})).is_err());
        assert_eq!(
            receipt(&json!({"turn_id":"t","queue_pos":0}))
                .unwrap()
                .queue_position,
            0
        );
    }
}
