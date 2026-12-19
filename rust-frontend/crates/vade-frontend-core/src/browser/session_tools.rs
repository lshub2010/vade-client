use super::*;

// An abandoned group read owns only its slot. A pending write can have been committed:
// retire its connection instead of treating a dropped operation as repeatable.
struct GroupFrame<'a> { shared: &'a Shared, socket: &'a WebSocket, id: Option<u32>, write: bool }
impl Drop for GroupFrame<'_> {
    fn drop(&mut self) {
        if !current_socket(self.shared, self.socket) { return; }
        let mut state = self.shared.state.borrow_mut();
        if !state.pending.as_ref().is_some_and(|p| Some(p.id) == self.id && p.write == self.write) { return; }
        if self.write {
            drop(state);
            retire(self.shared, ClientError::OutcomeUnknown, false);
        } else {
            state.pending.take();
        }
    }
}

impl BrowserClient {
    pub(super) async fn change_group(&self, id: SessionId, edit: SessionGroupEdit) -> Result<Vec<SessionGroup>, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        self.group_scope(&socket, &id)?;

        let before = self.group_catalog(&socket).await?;
        self.group_scope(&socket, &id)?;
        if !edit.can_apply_to(&before) { return Err(ClientError::NotFound); }
        let (method, params) = {
            let state = self.shared.state.borrow();
            let proof = state.proof.as_deref().ok_or(ClientError::PairingRequired)?;
            wire::group_edit(&edit, proof)
        };
        // The pinned group RPC carries no session parameter. The current writable
        // attachment is checked locally and the Core applies its own auth/CSRF.
        let answer = self.group_frame(&socket, method, params, true).await.map_err(|err| match err {
            ClientError::InvalidArgument | ClientError::NotFound | ClientError::ReadOnlySession
                | ClientError::PermissionDenied | ClientError::SameOriginRequired | ClientError::Unsupported => err,
            _ => ClientError::OutcomeUnknown,
        })?;
        self.group_scope(&socket, &id).map_err(|_| ClientError::OutcomeUnknown)?;
        let group = wire::group_edit_ack(&answer, &edit, &before).map_err(|_| ClientError::OutcomeUnknown)?;
        let after = self.group_catalog(&socket).await.map_err(|_| ClientError::OutcomeUnknown)?;
        self.group_scope(&socket, &id).map_err(|_| ClientError::OutcomeUnknown)?;
        if !after.iter().any(|row| row.id == group && row.name == edit.name().as_str()) {
            return Err(ClientError::OutcomeUnknown);
        }
        Ok(after)
    }

    fn group_scope(&self, socket: &WebSocket, id: &SessionId) -> Result<(), ClientError> {
        if !current_socket(&self.shared, socket) || !self.valid_lease() { return Err(ClientError::PairingChanged); }
        let state = self.shared.state.borrow();
        if !state.status.capabilities.submit_text
            || !state.active.as_ref().is_some_and(|active| active.writable && &active.id == id)
        { return Err(ClientError::ReadOnlySession); }
        Ok(())
    }

    async fn group_catalog(&self, socket: &WebSocket) -> Result<Vec<SessionGroup>, ClientError> {
        let answer = self.group_frame(socket, Method::SessionGroups, json!({}), false).await?;
        wire::session_groups(&answer)
    }

    async fn group_frame(&self, socket: &WebSocket, method: Method, params: Value, write: bool) -> Result<Value, ClientError> {
        let _frame = GroupFrame {
            shared: &self.shared, socket, id: self.shared.state.borrow().number.checked_add(1), write
        };
        self.rpc(socket, method, params, write).await
    }

    pub(super) async fn read_session_groups(&self) -> Result<Vec<SessionGroup>, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let answer = self.rpc(&socket, Method::SessionGroups, json!({}), false).await?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() {
            return Err(ClientError::PairingChanged);
        }
        wire::session_groups(&answer)
    }

    pub(super) async fn find_sessions(&self, request: SearchRequest) -> Result<SessionSearchPage, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let answer = self.rpc(&socket, Method::SessionSearch, wire::search_request(&request), false).await?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() {
            return Err(ClientError::PairingChanged);
        }
        wire::search_results(&answer, request.offset())
    }

    pub(super) async fn change_session(&self, id: SessionId, edit: SessionEdit) -> Result<(), ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let (method, params) = {
            let state = self.shared.state.borrow();
            // No write inferred from the actor, a search hit, a cookie, or a catalog row.
            // This is the exact current live writable attachment already required for text.
            if !state.active.as_ref().is_some_and(|active| active.writable && active.id == id) {
                return Err(ClientError::ReadOnlySession);
            }
            wire::session_edit(&id, &edit, state.proof.as_deref().ok_or(ClientError::PairingRequired)?)
        };
        let answer = self.rpc(&socket, method, params, true).await?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() {
            return Err(ClientError::OutcomeUnknown);
        }
        wire::session_edit_ack(&answer, &id, &edit).map_err(|_| ClientError::OutcomeUnknown)
    }
}
