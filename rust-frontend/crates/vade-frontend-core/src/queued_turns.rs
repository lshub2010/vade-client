use crate::SessionId;

/// An exact queued turn on the same authorized attachment and queue revision.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct QueuedCancelTarget {
    pub(crate) session: SessionId,
    pub(crate) turn: String,
    pub(crate) attachment: u32,
    pub(crate) revision: u64,
}

impl QueuedCancelTarget {
    pub fn session_id(&self) -> &SessionId { &self.session }
    pub fn turn_id(&self) -> &str { &self.turn }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct QueuedTurn {
    pub turn_id: String,
    pub position: usize,
    pub excerpt: Option<String>,
    pub cancel: Option<QueuedCancelTarget>,
}

#[cfg(feature = "web")]
#[cfg_attr(not(any(target_arch = "wasm32", test)), allow(dead_code))]
pub(crate) mod decode {
    use super::*;
    use crate::wire::{self, EventFrame};
    use serde_json::{Value, json};
    use std::collections::{HashMap, HashSet};

    const MAX_QUEUE: usize = 128;
    const MAX_EXCERPT: usize = 100;

    pub(crate) struct QueueTracker {
        attachment: u32,
        revision: u64,
        pending: Vec<String>,
        requested: HashSet<String>,
        excerpts: HashMap<String, String>,
    }

    fn pending(queue: &Value) -> Option<Vec<String>> {
        let running = match queue.get("running")? {
            Value::Null => None,
            value => Some(wire::identifier(value).ok()?),
        };
        let rows = queue.get("pending")?.as_array()?;
        if rows.len() > MAX_QUEUE { return None; }
        let mut seen = HashSet::new();
        rows.iter().map(|row| {
            let id = wire::identifier(&row["turn_id"]).ok()?;
            (row["state"] == "queued" && running.as_ref() != Some(&id) && seen.insert(id.clone()))
                .then_some(id)
        }).collect()
    }

    fn literal_excerpt(row: &Value, owner: &SessionId, turn: &str) -> Option<String> {
        if row["session_id"].as_str() != Some(owner.as_str()) || row["turn_id"].as_str() != Some(turn)
            || row["role"] != "user" || wire::identifier(&row["id"]).is_err() || !row["superseded_by"].is_null()
            || row.get("parts").is_some_and(|parts| parts.as_array().is_none_or(|parts| parts.iter().any(|p| p["type"] != "text")))
        { return None; }
        let content = row["content"].as_str()?;
        let compact = content.trim().chars().filter(|c| !c.is_control() || *c == '\n')
            .map(|c| if c == '\n' { ' ' } else { c });
        let mut chars = compact.peekable();
        let mut text: String = chars.by_ref().take(MAX_EXCERPT).collect();
        if text.trim().is_empty() { return None; }
        if chars.peek().is_some() { text.push('…'); }
        Some(text)
    }

    impl QueueTracker {
        pub(crate) fn from_snapshot(attachment: u32, revision: u64, owner: &SessionId, snapshot: &Value) -> Self {
            let pending = pending(&snapshot["queue"]).unwrap_or_default();
            let mut excerpts = HashMap::new();
            let mut ambiguous = HashSet::new();
            if let Some(rows) = snapshot["messages"].as_array() {
                for row in rows {
                    let Some(turn) = row["turn_id"].as_str().filter(|id| pending.iter().any(|p| p == id)) else { continue; };
                    if let Some(text) = literal_excerpt(row, owner, turn) {
                        if excerpts.insert(turn.to_owned(), text).is_some() { ambiguous.insert(turn.to_owned()); }
                    }
                }
            }
            for turn in ambiguous { excerpts.remove(&turn); }
            Self { attachment, revision, pending, requested: HashSet::new(), excerpts }
        }

        pub(crate) fn observe(&mut self, frame: &EventFrame<'_>) -> bool {
            if frame.seq <= self.revision { return false; }
            let next = match frame.kind {
                "queue.updated" if frame.payload["session_id"].as_str() == Some(frame.owner.as_str()) => {
                    pending(frame.payload).unwrap_or_default()
                }
                "queue.updated" | "session.closed" => Vec::new(),
                "turn.started" | "turn.cancelled" | "turn.completed" | "turn.interrupted" | "turn.failed" => {
                    let Some(id) = frame.payload["turn_id"].as_str() else { return false; };
                    if !self.pending.iter().any(|p| p == id) { return false; }
                    self.pending.iter().filter(|p| p.as_str() != id).cloned().collect()
                }
                _ => return false,
            };
            self.pending = next;
            self.revision = frame.seq;
            self.excerpts.retain(|id, _| self.pending.contains(id));
            self.requested.retain(|id| self.pending.contains(id));
            true
        }

