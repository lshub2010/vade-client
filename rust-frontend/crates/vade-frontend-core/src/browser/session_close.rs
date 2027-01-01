use super::*;

impl BrowserClient {
    pub(super) fn idle_close_target(&self, id: &SessionId) -> Option<SessionCloseTarget> {
        if !self.valid_lease() { return None; }
        let state = self.shared.state.borrow();
        if state.status.phase != ConnectionPhase::Connected || !state.status.capabilities.submit_text
            || !state.socket.as_ref().is_some_and(|socket| socket.ws.ready_state() == WebSocket::OPEN)
        { return None; }
        let active = state.active.as_ref().filter(|a| &a.id == id && a.writable)?;
        if active.notices.values().any(|n| n.expires > now_ms()) { return None; }
        active.close.target(id)
    }

    pub(super) async fn close_idle_session(&self, target: SessionCloseTarget) -> Result<Transcript, ClientError> {
        let owner = self.exclusive()?;
        let socket = self.online()?;
        if self.idle_close_target(&target.session).as_ref() != Some(&target) { return Err(ClientError::NotFound); }
        let body = {
            let mut state = self.shared.state.borrow_mut();
            let proof = state.proof.clone().ok_or(ClientError::PairingRequired)?;
            let active = state.active.as_mut().filter(|a| a.id == target.session && a.writable)
                .ok_or(ClientError::ReadOnlySession)?;
            if !active.close.claim(&target) { return Err(ClientError::NotFound); }
            json!({"session_id":target.session.as_str(),"csrf":proof})
        };
        let answer = self.rpc(&socket, Method::SessionClose, body, true).await;
        if let Err(error) = &answer && matches!(error, ClientError::InvalidArgument | ClientError::NotFound
            | ClientError::Unsupported | ClientError::PermissionDenied | ClientError::ReadOnlySession
            | ClientError::SameOriginRequired)
        { return Err(*error); }

        // After an accepted or uncertain write, fail closed on this attachment until a readback.
        if !current_socket(&self.shared, &socket) || !self.valid_lease() {
            return Err(ClientError::OutcomeUnknown);
        }
        {
            let mut state = self.shared.state.borrow_mut();
            let Some(active) = state.active.as_mut().filter(|active|
                active.id == target.session && active.close.attachment == target.attachment)
            else { return Err(ClientError::OutcomeUnknown); };
            active.writable = false;
            active.close.revoke_idle();
            state.emit(ClientEvent::Writability { session_id: target.session.clone(), writable: false });
            state.report(ConnectionPhase::Connected, None);
        }
        if !answer.is_ok_and(|ack| ack["ok"] == true && ack["state"] == "closed") {
            return Err(ClientError::OutcomeUnknown);
        }
        // No retry or write fallback. Reattach for an authoritative snapshot on this same connection.
        drop(owner);
        let confirmed = self.attach_expected(Some(target.session), true).await.map_err(|_| ClientError::OutcomeUnknown)?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() { return Err(ClientError::OutcomeUnknown); }
        Ok(confirmed)
    }
}
