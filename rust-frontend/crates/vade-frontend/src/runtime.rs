use std::{collections::BTreeMap, rc::Rc};

use dioxus::prelude::*;
use vade_frontend_chat::{ChatAction, ChatHeaderContent, ChatModel, ChatSessionRail, ChatSubmission, ChatWorkspace, DraftBook, Load, SendOutcome};
use vade_frontend_core::{
    ApplyEvent, ApprovalAccess, BrowserPairingCode, ClientError, ClientEvent, ClientStatus,
    ConnectionPhase, FrontendClient, Message, MessageRole, MessageState, Projection, SessionId,
    SessionQuery, Submission, TransportKind,
};
use vade_frontend_pages::{SecondaryPage, SecondaryRoute};

use crate::shell::{WorkspaceFrame, WorkspaceRoute, close_sidebar};

#[derive(Clone)]
struct SessionScope {
    selected: Option<SessionId>,
    generation: u64,
}

struct WorkspaceState {
    projection: Projection,
    chat: ChatModel,
    partial: BTreeMap<(String, u32), Message>,
    cursor: Option<u32>,
    busy: bool,
    scope: SessionScope,
    want_catalog: bool,
    want_transcript: bool,
    notice: Option<&'static str>,
}

impl WorkspaceState {
    fn new(status: ClientStatus) -> Self {
        Self {
            projection: Projection::new(status),
            chat: ChatModel {
                status,
                sessions: Load::Idle,
                active_session: None,
                transcript: Load::Idle,
                creating: false,
                has_more_sessions: false,
                loading_more: false,
                approval_notice: false,
            },
            partial: BTreeMap::new(),
            cursor: None,
            busy: false,
            scope: SessionScope { selected: None, generation: 0 },
            want_catalog: false,
            want_transcript: false,
            notice: None,
        }
    }

    fn change_status(&mut self, status: ClientStatus) {
        let old = self.chat.status;
        self.chat.status = status;
        self.projection.apply_event(&ClientEvent::Status(status));
        if old.phase == ConnectionPhase::Connected && status.phase != ConnectionPhase::Connected {
            self.scope.generation = self.scope.generation.wrapping_add(1);
            self.chat.approval_notice = false;
            if let Load::Ready(t) = &mut self.chat.transcript {
                t.writable = false;
            }
        }
        if status.phase == ConnectionPhase::Connected && old.phase != ConnectionPhase::Connected {
            self.want_catalog = status.capabilities.list_sessions;
            self.want_transcript = self.scope.selected.is_some();
        }
    }

    fn clear_workspace(&mut self, status: ClientStatus) {
        let generation = self.scope.generation.wrapping_add(1);
        *self = Self::new(status);
        self.scope.generation = generation;
    }

    fn selection_is(&self, id: &SessionId, generation: u64) -> bool {
        self.scope.generation == generation && self.scope.selected.as_ref() == Some(id)
            && self.chat.status.phase == ConnectionPhase::Connected
    }

    fn current_transcript(&mut self) {
        if let Some(mut rendered) = self.projection.transcript().cloned() {
            rendered.messages.extend(self.partial.values().cloned());
            self.chat.transcript = Load::Ready(rendered);
        }
        self.chat.approval_notice = self.chat.status.capabilities.approvals == ApprovalAccess::NoticesOnly
            && self.projection.approval_expiries().iter().copied().any(|deadline| deadline > clock_ms());
    }

    fn consume(&mut self, event: ClientEvent) {
        if let ClientEvent::Status(status) = event {
            self.change_status(status);
            return;
        }
        match self.projection.apply_event(&event) {
            ApplyEvent::Ignored => return,
            ApplyEvent::ReloadSessionList => { self.want_catalog = true; return; }
            ApplyEvent::Applied => {}
        }
        match event {
            ClientEvent::Snapshot(_) => self.partial.clear(),
            ClientEvent::TextDelta { turn_id, part_index, text, .. } => {
                let key = (turn_id.clone(), part_index);
                if self.partial.len() < 256 || self.partial.contains_key(&key) {
                    let message = self.partial.entry(key).or_insert_with(|| Message {
                        id: format!("stream-{turn_id}-{part_index}"), role: MessageRole::Assistant,
                        text: String::new(), state: MessageState::Running,
                    });
                    if message.text.len().saturating_add(text.len()) <= 256_000 {
                        message.text.push_str(&text);
                    }
                }
            }
            ClientEvent::TurnFinished { turn_id, state, .. } => {
                for ((id, _), row) in &mut self.partial {
                    if id == &turn_id { row.state = state; }
                }
                self.want_transcript = true;
            }
            _ => {}
        }
        self.current_transcript();
    }
}

