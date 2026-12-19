//! Real browser transport for the exact deployed HTTPS Core data origin. No native backend here.
mod session_tools;
mod catalog;
mod stop;
mod stored_read;
mod queue;
mod session_close;
mod model_views;

use futures_channel::oneshot;
use js_sys::{Date, Object, Reflect, Uint8Array};
use serde_json::{Value, json};
use std::{
    cell::{Cell, RefCell},
    collections::{HashMap, VecDeque},
    rc::Rc,
};
use wasm_bindgen::{JsCast, JsValue, closure::Closure};
use wasm_bindgen_futures::{JsFuture, spawn_local};
use web_sys::{
    AbortController, BinaryType, Event, HtmlDocument, MessageEvent, ReadableStreamDefaultReader,
    Request, RequestCache, RequestCredentials, RequestInit, RequestMode, RequestRedirect, Response,
    WebSocket, Window,
};

use crate::{
    wire::{self, Method},
    *,
};

const MAX_FRAME: usize = 4 * 1024 * 1024;
const MAX_HTTP: usize = 16 * 1024;
const MAX_EVENTS: usize = 512;

#[derive(Clone)]
pub struct BrowserClient {
    shared: Rc<Shared>,
}
struct Shared {
    window: Option<Window>,
    origin: Option<String>,
    state: RefCell<State>,
    busy: Cell<bool>,
    stored_read_busy: Cell<bool>,
}
struct State {
    status: ClientStatus,
    proof: Option<String>,
    socket: Option<Socket>,
    heartbeat: Option<Timer>,
    pending: Option<Pending>,
    number: u32,
    events: VecDeque<ClientEvent>,
    active: Option<Active>,
    opening: Option<Opening>,
}
struct Socket {
    ws: WebSocket,
    _message: Closure<dyn FnMut(MessageEvent)>,
    _close: Closure<dyn FnMut(Event)>,
}
impl Drop for Socket {
    fn drop(&mut self) {
        self.ws.set_onmessage(None);
        self.ws.set_onclose(None);
        let _ = self.ws.close();
    }
}
struct Active {
    id: SessionId,
    cursor: u64,
    writable: bool,
    notices: HashMap<String, wire::Notice>,
    image_targets: Vec<StoredImageTarget>,
    prepared_image: Option<stored_read::PreparedImage>,
    approval_endings: u16,
    stop: stop::StopTracker,
    queue: crate::queued_turns::decode::QueueTracker,
    close: crate::session_close::decode::CloseTracker,
}
struct Opening {
    id: SessionId,
    frames: Vec<Value>,
    overflow: bool,
}
struct Pending {
    id: u32,
    write: bool,
    result: oneshot::Sender<Result<Value, ClientError>>,
}
struct TimedResponse {
    response: Response,
    _deadline: Timer,
}
struct Timer {
    window: Window,
    id: i32,
    interval: bool,
    _handler: Closure<dyn FnMut()>,
}
impl Drop for Timer {
    fn drop(&mut self) {
        if self.interval {
            self.window.clear_interval_with_handle(self.id);
        } else {
            self.window.clear_timeout_with_handle(self.id);
        }
    }
}
struct Busy<'a>(&'a Cell<bool>);
impl Drop for Busy<'_> {
    fn drop(&mut self) {
        self.0.set(false);
    }
}

impl Default for BrowserClient {
    fn default() -> Self {
        Self::new()
    }
}

impl BrowserClient {
    pub fn new() -> Self {
        let window = web_sys::window();
        let origin = window.as_ref().and_then(secure_origin);
        let status = if origin.is_some() {
            ClientStatus::browser(ConnectionPhase::Disconnected, false, None)
        } else {
            ClientStatus::unavailable(ClientError::SameOriginRequired)
        };
        Self {
            shared: Rc::new(Shared {
                window,
                origin,
                busy: Cell::new(false),
                stored_read_busy: Cell::new(false),
                state: RefCell::new(State {
                    status,
                    proof: None,
                    socket: None,
                    heartbeat: None,
                    pending: None,
                    number: 0,
                    events: VecDeque::new(),
                    active: None,
                    opening: None,
                }),
            }),
        }
    }

