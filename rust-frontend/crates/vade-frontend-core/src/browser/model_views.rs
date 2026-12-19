use super::{BrowserClient, ClientError, Method, SessionId, current_socket, json};
use crate::{ModelCatalog, ModelChoice, SessionUsage, model_views::decode};
use serde_json::Value;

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

    async fn read_model_frame(&self, method: Method, session: Option<&SessionId>) -> Result<Value, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let is_current_attachment = || session.is_none_or(|id| {
            self.shared.state.borrow().active.as_ref().is_some_and(|active| &active.id == id)
        });
        if !is_current_attachment() { return Err(ClientError::PairingChanged); }
        let params = if let Some(id) = session { json!({"session_id": id.as_str()}) } else { json!({}) };
        let value = self.rpc(&socket, method, params, false).await?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() || !is_current_attachment() {
            return Err(ClientError::PairingChanged);
        }
        Ok(value)
    }
}
