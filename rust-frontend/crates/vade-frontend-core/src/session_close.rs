use crate::SessionId;

/// Opaque proof of the current writable attachment's most recently witnessed idle queue.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionCloseTarget {
    pub(crate) session: SessionId,
    pub(crate) attachment: u32,
    pub(crate) revision: u64,
}

impl SessionCloseTarget {
    pub fn session_id(&self) -> &SessionId { &self.session }
}

#[cfg(feature = "web")]
#[cfg_attr(not(any(target_arch = "wasm32", test)), allow(dead_code))]
pub(crate) mod decode {
    use super::*;
    use crate::wire::EventFrame;
    use serde_json::Value;

    pub(crate) struct CloseTracker {
        pub(crate) attachment: u32,
        revision: u64,
        complete: bool,
        idle: bool,
        attempted: bool,
    }

    fn idle_queue(queue: &Value) -> bool {
        // The pinned Core emits no running_state for a session which has never had a queue.
        queue.get("running").is_some_and(Value::is_null)
            && queue.get("running_state").is_none_or(Value::is_null)
            && queue["pending"].as_array().is_some_and(Vec::is_empty)
    }

    impl CloseTracker {
        pub(crate) fn from_snapshot(attachment: u32, revision: u64, snapshot: &Value) -> Self {
            let approvals = snapshot["pending_approvals"].as_array();
            let inputs = snapshot["pending_inputs"].as_array();
            let complete = approvals.is_some() && inputs.is_some() && snapshot["pending_truncated"] == false;
            let idle = complete && approvals.is_some_and(Vec::is_empty) && inputs.is_some_and(Vec::is_empty)
                && idle_queue(&snapshot["queue"]);
            Self { attachment, revision, complete, idle, attempted: false }
        }

        pub(crate) fn observe(&mut self, frame: &EventFrame<'_>) {
            if frame.seq <= self.revision { return; }
            match frame.kind {
                "queue.updated" => {
                    self.idle = frame.payload["session_id"].as_str() == Some(frame.owner.as_str())
                        && idle_queue(frame.payload);
                }
                "turn.started" | "turn.input_required" | "turn.approval_required" | "session.closed" => self.idle = false,
                _ => return,
            }
            self.revision = frame.seq;
        }

        pub(crate) fn revoke_idle(&mut self) { self.idle = false; }

        pub(crate) fn target(&self, session: &SessionId) -> Option<SessionCloseTarget> {
            (self.complete && self.idle && !self.attempted).then(|| SessionCloseTarget {
                session: session.clone(), attachment: self.attachment, revision: self.revision
            })
        }

        pub(crate) fn claim(&mut self, target: &SessionCloseTarget) -> bool {
            if self.target(&target.session).as_ref() != Some(target) { return false; }
            self.attempted = true;
            true
        }
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use serde_json::json;

        #[test]
        fn explicit_idle_witness_is_complete_scoped_and_one_shot() {
            let scope = SessionId::new("example").unwrap();
            let snapshot = json!({"pending_approvals":[],"pending_inputs":[],"pending_truncated":false,
                "queue":{"running":null,"pending":[]}});
            let mut state = CloseTracker::from_snapshot(1, 5, &snapshot);
            let token = state.target(&scope).unwrap();
            let mut stale = CloseTracker::from_snapshot(2, 5, &snapshot);
            assert!(!stale.claim(&token));
            let running = json!({"session_id":"example","running":"active","running_state":"waiting_input","pending":[]});
            state.observe(&EventFrame { kind:"queue.updated", owner: scope.clone(), seq: 6, payload:&running });
            assert!(!state.claim(&token));
            let idle = json!({"session_id":"example","running":null,"running_state":null,"pending":[]});
            state.observe(&EventFrame { kind:"queue.updated", owner: scope.clone(), seq: 7, payload:&idle });
            let fresh = state.target(&scope).unwrap();
            assert!(state.claim(&fresh));
            assert!(!state.claim(&fresh));
            assert!(CloseTracker::from_snapshot(1, 5, &json!({"queue":{"running":null,"pending":[]}})).target(&scope).is_none());
        }
    }
}