    fn exclusive(&self) -> Result<Busy<'_>, ClientError> {
        if self.shared.busy.replace(true) {
            return Err(ClientError::Busy);
        }
        Ok(Busy(&self.shared.busy))
    }

    fn exact_origin(&self) -> Result<&str, ClientError> {
        let origin = self
            .shared
            .origin
            .as_deref()
            .ok_or(ClientError::SameOriginRequired)?;
        if self
            .shared
            .window
            .as_ref()
            .and_then(secure_origin)
            .as_deref()
            != Some(origin)
        {
            return Err(ClientError::SameOriginRequired);
        }
        Ok(origin)
    }

    fn current_proof(&self) -> Option<String> {
        current_proof(&self.shared)
    }
    fn valid_lease(&self) -> bool {
        valid_lease(&self.shared)
    }

    async fn fetch(
        &self,
        route: Http,
        body: Option<&str>,
        proof: Option<&str>,
    ) -> Result<TimedResponse, ClientError> {
        let origin = self.exact_origin()?;
        let window = self
            .shared
            .window
            .as_ref()
            .ok_or(ClientError::SameOriginRequired)?;
        let abort = AbortController::new().map_err(|_| ClientError::CoreUnavailable)?;
        let clock_abort = abort.clone();
        let deadline = timer(window, 10_000, false, move || clock_abort.abort())?;
        let options = RequestInit::new();
        options.set_method(route.method());
        options.set_mode(RequestMode::SameOrigin);
        options.set_redirect(RequestRedirect::Error);
        options.set_cache(RequestCache::NoStore);
        options.set_credentials(if matches!(route, Http::Health) {
            RequestCredentials::Omit
        } else {
            RequestCredentials::SameOrigin
        });
        options.set_signal(Some(&abort.signal()));
        if let Some(body) = body {
            options.set_body(&JsValue::from_str(body));
        }
        let request =
            Request::new_with_str_and_init(&format!("{origin}{}", route.path()), &options)
                .map_err(|_| ClientError::CoreUnavailable)?;
        if body.is_some() {
            request
                .headers()
                .set("content-type", "application/json")
                .map_err(|_| ClientError::CoreUnavailable)?;
        }
        if let Some(proof) = proof {
            request
                .headers()
                .set("x-vade-csrf", proof)
                .map_err(|_| ClientError::CoreUnavailable)?;
        }
        let value = JsFuture::from(window.fetch_with_request(&request))
            .await
            .map_err(|_| {
                if abort.signal().aborted() {
                    ClientError::Timeout
                } else {
                    ClientError::CoreUnavailable
                }
            })?;
        let response: Response = value
            .dyn_into()
            .map_err(|_| ClientError::ProtocolMismatch)?;
        if response.redirected() {
            return Err(ClientError::SameOriginRequired);
        }
        Ok(TimedResponse {
            response,
            _deadline: deadline,
        })
    }

    async fn health(&self) -> Result<(), ClientError> {
        let response = self.fetch(Http::Health, None, None).await?;
        if response.response.status() != 200 {
            return Err(ClientError::CoreUnavailable);
        }
        let value = small_json(response).await?;
        if value["ok"].as_bool() != Some(true)
            || !value["version"]
                .as_str()
                .is_some_and(|v| !v.is_empty() && v.len() <= 128)
            || !value["policy_mode"].as_str().is_some_and(|v| !v.is_empty())
        {
            return Err(ClientError::CoreUnavailable);
        }
        Ok(())
    }

    async fn pair(&self, code: BrowserPairingCode) -> Result<ClientStatus, ClientError> {
        let _busy = self.exclusive()?;
        self.exact_origin()?;
        if self.shared.state.borrow().socket.is_some() || self.valid_lease() {
            return Err(ClientError::Busy);
        }
        self.shared.state.borrow_mut().proof = None;
        self.shared
            .state
            .borrow_mut()
            .report(ConnectionPhase::Connecting, None);
        let result = self.mint_and_connect(code).await;
        if let Err(reason) = result {
            retire(&self.shared, reason, false);
        }
        result
    }

    async fn mint_and_connect(
        &self,
        code: BrowserPairingCode,
    ) -> Result<ClientStatus, ClientError> {
        self.health().await?;
        let before = self.current_proof();
        // No opt-in body token, URL parameter, Origin override or cookie manipulation.
        let payload =
            json!({"pair_code":code.wire_value(),"client_name":"vade-rust-web"}).to_string();
        let res = self.fetch(Http::Pair, Some(&payload), None).await?;
        let accepted = res.response.status() == 200;
        let value = small_json(res).await?;
        if !accepted {
            return Err(wire::auth_error(&value["code"]));
        }
        let id = value["device_id"]
            .as_str()
            .ok_or(ClientError::ProtocolMismatch)?;
        if !id
            .strip_prefix("ui-")
            .is_some_and(|x| x.len() == 16 && x.bytes().all(|b| b.is_ascii_hexdigit()))
        {
            return Err(ClientError::ProtocolMismatch);
        }
        let proof = self
            .current_proof()
            .filter(|p| Some(p) != before.as_ref())
            .ok_or(ClientError::BrowserCookieUnavailable)?;
        self.shared.state.borrow_mut().proof = Some(proof);
        self.connect_wss().await
    }

    async fn connect_wss(&self) -> Result<ClientStatus, ClientError> {
        // The platform generates the real Origin and sends its HttpOnly cookie.
        let origin = self
            .exact_origin()?
            .strip_prefix("https:")
            .ok_or(ClientError::SameOriginRequired)?;
        let socket = WebSocket::new(&format!("wss:{origin}/ws"))
            .map_err(|_| ClientError::CoreUnavailable)?;
        socket.set_binary_type(BinaryType::Arraybuffer);
        let weak = Rc::downgrade(&self.shared);
        let message_socket = socket.clone();
        let message = Closure::<dyn FnMut(MessageEvent)>::new(move |e: MessageEvent| {
            let weak = weak.clone();
            let socket = message_socket.clone();
            let data = e.data();
            spawn_local(async move {
                if let Some(shared) = weak.upgrade() {
                    receive(&shared, &socket, data);
                }
            });
        });
        let weak = Rc::downgrade(&self.shared);
        let close_socket = socket.clone();
        let close = Closure::<dyn FnMut(Event)>::new(move |_| {
            let weak = weak.clone();
            let socket = close_socket.clone();
            spawn_local(async move {
                if let Some(shared) = weak.upgrade()
                    && current_socket(&shared, &socket)
                {
                    retire(&shared, ClientError::CoreUnavailable, false);
                }
            });
        });
        socket.set_onmessage(Some(message.as_ref().unchecked_ref()));
        socket.set_onclose(Some(close.as_ref().unchecked_ref()));
        self.shared.state.borrow_mut().socket = Some(Socket {
            ws: socket.clone(),
            _message: message,
            _close: close,
        });
        self.await_open(&socket).await?;
        // A successful application reply, not a WebSocket open event, proves the server accepted pairing.
        wire::page(
            &self
                .rpc(
                    &socket,
                    Method::SessionList,
                    wire::page_request(SessionQuery::default(), 1)?,
                    false,
                )
                .await?,
        )?;
        let weak = Rc::downgrade(&self.shared);
        let heartbeat_socket = socket.clone();
        let window = self
            .shared
            .window
            .as_ref()
            .ok_or(ClientError::CoreUnavailable)?;
        let heartbeat = timer(window, 10_000, true, move || {
            let weak = weak.clone();
            let socket = heartbeat_socket.clone();
            spawn_local(async move {
                let Some(shared) = weak.upgrade() else {
                    return;
                };
                if !current_socket(&shared, &socket) {
                    return;
                }
                if !valid_lease(&shared) {
                    retire(&shared, ClientError::PairingChanged, true);
                    return;
                }
                if notify(&shared, &socket, "ui/ping", json!({})).is_err() {
                    retire(&shared, ClientError::CoreUnavailable, false);
                }
            });
        })?;
        let mut s = self.shared.state.borrow_mut();
        s.heartbeat = Some(heartbeat);
        s.report(ConnectionPhase::Connected, None);
        Ok(s.status)
    }

    async fn await_open(&self, socket: &WebSocket) -> Result<(), ClientError> {
        if socket.ready_state() == WebSocket::OPEN {
            return Ok(());
        }
        let (tx, rx) = oneshot::channel();
        let tx = Rc::new(RefCell::new(Some(tx)));
        let on_open = tx.clone();
        let open_cb = Closure::<dyn FnMut(Event)>::new(move |_| {
            if let Some(tx) = on_open.borrow_mut().take() {
                let _ = tx.send(Ok(()));
            }
        });
        let on_error = tx.clone();
        let err_cb = Closure::<dyn FnMut(Event)>::new(move |_| {
            if let Some(tx) = on_error.borrow_mut().take() {
                let _ = tx.send(Err(ClientError::CoreUnavailable));
            }
        });
        socket.set_onopen(Some(open_cb.as_ref().unchecked_ref()));
        socket.set_onerror(Some(err_cb.as_ref().unchecked_ref()));
        let result = async {
            let deadline = self
                .shared
                .window
                .as_ref()
                .ok_or(ClientError::CoreUnavailable)?;
            let _timer = timer(deadline, 10_000, false, move || {
                if let Some(tx) = tx.borrow_mut().take() {
                    let _ = tx.send(Err(ClientError::Timeout));
                }
            })?;
            rx.await.unwrap_or(Err(ClientError::CoreUnavailable))
        }
        .await;
        socket.set_onopen(None);
        socket.set_onerror(None);
        result
    }

    async fn rpc(
        &self,
        socket: &WebSocket,
        method: Method,
        params: Value,
        write: bool,
    ) -> Result<Value, ClientError> {
        if !current_socket(&self.shared, socket)
            || socket.ready_state() != WebSocket::OPEN
            || !self.valid_lease()
        {
            return Err(ClientError::CoreUnavailable);
        }
        let (tx, rx) = oneshot::channel();
        let id = {
            let mut s = self.shared.state.borrow_mut();
            if s.pending.is_some() {
                return Err(ClientError::Busy);
            }
            s.number = s
                .number
                .checked_add(1)
                .ok_or(ClientError::CoreUnavailable)?;
            s.number
        };
        let weak = Rc::downgrade(&self.shared);
        let window = self
            .shared
            .window
            .as_ref()
            .ok_or(ClientError::CoreUnavailable)?;
        let _limit = timer(window, 16_000, false, move || {
            if let Some(shared) = weak.upgrade() {
                let deadline_applies = shared
                    .state
                    .borrow()
                    .pending
                    .as_ref()
                    .is_some_and(|p| p.id == id);
                if deadline_applies {
                    retire(&shared, ClientError::Timeout, false);
                }
            }
        })?;
        self.shared.state.borrow_mut().pending = Some(Pending {
            id,
            write,
            result: tx,
        });
        let body =
            json!({"jsonrpc":"2.0","id":id,"method":method.wire(),"params":params}).to_string();
        if socket.buffered_amount() > 512_000 || socket.send_with_str(&body).is_err() {
            retire(&self.shared, ClientError::CoreUnavailable, false);
        }
        rx.await.unwrap_or(Err(if write {
            ClientError::OutcomeUnknown
        } else {
            ClientError::CoreUnavailable
        }))
    }

    fn online(&self) -> Result<WebSocket, ClientError> {
        if !self.valid_lease() {
            if self.shared.state.borrow().proof.is_some() {
                retire(&self.shared, ClientError::PairingChanged, true);
                return Err(ClientError::PairingChanged);
            }
            return Err(ClientError::CoreUnavailable);
        }
        let s = self.shared.state.borrow();
        if s.status.phase != ConnectionPhase::Connected {
            return Err(ClientError::CoreUnavailable);
        }
        s.socket
            .as_ref()
            .filter(|x| x.ws.ready_state() == WebSocket::OPEN)
            .map(|x| x.ws.clone())
            .ok_or(ClientError::CoreUnavailable)
    }

    async fn attach(&self, wanted: Option<SessionId>) -> Result<Transcript, ClientError> {
        self.attach_expected(wanted, false).await
    }

    async fn attach_expected(&self, wanted: Option<SessionId>, verify_closed: bool) -> Result<Transcript, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let previous = {
            let mut s = self.shared.state.borrow_mut();
            let old = s.active.take();
            s.events.retain(|event| !matches!(event, ClientEvent::StopAvailability { .. } | ClientEvent::QueueAvailability { .. }));
            s.opening = wanted.clone().map(|id| Opening {
                id,
                frames: Vec::new(),
                overflow: false,
            });
            s.report(ConnectionPhase::Connected, None);
            old
        };
        let result = async {
            if let Some(previous) = previous
                && wanted.as_ref() != Some(&previous.id)
            {
                notify(
                    &self.shared,
                    &socket,
                    "ui/detach",
                    json!({"session_id":previous.id.as_str()}),
                )?;
            }
            let response = self
                .rpc(
                    &socket,
                    Method::Attach,
                    wire::attach_request(wanted.as_ref()),
                    wanted.is_none(),
                )
                .await?;
            let attached =
                wire::attachment(&response, wanted.as_ref(), now_ms()).map_err(|error| {
                    if wanted.is_none() {
                        ClientError::OutcomeUnknown
                    } else {
                        error
                    }
                })?;
            if verify_closed && !(attached.transcript.closed && !attached.transcript.writable
                && response["text_outbox_v1"].as_bool() == Some(false)
                && response["from_seq"].as_u64() == Some(attached.transcript.cursor))
            { return Err(ClientError::OutcomeUnknown); }
            let opening = self.shared.state.borrow_mut().opening.take();
            if opening.as_ref().is_some_and(|o| o.overflow) {
                retire(&self.shared, ClientError::ProtocolMismatch, false);
                return Err(ClientError::ProtocolMismatch);
            }
            if !current_socket(&self.shared, &socket) || !self.valid_lease() {
                return Err(if wanted.is_none() {
                    ClientError::OutcomeUnknown
                } else {
                    ClientError::PairingChanged
                });
            }
            let t = attached.transcript;
            {
                let mut s = self.shared.state.borrow_mut();
                let stop = stop::StopTracker::from_queue(s.number, &response["snapshot"]["queue"]);
                let queue = crate::queued_turns::decode::QueueTracker::from_snapshot(
                    s.number, t.cursor, &t.session_id, &response["snapshot"]);
                let close = crate::session_close::decode::CloseTracker::from_snapshot(
                    s.number, t.cursor, &response["snapshot"]);
                s.active = Some(Active {
                    id: t.session_id.clone(),
                    cursor: t.cursor,
                    writable: t.writable,
                    notices: attached.notices,
                    image_targets: t.messages.iter().flat_map(|message| &message.display_parts).filter_map(|part| {
                        if let TranscriptPart::StoredImage(_, key) = part { Some(key.clone()) } else { None }
                    }).collect(),
                    prepared_image: None,
                    approval_endings: 0,
                    stop,
                    queue,
                    close,
                });
                s.report(ConnectionPhase::Connected, None);
                s.emit(ClientEvent::Snapshot(t.clone()));
                s.publish_stop(true);
                s.publish_queue(true);
                s.notice_event();
            }
            if let Some(opening) = opening {
                for frame in opening.frames {
                    process_event(&self.shared, &socket, frame);
                }
            }
            Ok(t)
        }
        .await;
        if result.is_err() {
            self.shared.state.borrow_mut().opening = None;
        }
        result
    }

    async fn send(&self, input: Submission) -> Result<SendReceipt, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let params = {
            let mut s = self.shared.state.borrow_mut();
            let Some(active) = s.active.as_mut().filter(|a| a.writable && &a.id == input.session_id()) else {
                return Err(ClientError::ReadOnlySession);
            };
            // A successful submit can reach Core before the next queue event.
            active.close.revoke_idle();
            wire::submit_request(
                &input,
                s.proof.as_deref().ok_or(ClientError::PairingRequired)?,
            )
        };
        let result = self.rpc(&socket, Method::Submit, params, true).await?;
        wire::receipt(&result).map_err(|_| ClientError::OutcomeUnknown)
    }

    async fn end(&self) -> Result<ClientStatus, ClientError> {
        let _busy = self.exclusive()?;
        if self.shared.origin.is_none() {
            return Ok(self.status());
        }
        let proof = self.shared.state.borrow_mut().proof.take();
        retire(&self.shared, ClientError::CoreUnavailable, true);
        if let Some(proof) = proof
            && self.current_proof().as_deref() == Some(proof.as_str())
        {
            let revoked = self
                .fetch(Http::Revoke, None, Some(&proof))
                .await
                .is_ok_and(|r| r.response.status() == 204);
            if !revoked {
                return Err(ClientError::RevocationUnconfirmed);
            }
        }
        self.shared
            .state
            .borrow_mut()
            .report(ConnectionPhase::Disconnected, None);
        Ok(self.status())
    }
}

