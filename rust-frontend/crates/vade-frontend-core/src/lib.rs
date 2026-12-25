//! New, framework-independent Rust boundary for Vade's authenticated frontend.
//! Browser transport is same-origin only; a desktop transport must not borrow a browser credential.
#![forbid(unsafe_code)]

#[cfg(all(target_arch = "wasm32", feature = "web"))]
mod browser;
mod stored_image;
pub use stored_image::StoredImageTarget;
mod model_views;
pub use model_views::{BudgetState, ModelCatalog, ModelChoice, SessionModelChange, ModelSource, ModelSummary, ModelUsage, SessionBudget, SessionUsage, UsageDay};
mod model;
mod projection;
mod queued_turns;
mod session_close;
pub use session_close::SessionCloseTarget;
pub use queued_turns::{QueuedCancelTarget, QueuedTurn};
mod session_tools;
mod secondary;
pub use secondary::{TaskPage, TaskRow, TaskCursor, TaskFilter, TaskKindFilter, TaskStateFilter, ModuleEntry, ModulePageRef, PassivePage};
#[cfg(feature = "web")]
mod wire;

#[cfg(all(target_arch = "wasm32", feature = "web"))]
pub use browser::BrowserClient;
pub use model::*;
pub use projection::{ApplyEvent, AttachTicket, Projection};
pub use session_tools::{SearchRequest, SessionEdit, SessionGroup, SessionGroupEdit, SessionGroupId, SessionGroupName, SessionSearchHit, SessionSearchPage, SessionTitle};

use std::{future::Future, pin::Pin};

pub type ClientFuture<'a, T> = Pin<Box<dyn Future<Output = Result<T, ClientError>> + 'a>>;

/// No credential material, network URLs, raw op dispatch, OS facilities or tool payloads cross this seam.
pub trait FrontendClient {
    fn status(&self) -> ClientStatus;
    fn drain_events(&self) -> Vec<ClientEvent>;
    fn pair_browser(&self, code: BrowserPairingCode) -> ClientFuture<'_, ClientStatus>;
    fn reconnect_browser(&self) -> ClientFuture<'_, ClientStatus> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn cancel_queued_turn(&self, _: QueuedCancelTarget) -> ClientFuture<'_, ()> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn disconnect(&self) -> ClientFuture<'_, ClientStatus>;
    fn list_sessions(&self, query: SessionQuery) -> ClientFuture<'_, SessionPage>;
    fn open_session(&self, session: SessionId) -> ClientFuture<'_, Transcript>;
    fn create_session(&self) -> ClientFuture<'_, Transcript>;
    fn submit_text(&self, submission: Submission) -> ClientFuture<'_, SendReceipt>;
    fn session_close_target(&self, _: &SessionId) -> Option<SessionCloseTarget> { None }
    fn close_session(&self, _: SessionCloseTarget) -> ClientFuture<'_, Transcript> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn prepare_stored_image(&self, _: StoredImageTarget) -> ClientFuture<'_, ()> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn save_stored_image(&self, _: &StoredImageTarget) -> Result<(), ClientError> {
        Err(ClientError::Unsupported)
    }
    fn stop_generation(&self, _: StopTarget) -> ClientFuture<'_, ()> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn has_session_tools(&self) -> bool { false }
    fn session_groups(&self) -> ClientFuture<'_, Vec<SessionGroup>> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn edit_session_group(&self, _: SessionId, _: SessionGroupEdit) -> ClientFuture<'_, Vec<SessionGroup>> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn search_sessions(&self, _: SearchRequest) -> ClientFuture<'_, SessionSearchPage> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn edit_session(&self, _: SessionId, _: SessionEdit) -> ClientFuture<'_, ()> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn read_tasks(&self, cursor: Option<TaskCursor>) -> ClientFuture<'_, TaskPage> {
        self.read_filtered_tasks(cursor, TaskFilter::default())
    }
    fn read_filtered_tasks(&self, _: Option<TaskCursor>, _: TaskFilter) -> ClientFuture<'_, TaskPage> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn read_modules(&self) -> ClientFuture<'_, Vec<ModuleEntry>> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn list_models(&self) -> ClientFuture<'_, ModelCatalog> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn session_model(&self, _: SessionId) -> ClientFuture<'_, ModelChoice> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn set_session_model(&self, _: SessionId, _: SessionModelChange) -> ClientFuture<'_, ModelChoice> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }
    fn session_usage(&self, _: SessionId) -> ClientFuture<'_, SessionUsage> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }

    fn read_module_page(&self, _: ModulePageRef) -> ClientFuture<'_, PassivePage> {
        Box::pin(async { Err(ClientError::Unsupported) })
    }

}

/// Deliberately has no dependency on the previous UI vault or a fake data source.
pub struct UnavailableClient(ClientError);

impl UnavailableClient {
    pub const fn desktop() -> Self {
        Self(ClientError::NativeTransportUnavailable)
    }
    pub const fn browser() -> Self {
        Self(ClientError::SameOriginRequired)
    }

    fn unavailable<T>(&self) -> ClientFuture<'_, T> {
        let reason = self.0;
        Box::pin(async move { Err(reason) })
    }
}

impl FrontendClient for UnavailableClient {
    fn status(&self) -> ClientStatus {
        ClientStatus::unavailable(self.0)
    }
    fn drain_events(&self) -> Vec<ClientEvent> {
        Vec::new()
    }
    fn pair_browser(&self, _: BrowserPairingCode) -> ClientFuture<'_, ClientStatus> {
        self.unavailable()
    }
    fn disconnect(&self) -> ClientFuture<'_, ClientStatus> {
        Box::pin(async { Ok(self.status()) })
    }
    fn list_sessions(&self, _: SessionQuery) -> ClientFuture<'_, SessionPage> {
        self.unavailable()
    }
    fn open_session(&self, _: SessionId) -> ClientFuture<'_, Transcript> {
        self.unavailable()
    }
    fn create_session(&self) -> ClientFuture<'_, Transcript> {
        self.unavailable()
    }
    fn submit_text(&self, _: Submission) -> ClientFuture<'_, SendReceipt> {
        self.unavailable()
    }
}