#[cfg(all(feature = "web", target_arch = "wasm32"))]
fn client_for_platform() -> Rc<dyn FrontendClient> { Rc::new(vade_frontend_core::BrowserClient::new()) }
#[cfg(not(all(feature = "web", target_arch = "wasm32")))]
fn client_for_platform() -> Rc<dyn FrontendClient> { Rc::new(vade_frontend_core::UnavailableClient::desktop()) }

#[cfg(all(feature = "web", target_arch = "wasm32"))]
fn clock_ms() -> u64 { js_sys::Date::now() as u64 }
#[cfg(not(all(feature = "web", target_arch = "wasm32")))]
fn clock_ms() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap_or_default().as_millis() as u64
}

#[cfg(all(feature = "web", target_arch = "wasm32"))]
fn new_message_id() -> Option<String> { Some(web_sys::window()?.crypto().ok()?.random_uuid()) }
#[cfg(not(all(feature = "web", target_arch = "wasm32")))]
fn new_message_id() -> Option<String> { None }

#[component]
pub fn RuntimeApp() -> Element {
    let mut route = use_signal(|| WorkspaceRoute::Chat);
    let sidebar_open = use_signal(|| false);
    let sidebar_toggle = use_signal(|| None);
    let client = use_hook(client_for_platform);
    let mut model = use_signal(|| WorkspaceState::new(client.status()));
    let drafts = use_signal(DraftBook::default);
    let code = use_signal(String::new);

    #[cfg(all(feature = "web", target_arch = "wasm32"))]
    {
        let client = client.clone();
        use_future(move || {
            let client = client.clone();
            async move {
                loop {
                    let connected = client.status().phase == ConnectionPhase::Connected;
                    gloo_timers::future::TimeoutFuture::new(if connected { 60 } else { 240 }).await;
                    let events = client.drain_events();
                    if !events.is_empty() {
                        let mut state = model.write();
                        for event in events { state.consume(event); }
                    }
                    let next = {
                        let state = model.peek();
                        if state.busy { None }
                        else if state.want_transcript && connected { Some(state.scope.selected.clone()) }
                        else if state.want_catalog && connected { Some(None) }
                        else { None }
                    };
                    if let Some(Some(id)) = next {
                        model.write().want_transcript = false;
                        open_session(model, client.clone(), id, true).await;
                    } else if let Some(None) = next {
                        model.write().want_catalog = false;
                        list_sessions(model, client.clone(), false).await;
                    }
                }
            }
        });
    }

    let current = route();
    let (chat, busy, notice) = { let state = model.read(); (state.chat.clone(), state.busy, state.notice) };
    let status = chat.status;
    let route_handler = move |target| route.set(target);
    let action_client = client.clone();
    let connect_client = client.clone();
    let remove_client = client.clone();
    let retry_client = client.clone();
    let on_chat_action = EventHandler::new(move |action| {
        let client = action_client.clone();
        match action {
            ChatAction::Connect => {
                route.set(WorkspaceRoute::Profile);
                close_sidebar(sidebar_open, sidebar_toggle);
            }
            ChatAction::RefreshSessions => { spawn(list_sessions(model, client, false)); }
            ChatAction::LoadMoreSessions => { spawn(list_sessions(model, client, true)); }
            ChatAction::SelectSession(id) => {
                close_sidebar(sidebar_open, sidebar_toggle);
                spawn(open_session(model, client, id, false));
            }
            ChatAction::ReloadTranscript(id) => { spawn(open_session(model, client, id, false)); }
            ChatAction::CreateSession => { spawn(create_session(model, client)); }
            ChatAction::Send(request) => { spawn(send_text(model, drafts, client, request)); }
        }
    });
    let sidebar_content = rsx! {
        if current == WorkspaceRoute::Chat {
            ChatSessionRail {
                status, sessions: chat.sessions.clone(), active_session: chat.active_session.clone(),
                creating: chat.creating, has_more_sessions: chat.has_more_sessions,
                loading_more: chat.loading_more, on_action: on_chat_action,
            }
        }
    };
    let chat_heading = (current == WorkspaceRoute::Chat).then(|| {
        rsx! { ChatHeaderContent { model: chat.clone() } }
    });
    rsx! {
        WorkspaceFrame {
            route: current,
            status: status_label(status).to_string(),
            connected: status.phase == ConnectionPhase::Connected,
            on_route: route_handler, sidebar_open, sidebar_toggle, sidebar_content, chat_heading,
            if current == WorkspaceRoute::Chat {
                if let Some(text) = notice {
                    p { class: "vade-inline-notice vade-frost-chip", role: "status", "{text}" }
                }
                ChatWorkspace { model: chat, drafts, on_action: on_chat_action }
            } else if current == WorkspaceRoute::Profile {
                ConnectionCard {
                    status, busy, notice, code,
                    on_pair: move |input| { spawn(pair(model, drafts, connect_client.clone(), input)); },
                    on_reconnect: move |_| { spawn(reconnect(model, retry_client.clone())); },
                    on_disconnect: move |_| { spawn(disconnect(model, drafts, remove_client.clone())); },
                }
            } else if let Some(page) = secondary_route(current) {
                SecondaryPage { route: page, external_heading: Some("vade-page-title"),
                    disconnected: status.phase == ConnectionPhase::Disconnected }
            }
        }
    }
}