impl FrontendClient for BrowserClient {
    fn status(&self) -> ClientStatus {
        if self.shared.state.borrow().proof.is_some() && !self.valid_lease() {
            retire(&self.shared, ClientError::PairingChanged, true);
        }
        self.shared.state.borrow().status
    }
    fn drain_events(&self) -> Vec<ClientEvent> {
        let _ = self.status();
        self.shared.state.borrow_mut().events.drain(..).collect()
    }
    fn pair_browser(&self, code: BrowserPairingCode) -> ClientFuture<'_, ClientStatus> {
        Box::pin(self.pair(code))
    }
    fn reconnect_browser(&self) -> ClientFuture<'_, ClientStatus> {
        Box::pin(async move {
            let _busy = self.exclusive()?;
            self.exact_origin()?;
            if self.shared.state.borrow().socket.is_some() {
                return Err(ClientError::Busy);
            }
            if !self.valid_lease() {
                return Err(ClientError::PairingRequired);
            }
            self.shared
                .state
                .borrow_mut()
                .report(ConnectionPhase::Reconnecting, None);
            let result = self.connect_wss().await;
            if let Err(reason) = result {
                retire(&self.shared, reason, false);
            }
            result
        })
    }
    fn disconnect(&self) -> ClientFuture<'_, ClientStatus> {
        Box::pin(self.end())
    }
    fn list_sessions(&self, query: SessionQuery) -> ClientFuture<'_, SessionPage> {
        Box::pin(async move {
            let _busy = self.exclusive()?;
            let socket = self.online()?;
            let result = self
                .rpc(
                    &socket,
                    Method::SessionList,
                    wire::page_request(query, 50)?,
                    false,
                )
                .await?;
            wire::page(&result)
        })
    }
    fn open_session(&self, session: SessionId) -> ClientFuture<'_, Transcript> {
        Box::pin(self.attach(Some(session)))
    }
    fn create_session(&self) -> ClientFuture<'_, Transcript> {
        Box::pin(self.attach(None))
    }
    fn submit_text(&self, submission: Submission) -> ClientFuture<'_, SendReceipt> {
        Box::pin(self.send(submission))
    }
    fn prepare_stored_image(&self, target: StoredImageTarget) -> ClientFuture<'_, ()> {
        Box::pin(self.read_stored_image(target))
    }
    fn save_stored_image(&self, target: &StoredImageTarget) -> Result<(), ClientError> {
        self.request_stored_image_save(target)
    }
    fn cancel_queued_turn(&self, target: QueuedCancelTarget) -> ClientFuture<'_, ()> {
        Box::pin(self.cancel_current_queued(target))
    }
    fn session_close_target(&self, session: &SessionId) -> Option<SessionCloseTarget> {
        self.idle_close_target(session)
    }
    fn close_session(&self, target: SessionCloseTarget) -> ClientFuture<'_, Transcript> {
        Box::pin(self.close_idle_session(target))
    }
    fn stop_generation(&self, target: StopTarget) -> ClientFuture<'_, ()> {
        Box::pin(self.interrupt_current(target))
    }
    fn has_session_tools(&self) -> bool { self.status().phase == ConnectionPhase::Connected }
    fn session_groups(&self) -> ClientFuture<'_, Vec<SessionGroup>> {
        Box::pin(self.read_session_groups())
    }
    fn edit_session_group(&self, id: SessionId, edit: SessionGroupEdit) -> ClientFuture<'_, Vec<SessionGroup>> {
        Box::pin(self.change_group(id, edit))
    }
    fn search_sessions(&self, request: SearchRequest) -> ClientFuture<'_, SessionSearchPage> {
        Box::pin(self.find_sessions(request))
    }
    fn edit_session(&self, id: SessionId, edit: SessionEdit) -> ClientFuture<'_, ()> {
        Box::pin(self.change_session(id, edit))
    }
    fn read_filtered_tasks(&self, cursor: Option<TaskCursor>, filter: TaskFilter) -> ClientFuture<'_, TaskPage> {
        Box::pin(self.catalog_tasks(cursor, filter))
    }
    fn read_modules(&self) -> ClientFuture<'_, Vec<ModuleEntry>> {
        Box::pin(self.catalog_modules())
    }
    fn list_models(&self) -> ClientFuture<'_, ModelCatalog> { Box::pin(self.read_model_catalog()) }
    fn session_model(&self, session: SessionId) -> ClientFuture<'_, ModelChoice> { Box::pin(self.read_session_model(session)) }
    fn set_session_model(&self, session: SessionId, change: SessionModelChange) -> ClientFuture<'_, ModelChoice> {
        Box::pin(self.change_session_model(session, change))
    }
    fn session_usage(&self, session: SessionId) -> ClientFuture<'_, SessionUsage> { Box::pin(self.read_session_usage(session)) }

    fn read_module_page(&self, page: ModulePageRef) -> ClientFuture<'_, PassivePage> {
        Box::pin(self.catalog_page(page))
    }

}

