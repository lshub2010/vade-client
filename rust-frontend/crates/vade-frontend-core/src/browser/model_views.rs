use super::{BrowserClient, ClientError, Method, SessionId, Shared, current_socket, json, retire};
use crate::{ModelCatalog, ModelChoice, SessionModelChange, SessionUsage, model_views::decode};
use serde_json::Value;
use web_sys::WebSocket;

// If a component unmounts, a canceled read releases only its own slot.
// An abandoned mutation is not retried: retire that socket if still in flight.
struct ModelFrame<'a> { shared: &'a Shared, socket: &'a WebSocket, id: Option<u32>, write: bool }
impl Drop for ModelFrame<'_> {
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
    pub(super) async fn read_model_catalog(&self) -> Result<ModelCatalog, ClientError> {
        let value = self.read_model_frame(Method::ModelList, None).await.map_err(|err| {
            if err == ClientError::NotFound { ClientError::Unsupported } else { err }
        })?;
        decode::catalog(&value)
    }

    pub(super) async fn read_session_model(&self, session: SessionId) -> Result<ModelChoice, ClientError> {
        let value = self.read_model_frame(Method::SessionModelGet, Some(&session)).await?;
        decode::choice(&value)
    }

    pub(super) async fn read_session_usage(&self, session: SessionId) -> Result<SessionUsage, ClientError> {
        let value = self.read_model_frame(Method::SessionUsageGet, Some(&session)).await?;
        decode::usage(&value, &session)
    }

    pub(super) async fn change_session_model(&self, session: SessionId, change: SessionModelChange) -> Result<ModelChoice, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        self.model_scope(&socket, Some(&session), true)?;
        if let Some(id) = change.model_id() {
            // No authority from a picker row; verify availability on this exact live Core.
            let current = self.model_rpc(&socket, Method::ModelList, json!({}), false).await?;
            self.model_scope(&socket, Some(&session), true)?;
            SessionModelChange::select(&decode::catalog(&current)?, id)?;
        }

        self.model_scope(&socket, Some(&session), true)?;
        let params = {
            let state = self.shared.state.borrow();
            let proof = state.proof.as_deref().ok_or(ClientError::PairingRequired)?;
            decode::model_set_request(&session, &change, proof)
        };
        // Exactly one write. In particular, a broken or timed-out receipt never retries it.
        let ack = self.model_rpc(&socket, Method::SessionModelSet, params, true).await?;
        self.model_scope(&socket, Some(&session), true).map_err(|_| ClientError::OutcomeUnknown)?;
        decode::model_set_ack(&ack, &change).map_err(|_| ClientError::OutcomeUnknown)?;

        let current = self.model_rpc(&socket, Method::SessionModelGet, json!({"session_id":session.as_str()}), false).await
            .map_err(|_| ClientError::OutcomeUnknown)?;
        self.model_scope(&socket, Some(&session), false).map_err(|_| ClientError::OutcomeUnknown)?;
        let selection = decode::choice(&current).map_err(|_| ClientError::OutcomeUnknown)?;
        if !decode::confirms(&change, selection.model_id.as_deref(), selection.source) {
            return Err(ClientError::OutcomeUnknown);
        }
        Ok(selection)
    }

    async fn read_model_frame(&self, method: Method, session: Option<&SessionId>) -> Result<Value, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        self.model_scope(&socket, session, false)?;
        let params = if let Some(id) = session { json!({"session_id": id.as_str()}) } else { json!({}) };
        let value = self.model_rpc(&socket, method, params, false).await?;
        self.model_scope(&socket, session, false)?;
        Ok(value)
    }

    async fn model_rpc(&self, socket: &WebSocket, method: Method, params: Value, write: bool) -> Result<Value, ClientError> {
        let _owned = ModelFrame { shared: &self.shared, socket, id: self.shared.state.borrow().number.checked_add(1), write };
        self.rpc(socket, method, params, write).await
    }

    fn model_scope(&self, socket: &WebSocket, session: Option<&SessionId>, writable: bool) -> Result<(), ClientError> {
        if !current_socket(&self.shared, socket) || !self.valid_lease() { return Err(ClientError::PairingChanged); }
        let state = self.shared.state.borrow();
        if writable && !state.status.capabilities.submit_text { return Err(ClientError::ReadOnlySession); }
        if !session.is_none_or(|id| state.active.as_ref().is_some_and(|a| &a.id == id && (!writable || a.writable))) {
            return Err(if writable { ClientError::ReadOnlySession } else { ClientError::PairingChanged });
        }
        Ok(())
    }
}
