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
    Attach,
    Submit,
}
impl Method {
    pub(crate) const fn wire(self) -> &'static str {
        match self {
            Self::SessionList => "session/list",
            Self::Attach => "ui/attach",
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
            })
        })
        .collect::<Result<Vec<_>, _>>()?;
    Ok(SessionPage {
        sessions,
        next_cursor,
    })
}

pub(crate) fn receipt(value: &Value) -> Result<SendReceipt, ClientError> {
    Ok(SendReceipt {
        turn_id: identifier(&value["turn_id"])?,
        queue_position: unsigned(&value["queue_pos"])?,
    })
}

pub(crate) fn auth_error(value: &Value) -> ClientError {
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
            let text = row["parts"]
                .as_array()
                .map(|p| {
                    p.iter()
                        .filter_map(|p| match p["type"].as_str()? {
                            "text" => p["text"].as_str(),
                            "image" => Some("[图片]"),
                            "file" => Some("[文件]"),
                            _ => None,
                        })
                        .collect::<Vec<_>>()
                        .join("\n")
                })
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| row["content"].as_str().unwrap_or_default().into());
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
    fn snapshot(id: &str, cursor: u64, grant: bool) -> Value {
        json!({"session_id":id, "from_seq": cursor, "text_outbox_v1":grant,
            "snapshot":{"from_seq":cursor,"session":{"id":id,"state":"open"},"turns":[],"messages":[
                {"session_id":id,"id":"m","role":"assistant","content":"fixture"},
                {"session_id":"different","id":"n","role":"user","content":"discard"}]}})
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