impl State {
    fn emit(&mut self, event: ClientEvent) {
        if self.events.len() >= MAX_EVENTS {
            // Do not silently continue a UI that lost stream fragments; force an authoritative refresh.
            self.events.clear();
            if let Some(active) = self.active.as_mut() {
                active.writable = false;
                self.events.push_back(ClientEvent::Writability {
                    session_id: active.id.clone(),
                    writable: false,
                });
            }
            self.status = ClientStatus::browser(
                self.status.phase,
                false,
                Some(ClientError::ProtocolMismatch),
            );
            self.events.push_back(ClientEvent::Status(self.status));
            return;
        }
        self.events.push_back(event);
    }
    fn report(&mut self, phase: ConnectionPhase, reason: Option<ClientError>) {
        self.status = ClientStatus::browser(
            phase,
            self.active.as_ref().is_some_and(|a| a.writable),
            reason,
        );
        self.emit(ClientEvent::Status(self.status));
    }
    fn notice_event(&mut self) {
        if let Some(active) = self.active.as_ref() {
            let expires_at_ms = active.notices.values().map(|n| n.expires).collect();
            self.emit(ClientEvent::ApprovalNotices {
                session_id: active.id.clone(),
                expires_at_ms,
                ended_observed: active.approval_endings,
            });
        }
    }
}

