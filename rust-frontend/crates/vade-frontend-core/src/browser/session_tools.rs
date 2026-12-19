use super::*;

impl BrowserClient {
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
