use super::*;
use crate::queued_turns::decode::{cancel_ack, cancel_request};

impl State {
    pub(super) fn publish_queue(&mut self, from_snapshot: bool) {
        if let Some(active) = self.active.as_ref() {
            self.emit(ClientEvent::QueueAvailability {
                session_id: active.id.clone(),
                seq: active.cursor,
                from_snapshot,
                rows: active.queue.rows(&active.id, active.writable),
            });
        }
    }
}

impl BrowserClient {
    pub(super) async fn cancel_current_queued(&self, target: QueuedCancelTarget) -> Result<(), ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let body = {
            let mut s = self.shared.state.borrow_mut();
            let proof = s.proof.clone().ok_or(ClientError::PairingRequired)?;
            if !s.status.capabilities.submit_text { return Err(ClientError::ReadOnlySession); }
            let active = s.active.as_mut().filter(|a| a.id == target.session && a.writable)
                .ok_or(ClientError::ReadOnlySession)?;
            if !active.queue.claim(&target) { return Err(ClientError::NotFound); }
            cancel_request(&target, &proof)
        };
        // No stop fallback, no second write, no authority derived from queue positions.
        let ack = self.rpc(&socket, Method::QueueCancel, body, true).await?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() || !cancel_ack(&ack) {
            return Err(ClientError::OutcomeUnknown);
        }
        Ok(())
    }
}