enum Http {
    Health,
    Pair,
    Revoke,
}
impl Http {
    fn method(&self) -> &'static str {
        match self {
            Self::Health => "GET",
            Self::Pair => "POST",
            Self::Revoke => "DELETE",
        }
    }
    fn path(&self) -> &'static str {
        match self {
            Self::Health => "/healthz",
            _ => "/ui/session",
        }
    }
}

fn timer(
    window: &Window,
    ms: i32,
    interval: bool,
    handler: impl FnMut() + 'static,
) -> Result<Timer, ClientError> {
    let callback = Closure::<dyn FnMut()>::new(handler);
    let reference = callback.as_ref().unchecked_ref();
    let id = if interval {
        window.set_interval_with_callback_and_timeout_and_arguments_0(reference, ms)
    } else {
        window.set_timeout_with_callback_and_timeout_and_arguments_0(reference, ms)
    }
    .map_err(|_| ClientError::CoreUnavailable)?;
    Ok(Timer {
        window: window.clone(),
        id,
        interval,
        _handler: callback,
    })
}
fn now_ms() -> u64 {
    Date::now().max(0.0) as u64
}
fn secure_origin(window: &Window) -> Option<String> {
    let top = window.top().ok()??;
    if !Object::is(top.as_ref(), window.as_ref()) || !window.is_secure_context() {
        return None;
    }
    let location = window.location();
    if location.protocol().ok()?.as_str() != "https:" {
        return None;
    }
    let origin = location.origin().ok()?;
    (origin.starts_with("https://") && !origin.ends_with('/')).then_some(origin)
}
fn current_proof(shared: &Shared) -> Option<String> {
    let window = shared.window.as_ref()?;
    if secure_origin(window).as_ref() != shared.origin.as_ref() {
        return None;
    }
    let doc: HtmlDocument = window.document()?.dyn_into().ok()?;
    let cookie = doc.cookie().ok()?;
    let mut matches = cookie
        .split(';')
        .filter_map(|v| v.trim().strip_prefix("__Host-ac_csrf="));
    let first = matches.next()?;
    if matches.next().is_some()
        || !(16..=256).contains(&first.len())
        || !first
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'_' | b'-'))
    {
        return None;
    }
    Some(first.into())
}
fn valid_lease(shared: &Shared) -> bool {
    let current = current_proof(shared);
    current.is_some() && shared.state.borrow().proof == current
}
fn current_socket(shared: &Shared, socket: &WebSocket) -> bool {
    shared
        .state
        .borrow()
        .socket
        .as_ref()
        .is_some_and(|current| Object::is(current.ws.as_ref(), socket.as_ref()))
}
fn notify(
    shared: &Shared,
    socket: &WebSocket,
    method: &'static str,
    params: Value,
) -> Result<(), ClientError> {
    if !current_socket(shared, socket)
        || !valid_lease(shared)
        || socket.ready_state() != WebSocket::OPEN
        || !matches!(method, "ui/detach" | "ui/ping")
    {
        return Err(ClientError::CoreUnavailable);
    }
    socket
        .send_with_str(&json!({"jsonrpc":"2.0","method":method,"params":params}).to_string())
        .map_err(|_| ClientError::CoreUnavailable)
}
fn retire(shared: &Shared, reason: ClientError, clear_lease: bool) {
    let mut s = shared.state.borrow_mut();
    s.heartbeat = None;
    s.socket = None;
    s.opening = None;
    if clear_lease {
        s.proof = None;
    }
    if let Some(request) = s.pending.take() {
        let _ = request.result.send(Err(if request.write {
            ClientError::OutcomeUnknown
        } else {
            reason
        }));
    }
    // Any queued old snapshot/event belongs to the retired link, not a reconnect.
    s.events.clear();
    if let Some(active) = s.active.take() {
        s.emit(ClientEvent::Writability {
            session_id: active.id.clone(),
            writable: false,
        });
        s.emit(ClientEvent::ApprovalNotices {
            session_id: active.id,
            expires_at_ms: Vec::new(),
            ended_observed: 0,
        });
    }
    let phase = if shared.origin.is_some() {
        ConnectionPhase::Disconnected
    } else {
        ConnectionPhase::Unavailable
    };
    s.report(phase, Some(reason));
}
fn receive(shared: &Shared, socket: &WebSocket, raw: JsValue) {
    if !current_socket(shared, socket) {
        return;
    }
    if !valid_lease(shared) {
        retire(shared, ClientError::PairingChanged, true);
        return;
    }
    let frame: Value = if let Some(text) = raw.as_string() {
        if text.len() > MAX_FRAME {
            retire(shared, ClientError::ProtocolMismatch, false);
            return;
        }
        match serde_json::from_str(&text) {
            Ok(v) => v,
            Err(_) => return,
        }
    } else if raw.is_instance_of::<js_sys::ArrayBuffer>() {
        let bytes = Uint8Array::new(&raw);
        if bytes.length() as usize > MAX_FRAME {
            retire(shared, ClientError::ProtocolMismatch, false);
            return;
        }
        match serde_json::from_slice(&bytes.to_vec()) {
            Ok(v) => v,
            Err(_) => return,
        }
    } else {
        return;
    };
    if frame["jsonrpc"].as_str() != Some("2.0") {
        return;
    }
    if frame["method"].as_str() == Some("event") {
        process_event(shared, socket, frame);
        return;
    }
    if frame.get("method").is_some() {
        return;
    }
    let mut state = shared.state.borrow_mut();
    if !state
        .pending
        .as_ref()
        .is_some_and(|p| frame["id"].as_u64() == Some(p.id.into()))
    {
        return;
    }
    if let Some(pending) = state.pending.take() {
        let answer = if let (Some(error), None) = (frame["error"].as_object(), frame.get("result"))
        {
            let code = error
                .get("code")
                .map(wire::auth_error)
                .unwrap_or(ClientError::CoreUnavailable);
            Err(
                if pending.write
                    && matches!(code, ClientError::Timeout | ClientError::CoreUnavailable)
                {
                    ClientError::OutcomeUnknown
                } else {
                    code
                },
            )
        } else if frame.get("error").is_none() && frame["result"].is_object() {
            Ok(frame["result"].clone())
        } else {
            Err(if pending.write {
                ClientError::OutcomeUnknown
            } else {
                ClientError::ProtocolMismatch
            })
        };
        let _ = pending.result.send(answer);
    }
}
fn process_event(shared: &Shared, socket: &WebSocket, raw: Value) {
    if !current_socket(shared, socket) || !valid_lease(shared) {
        return;
    }
    let Some(frame) = wire::event_frame(&raw) else {
        return;
    };
    let mut s = shared.state.borrow_mut();
    // Only buffer the selected opening session, and force a fresh read on overflow.
    if let Some(opening) = s.opening.as_mut().filter(|o| o.id == frame.owner) {
        if opening.frames.len() < 64 {
            opening.frames.push(raw);
        } else {
            opening.overflow = true;
        }
        return;
    }
    if matches!(
        frame.kind,
        "session.list_changed" | "session.updated" | "session.closed"
    ) {
        s.emit(ClientEvent::SessionListChanged);
    }
    let Some(active) = s
        .active
        .as_mut()
        .filter(|a| a.id == frame.owner && frame.seq > a.cursor)
    else {
        return;
    };
    active.cursor = frame.seq;
    active.close.observe(&frame);
    let stop_changed = active.stop.observe(&frame);
    let queue_changed = active.queue.observe(&frame);
    if stop_changed { s.publish_stop(false); }
    if queue_changed { s.publish_queue(false); }
    let Some(active) = s.active.as_mut() else { return; };
    match frame.kind {
        "session.updated" if frame.payload["session_id"].as_str() == Some(frame.owner.as_str())
            && frame.payload["state"] == "closed" => {
            active.writable = false;
            active.close.revoke_idle();
            active.notices.clear();
            active.approval_endings = 0;
            s.emit(ClientEvent::SessionClosed { session_id: frame.owner, seq: frame.seq });
            s.notice_event();
            s.report(ConnectionPhase::Connected, None);
        }
        "session.closed" => {
            active.writable = false;
            active.notices.clear();
            active.approval_endings = 0;
            s.emit(ClientEvent::Writability {
                session_id: frame.owner,
                writable: false,
            });
            s.notice_event();
            s.report(ConnectionPhase::Connected, None);
        }
        "turn.approval_required" => {
            if active.notices.len() < 256
                && let Ok(id) = wire::identifier(&frame.payload["request_id"])
                && let Some(notice) = wire::notice(frame.payload, now_ms())
            {
                active.notices.entry(id).or_insert(notice);
                s.notice_event();
            }
        }
        "turn.approval_resolved" => {
            if let Ok(id) = wire::identifier(&frame.payload["request_id"])
                && matches!(frame.payload["decision"].as_str(), Some("approve" | "deny"))
                && active
                    .notices
                    .get(&id)
                    .is_some_and(|n| frame.payload["turn_id"].as_str() == Some(n.turn_id.as_str()))
            {
                active.notices.remove(&id);
                // A matching end event closes the notice, not necessarily the turn.
                // The wire event does not provide a persistent, first-wins audit history.
                active.approval_endings = active.approval_endings.saturating_add(1).min(256);
                s.notice_event();
            }
        }
        _ => {
            if let Some(event) = wire::turn_event(&frame) {
                s.emit(event);
            }
        }
    }
}

