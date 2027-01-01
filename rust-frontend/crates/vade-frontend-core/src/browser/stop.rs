//! Exact-running-turn projection + explicitly requested write on an existing authorized link.
use super::*;

pub(super) struct StopTracker {
    attachment: u32,
    running: Option<String>,
    requested: Option<String>,
}
impl StopTracker {
    pub(super) fn from_queue(attachment: u32, queue: &Value) -> Self {
        Self { attachment, running: Self::queue_turn(queue), requested: None }
    }

    fn queue_turn(queue: &Value) -> Option<String> {
        if queue["running_state"] == "running" {
            wire::identifier(&queue["running"]).ok()
        } else {
            None
        }
    }

    pub(super) fn observe(&mut self, frame: &wire::EventFrame<'_>) -> bool {
        let next = match frame.kind {
            "queue.updated" if frame.payload["session_id"] == frame.owner.as_str() => Self::queue_turn(frame.payload),
            "queue.updated" => None,
            "turn.started" if frame.payload["state"] == "running" => {
                wire::identifier(&frame.payload["turn_id"]).ok()
            }
            "session.closed" => None,
            "turn.completed" | "turn.failed" | "turn.interrupted" | "turn.cancelled"
            | "turn.approval_required" | "turn.input_required"
                if self.running.as_deref().is_some_and(|id| frame.payload["turn_id"] == id) =>
                { None }
            _ => return false,
        };
        if self.running == next { return false; }
        self.running = next;
        true
    }

    fn target(&self, session: &SessionId) -> Option<StopTarget> {
        let turn_id = self.running.as_ref()?.clone();
        (self.requested.as_ref() != Some(&turn_id)).then(|| StopTarget {
            session_id: session.clone(), turn_id, attachment: self.attachment,
        })
    }
}

impl State {
    pub(super) fn publish_stop(&mut self, from_snapshot: bool) {
        if let Some(active) = self.active.as_ref() {
            self.emit(ClientEvent::StopAvailability {
                session_id: active.id.clone(), seq: active.cursor, from_snapshot,
                target: if active.writable { active.stop.target(&active.id) } else { None },
            });
        }
    }
}

impl BrowserClient {
    pub(super) async fn interrupt_current(&self, target: StopTarget) -> Result<(), ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let params = {
            let mut s = self.shared.state.borrow_mut();
            let proof = s.proof.clone().ok_or(ClientError::PairingRequired)?;
            let active = s.active.as_mut().filter(|a| a.id == target.session_id)
                .ok_or(ClientError::ReadOnlySession)?;
            if !active.writable { return Err(ClientError::ReadOnlySession); }
            if active.stop.target(&active.id).as_ref() != Some(&target)
                || active.notices.values().any(|notice| notice.expires > now_ms())
            { return Err(ClientError::NotFound); }
            active.stop.requested = Some(target.turn_id.clone());
            json!({"session_id": target.session_id.as_str(), "turn_id": target.turn_id, "csrf": proof})
        };
        let reply = self.rpc(&socket, Method::Interrupt, params, true).await?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() || reply["ok"] != true {
            return Err(ClientError::OutcomeUnknown);
        }
        Ok(())
    }
}