fn secondary_route(route: WorkspaceRoute) -> Option<SecondaryRoute> {
    match route {
        WorkspaceRoute::Chat | WorkspaceRoute::Profile => None,
        WorkspaceRoute::Activity => Some(SecondaryRoute::Activity),
        WorkspaceRoute::Capabilities => Some(SecondaryRoute::Capabilities),
        WorkspaceRoute::Memory => Some(SecondaryRoute::Memory),
        WorkspaceRoute::Modules => Some(SecondaryRoute::Modules),
        WorkspaceRoute::Skills => Some(SecondaryRoute::Skills),
    }
}

fn status_label(status: ClientStatus) -> &'static str {
    match status.phase {
        ConnectionPhase::Unavailable => "Core 不可用",
        ConnectionPhase::Disconnected => "未连接 Core",
        ConnectionPhase::Connecting => "正在连接 Core",
        ConnectionPhase::Reconnecting => "正在重连 Core",
        ConnectionPhase::Connected if status.capabilities.submit_text => "Core 已连接",
        ConnectionPhase::Connected => "Core 已连接 · 只读",
    }
}

#[component]
fn ConnectionCard(
    status: ClientStatus,
    busy: bool,
    notice: Option<&'static str>,
    mut code: Signal<String>,
    on_pair: EventHandler<String>,
    on_reconnect: EventHandler<()>,
    on_disconnect: EventHandler<()>,
) -> Element {
    let can_pair = status.capabilities.pair_browser;
    let is_connected = status.phase == ConnectionPhase::Connected;
    // Static form directions are unnecessary; show an actual error or connection blocker.
    let connection_notice = notice.or_else(|| match status.reason {
        Some(ClientError::PairingRequired) if can_pair => None,
        Some(reason) if !is_connected => Some(error_message(reason)),
        _ => None,
    });
    rsx! {
        section { class: "vade-connection-card vade-frost-card", aria_label: "Core 连接设置",
            p { class: "vade-eyebrow", "当前设备" }
            h2 { "{status_label(status)}" }
            if let Some(text) = connection_notice {
                p { class: "vade-inline-notice vade-frost-chip", role: "status", "{text}" }
            }
            if can_pair {
                form {
                    class: "vade-connect-form",
                    onsubmit: move |event| {
                        event.prevent_default();
                        if !busy {
                            let entered = code();
                            code.set(String::new());
                            on_pair.call(entered);
                        }
                    },
                    label { r#for: "pair-code", "一次性配对码" }
                    input { id: "pair-code", class: "vade-field vade-frost-input", r#type: "password", autocomplete: "off",
                        spellcheck: "false", maxlength: 256, required: true, disabled: busy, value: "{code}",
                        oninput: move |event| code.set(event.value()),
                        onkeydown: move |event| {
                            // An IME confirmation is not permission to submit or clear the code.
                            // Keep ordinary Enter and intentional activation of the submit button.
                            if event.key() == Key::Enter && event.is_composing() {
                                event.prevent_default();
                            }
                        },
                    }
                    button { r#type: "submit", class: "vade-button vade-frost-chip", disabled: busy || code().trim().is_empty(), "配对 Core" }
                }
                if matches!(status.reason, Some(ClientError::Timeout | ClientError::CoreUnavailable)) {
                    button { class: "vade-button vade-frost-chip", r#type: "button", disabled: busy,
                        onclick: move |_| on_reconnect.call(()), "重连当前 Core" }
                }
            } else if is_connected {
                button { class: "vade-button vade-frost-chip", r#type: "button", disabled: busy,
                    onclick: move |_| on_disconnect.call(()), "断开 Core" }
            }
        }
    }
}

fn error_message(error: ClientError) -> &'static str {
    match error {
        ClientError::SameOriginRequired => "需要从 Core 自己的同源 HTTPS 页面打开 Vade。",
        ClientError::NativeTransportUnavailable => "Rust 桌面版的原生 Core 连接尚未接入。它不会借用浏览器会话。",
        ClientError::PairingRejected | ClientError::PairingExpired => "配对码无效或已过期，请在 Core 获取新的配对码。",
        ClientError::PairingRequired | ClientError::PairingChanged => "当前配对已失效，请重新配对。",
        ClientError::BrowserCookieUnavailable => "浏览器未提供已授权的 Cookie。请核对 Core 的 HTTPS 来源。",
        ClientError::RevocationUnconfirmed => "没有确认服务端撤销，请在 Core 管理端检查是否仍已配对。",
        ClientError::Timeout | ClientError::OutcomeUnknown => "Core 未确认操作结果，请先核对会话，避免重复发送。",
        ClientError::PermissionDenied | ClientError::ReadOnlySession => "Core 未授予这项操作的权限。",
        ClientError::Busy => "Core 正在处理另一项操作。",
        ClientError::InvalidArgument => "请核对输入后再试。",
        _ => "未能完成 Core 操作，请核对连接状态。",
    }
}

fn start(mut model: Signal<WorkspaceState>) -> bool {
    let mut state = model.write();
    if state.busy { return false; }
    state.busy = true;
    state.notice = None;
    true
}

async fn pair(mut model: Signal<WorkspaceState>, mut drafts: Signal<DraftBook>, client: Rc<dyn FrontendClient>, input: String) {
    if !model.peek().chat.status.capabilities.pair_browser { return; }
    let entered = match BrowserPairingCode::new(input) {
        Ok(value) => value,
        Err(error) => { model.write().notice = Some(error_message(error)); return; }
    };
    if !start(model) { return; }
    let result = client.pair_browser(entered).await;
    let mut state = model.write();
    match result {
        Ok(status) => {
            // A newly authorized browser context is never allowed to inherit drafts or cached records.
            drafts.write().clear();
            state.clear_workspace(status);
            state.want_catalog = status.capabilities.list_sessions;
        }
        Err(error) => { state.notice = Some(error_message(error)); state.change_status(client.status()); }
    }
    state.busy = false;
}

async fn reconnect(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>) {
    if !start(model) { return; }
    let result = client.reconnect_browser().await;
    let mut state = model.write();
    match result {
        Ok(status) => state.change_status(status),
        Err(error) => { state.change_status(client.status()); state.notice = Some(error_message(error)); }
    }
    state.busy = false;
}

async fn disconnect(mut model: Signal<WorkspaceState>, mut drafts: Signal<DraftBook>, client: Rc<dyn FrontendClient>) {
    if !start(model) { return; }
    let result = client.disconnect().await;
    let mut state = model.write();
    drafts.write().clear();
    state.clear_workspace(client.status());
    if let Err(error) = result { state.notice = Some(error_message(error)); }
}

async fn list_sessions(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>, more: bool) {
    if !model.peek().chat.status.capabilities.list_sessions || !start(model) { return; }
    let cursor = if more { model.peek().cursor } else { None };
    if more && cursor.is_none() { model.write().busy = false; return; }
    let prior = {
        let mut state = model.write();
        state.want_catalog = false;
        let before = state.chat.sessions.clone();
        if more { state.chat.loading_more = true; }
        else if !matches!(before, Load::Ready(_)) { state.chat.sessions = Load::Loading; }
        before
    };
    let result = client.list_sessions(SessionQuery { archived: None, cursor }).await;
    let mut state = model.write();
    state.busy = false;
    state.chat.loading_more = false;
    if client.status().phase != ConnectionPhase::Connected { return; }
    match result {
        Ok(page) => {
            let mut all = if more { match prior { Load::Ready(items) => items, _ => Vec::new() } } else { Vec::new() };
            for row in page.sessions {
                if !all.iter().any(|old| old.id == row.id) { all.push(row); }
            }
            state.cursor = page.next_cursor;
            state.chat.has_more_sessions = page.next_cursor.is_some();
            state.chat.sessions = Load::Ready(all);
        }
        Err(error) => {
            state.chat.sessions = if more { prior } else { Load::Failed };
            state.notice = Some(error_message(error));
        }
    }
}

async fn open_session(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>, id: SessionId, refresh: bool) {
    if !model.peek().chat.status.capabilities.list_sessions || !start(model) { return; }
    let (ticket, generation) = {
        let mut state = model.write();
        state.want_transcript = false;
        state.scope.generation = state.scope.generation.wrapping_add(1);
        state.scope.selected = Some(id.clone());
        state.chat.active_session = Some(id.clone());
        if !refresh { state.chat.transcript = Load::Loading; }
        state.chat.approval_notice = false;
        state.partial.clear();
        let ticket = state.projection.begin_attach(id.clone());
        (ticket, state.scope.generation)
    };
    let result = client.open_session(id.clone()).await;
    let mut state = model.write();
    state.busy = false;
    let status = client.status();
    state.change_status(status);
    if !state.selection_is(&id, generation) { return; }
    match result {
        Ok(data) if state.projection.commit_attach(&ticket, data.clone()) == ApplyEvent::Applied => state.current_transcript(),
        Ok(_) => state.chat.transcript = Load::Failed,
        Err(error) => { state.chat.transcript = Load::Failed; state.notice = Some(error_message(error)); }
    }
}

async fn create_session(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>) {
    let status = model.peek().chat.status;
    if status.transport != TransportKind::SameOriginBrowser || !status.capabilities.list_sessions || !start(model) { return; }
    model.write().chat.creating = true;
    let result = client.create_session().await;
    {
        let mut state = model.write();
        state.busy = false;
        state.chat.creating = false;
        if let Err(error) = &result { state.notice = Some(error_message(*error)); }
    }
    if let Ok(created) = result {
        model.write().want_catalog = true;
        open_session(model, client, created.session_id, false).await;
    }
}

async fn send_text(mut model: Signal<WorkspaceState>, mut drafts: Signal<DraftBook>, client: Rc<dyn FrontendClient>, request: ChatSubmission) {
    let authorized = {
        let state = model.peek();
        state.scope.selected.as_ref() == Some(&request.session_id) && state.projection.can_submit()
            && !state.chat.approval_notice && client.status().capabilities.submit_text
    };
    if !authorized || !start(model) {
        drafts.write().settle(&request, SendOutcome::Rejected);
        return;
    }
    let Some(client_id) = new_message_id() else {
        model.write().busy = false;
        drafts.write().settle(&request, SendOutcome::Rejected);
        return;
    };
    let result = match Submission::new(request.session_id.clone(), client_id, request.text.clone()) {
        Ok(submission) => client.submit_text(submission).await,
        Err(error) => Err(error),
    };
    let mut state = model.write();
    state.busy = false;
    match result {
        Ok(_) => {
            drafts.write().settle(&request, SendOutcome::Accepted);
            if state.scope.selected.as_ref() == Some(&request.session_id) {
                state.notice = Some("Core 已确认接收，等待返回消息。");
            }
        }
        Err(error) => {
            let uncertain = matches!(error, ClientError::OutcomeUnknown | ClientError::Timeout | ClientError::CoreUnavailable | ClientError::ProtocolMismatch);
            drafts.write().settle(&request, if uncertain { SendOutcome::Unconfirmed } else { SendOutcome::Rejected });
            state.notice = Some(error_message(error));
        }
    }
}