async fn small_json(guarded: TimedResponse) -> Result<Value, ClientError> {
    let response = &guarded.response;
    let content_type = response
        .headers()
        .get("content-type")
        .map_err(|_| ClientError::ProtocolMismatch)?;
    if !content_type.is_some_and(|v| v.to_ascii_lowercase().starts_with("application/json")) {
        return Err(ClientError::ProtocolMismatch);
    }
    let stream = response.body().ok_or(ClientError::ProtocolMismatch)?;
    let reader: ReadableStreamDefaultReader = stream
        .get_reader()
        .dyn_into()
        .map_err(|_| ClientError::ProtocolMismatch)?;
    let mut bytes = Vec::new();
    loop {
        let item = JsFuture::from(reader.read())
            .await
            .map_err(|_| ClientError::CoreUnavailable)?;
        let done = Reflect::get(&item, &"done".into())
            .map_err(|_| ClientError::ProtocolMismatch)?
            .as_bool();
        if done == Some(true) {
            break;
        }
        let data =
            Reflect::get(&item, &"value".into()).map_err(|_| ClientError::ProtocolMismatch)?;
        if !data.is_instance_of::<Uint8Array>() {
            return Err(ClientError::ProtocolMismatch);
        }
        let chunk = Uint8Array::new(&data);
        if bytes.len() + chunk.length() as usize > MAX_HTTP {
            let _ = reader.cancel();
            return Err(ClientError::ProtocolMismatch);
        }
        bytes.extend(chunk.to_vec());
    }
    serde_json::from_slice(&bytes).map_err(|_| ClientError::ProtocolMismatch)
}