        pub(crate) fn rows(&self, session: &SessionId, writable: bool) -> Vec<QueuedTurn> {
            self.pending.iter().enumerate().map(|(idx, id)| QueuedTurn {
                turn_id: id.clone(), position: idx + 1, excerpt: self.excerpts.get(id).cloned(),
                cancel: (writable && !self.requested.contains(id)).then(|| QueuedCancelTarget {
                    session: session.clone(), turn: id.clone(), attachment: self.attachment, revision: self.revision,
                }),
            }).collect()
        }

        pub(crate) fn claim(&mut self, target: &QueuedCancelTarget) -> bool {
            self.attachment == target.attachment && self.revision == target.revision
                && self.pending.contains(&target.turn) && self.requested.insert(target.turn.clone())
        }
    }

    pub(crate) fn cancel_request(target: &QueuedCancelTarget, proof: &str) -> Value {
        json!({"session_id":target.session.as_str(),"turn_id":target.turn,"csrf":proof})
    }

    pub(crate) fn cancel_ack(value: &Value) -> bool { value["ok"].as_bool() == Some(true) }

    #[cfg(test)]
    mod tests {
        use super::*;

        fn queue(running: Option<&str>, pending: &[&str]) -> Value {
            json!({"running":running,"pending":pending.iter().map(|id| json!({"turn_id":id,"state":"queued"})).collect::<Vec<_>>()})
        }
        fn snapshot() -> Value {
            json!({"queue":queue(None,&["A","B"]),"messages":[
                {"session_id":"s","turn_id":"A","role":"user","id":"mA","content":"<safe as literal>"},
                {"session_id":"other","turn_id":"B","role":"user","id":"mB","content":"not in current session"}
            ]})
        }

        #[test]
        fn stale_a_cannot_cancel_b_after_a_starts_or_a_reattach() {
            let s = SessionId::new("s").unwrap();
            let mut live = QueueTracker::from_snapshot(7, 10, &s, &snapshot());
            let a = live.rows(&s,true)[0].cancel.clone().unwrap();
            let b = live.rows(&s,true)[1].cancel.clone().unwrap();
            assert_eq!(live.rows(&s,true)[0].excerpt.as_deref(), Some("<safe as literal>"));
            assert!(live.rows(&s,false).iter().all(|row| row.cancel.is_none()));
            assert!(live.rows(&s,true)[1].excerpt.is_none());
            let started = json!({"turn_id":"A","state":"running"});
            assert!(live.observe(&EventFrame { kind:"turn.started", seq:11, owner:s.clone(), payload:&started }));
            assert!(!live.claim(&a) && !live.claim(&b));
            let fresh = live.rows(&s,true);
            assert_eq!(fresh.len(),1);
            assert_eq!(fresh[0].turn_id,"B");
            assert_eq!(fresh[0].position,1);
            let only_b = fresh[0].cancel.clone().unwrap();
            let mut latest = QueueTracker::from_snapshot(8, 11, &s, &json!({"queue":queue(Some("A"),&["B"])}));
            assert!(!latest.claim(&only_b));
            assert!(live.claim(&only_b));
            let replay = json!({"session_id":"s","running":null,"pending":[{"turn_id":"A","state":"queued"}]});
            assert!(!live.observe(&EventFrame { kind:"queue.updated",seq:10,owner:s.clone(),payload:&replay }));
            assert!(!live.claim(&only_b));
            assert_eq!(cancel_request(&only_b,"proof"),json!({"session_id":"s","turn_id":"B","csrf":"proof"}));
        }

        #[test]
        fn malformed_queue_or_terminal_event_never_creates_a_cancel_target() {
            let s = SessionId::new("s").unwrap();
            let mut live = QueueTracker::from_snapshot(7, 10, &s, &snapshot());
            let contradiction = json!({"session_id":"s","running":"A","pending":[{"turn_id":"A","state":"queued"}]});
            live.observe(&EventFrame { kind:"queue.updated",seq:11,owner:s.clone(),payload:&contradiction });
            assert!(live.rows(&s,true).is_empty());
            assert!(!cancel_ack(&json!({"ok":"true"})));
            assert!(!cancel_ack(&json!({"ok":false})));
            assert!(cancel_ack(&json!({"ok":true})));
        }
    }
}
