//! New, framework-independent Rust boundary for Vade's authenticated frontend.
//! Browser transport is same-origin only; a desktop transport must not borrow a browser credential.
#![forbid(unsafe_code)]

#[cfg(all(target_arch = "wasm32", feature = "web"))]
mod browser;
mod model;
mod projection;
#[cfg(feature = "web")]
mod wire;

#[cfg(all(target_arch = "wasm32", feature = "web"))]
pub use browser::BrowserClient;
pub use model::*;
pub use projection::{ApplyEvent, AttachTicket, Projection};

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
    fn disconnect(&self) -> ClientFuture<'_, ClientStatus>;
    fn list_sessions(&self, query: SessionQuery) -> ClientFuture<'_, SessionPage>;
    fn open_session(&self, session: SessionId) -> ClientFuture<'_, Transcript>;
    fn create_session(&self) -> ClientFuture<'_, Transcript>;
    fn submit_text(&self, submission: Submission) -> ClientFuture<'_, SendReceipt>;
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
