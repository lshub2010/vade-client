use std::{collections::BTreeMap, rc::Rc};

use dioxus::prelude::*;
use vade_frontend_chat::{ChatAction, ChatHeaderContent, ChatModel, ChatSessionRail, ChatSubmission, SessionRailTools, ChatWorkspace, DraftBook, Load, SendOutcome};
use vade_frontend_core::{
    ApplyEvent, ApprovalAccess, BrowserPairingCode, ClientError, ClientEvent, ClientStatus,
    ConnectionPhase, FrontendClient, Message, MessageRole, MessageState, Projection, SessionId,
    SearchRequest, SessionEdit, SessionGroup, SessionGroupEdit, SessionQuery, SessionSearchPage, SessionCloseTarget, QueuedCancelTarget, StopTarget, Submission, TransportKind,
};
use vade_frontend_pages::SecondaryRoute;

use crate::read_pages::{LiveSecondaryPage, ReadClient};
use crate::model_views::{ModelViewClient, ModelsAndUsage};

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
    authority_epoch: u64,
    archived_view: bool,
    session_groups: Load<Vec<SessionGroup>>,
    groups_need_review: bool,
    session_search: Option<(String, Load<SessionSearchPage>)>,
    matched_title: Option<String>,
    busy: bool,
    scope: SessionScope,
    want_catalog: bool,
    want_transcript: bool,
    notice: Option<&'static str>,
    stop_requested: Option<StopTarget>,
    queue_requested: Option<QueuedCancelTarget>,
    close_review: Option<SessionId>,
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
            authority_epoch: 0,
            archived_view: false,
            session_groups: Load::Idle,
            groups_need_review: false,
            session_search: None,
            matched_title: None,
            busy: false,
            scope: SessionScope { selected: None, generation: 0 },
            want_catalog: false,
            want_transcript: false,
            notice: None,
            stop_requested: None,
            queue_requested: None,
            close_review: None,
        }
    }

    fn change_status(&mut self, status: ClientStatus) {
        let old = self.chat.status;
        if status.reason == Some(ClientError::PairingChanged) && old.phase == ConnectionPhase::Connected {
            // A rotated browser identity must not retain visible old-scope session/search data.
            self.clear_workspace(status);
            return;
        }
        self.chat.status = status;
        self.projection.apply_event(&ClientEvent::Status(status));
        if (old.phase == ConnectionPhase::Connected) != (status.phase == ConnectionPhase::Connected) {
            self.authority_epoch = self.authority_epoch.wrapping_add(1);
            self.session_groups = Load::Idle;
            self.groups_need_review = false;
            self.session_search = None;
            if status.phase != ConnectionPhase::Connected {
                self.busy = false;
                self.chat.loading_more = false;
            }
        }
        if old.phase == ConnectionPhase::Connected && status.phase != ConnectionPhase::Connected {
            self.scope.generation = self.scope.generation.wrapping_add(1);
            self.chat.approval_notice = false;
            self.stop_requested = None;
            self.queue_requested = None;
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
        let epoch = self.authority_epoch.wrapping_add(1);
        *self = Self::new(status);
        self.scope.generation = generation;
        self.authority_epoch = epoch;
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
                        text: String::new(), state: MessageState::Running, display_parts: Vec::new(),
                    });
                    if message.text.len().saturating_add(text.len()) <= 256_000 {
                        message.text.push_str(&text);
                    }
                }
            }
            ClientEvent::TurnFinished { session_id, turn_id, state, .. } => {
                if self.queue_requested.as_ref().is_some_and(|requested|
                    requested.session_id() == &session_id && requested.turn_id() == turn_id)
                {
                    self.queue_requested = None;
                    self.notice = Some(if state == MessageState::Cancelled { "已取消该排队项。" }
                        else { "该回合已离开队列，未取消其它回合。" });
                }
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
    let appearance = crate::appearance::use_appearance();
    let mut route = use_signal(|| WorkspaceRoute::Chat);
    let sidebar_open = use_signal(|| false);
    let sidebar_toggle = use_signal(|| None);
    let client = use_hook(client_for_platform);
    let mut model = use_signal(|| WorkspaceState::new(client.status()));
    let drafts = use_signal(DraftBook::default);
    #[allow(unused_mut)]
    let mut approval_clock = use_signal(clock_ms);
    #[cfg(target_arch = "wasm32")]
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
                    let now = clock_ms();
                    let previous = *approval_clock.peek();
                    let deadline_changed = model.peek().projection.approval_expiries()
                        .iter().any(|&deadline| previous < deadline && deadline <= now);
                    if deadline_changed { approval_clock.set(now); }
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
    let (chat, busy, notice, authority_epoch, matched_title, rail_tools) = {
        let state = model.read();
        let rail_tools = SessionRailTools {
            enabled: state.chat.can_list() && client.has_session_tools(),
            busy: state.busy,
            archived: state.archived_view,
            can_edit: state.chat.active_session.as_ref().is_some_and(|id| state.chat.can_send(id)),
            groups: state.session_groups.clone(),
            groups_need_review: state.groups_need_review,
            search: state.session_search.clone(),
        };
        (state.chat.clone(), state.busy, state.notice, state.authority_epoch, state.matched_title.clone(), rail_tools)
    };
    let _approval_clock_tick = approval_clock();
    let approval_summary = model.peek().projection.approval_summary(clock_ms());
    let status = chat.status;
    let route_handler = move |target| route.set(target);
    let action_client = client.clone();
    #[cfg(target_arch = "wasm32")]
    let connection_panel = {
        let connect_client = client.clone();
        let remove_client = client.clone();
        let retry_client = client.clone();
        rsx! {
            ConnectionCard {
                status, busy, notice, code,
                on_pair: move |input| { spawn(pair(model, drafts, connect_client.clone(), input)); },
                on_reconnect: move |_| { spawn(reconnect(model, retry_client.clone())); },
                on_disconnect: move |_| { spawn(disconnect(model, drafts, remove_client.clone())); },
            }
        }
    };
    #[cfg(not(target_arch = "wasm32"))]
    let connection_panel = rsx! { crate::desktop_connection::DesktopConnectionCard {} };
    let registry_panel = (status.phase == ConnectionPhase::Connected).then(|| {
        let session_generation = model.peek().scope.generation;
        let selected = chat.active_session.clone();
        let can_edit_model = !busy && status.transport == TransportKind::SameOriginBrowser
            && selected.as_ref().is_some_and(|id| chat.can_send(id));
        rsx! { ModelsAndUsage {
            key: "{authority_epoch}/{session_generation}",
            client: ModelViewClient::new(client.clone()),
            session: selected, generation: session_generation, connected: true, can_edit: can_edit_model,
        } }
    });
    let visible_stop = {
        let state = model.read();
        state.projection.stop_target().filter(|target| !state.chat.approval_notice
            && state.stop_requested.as_ref()!=Some(target)).cloned()
    };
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
                if !model.peek().busy { model.write().matched_title = None; }
                close_sidebar(sidebar_open, sidebar_toggle);
                spawn(open_session(model, client, id, false));
            }
            ChatAction::SelectSearchHit(hit) => {
                let valid = {
                    let state = model.peek();
                    !state.busy && matches!(&state.session_search, Some((_, Load::Ready(page)))
                        if page.hits.contains(&hit))
                };
                if valid {
                    model.write().matched_title = hit.title.filter(|v| !v.trim().is_empty());
                    close_sidebar(sidebar_open, sidebar_toggle);
                    spawn(open_session(model, client, hit.id, false));
                }
            }
            ChatAction::SearchSessions { query, more } => { spawn(search_sessions(model, client, query, more)); }
            ChatAction::ReadSessionGroups => { spawn(read_session_groups(model, client)); }
            ChatAction::ArchivedView(archived) => { spawn(switch_archived(model, client, archived)); }
            ChatAction::EditSession(id, edit) => { spawn(edit_session(model, client, id, edit)); }
            ChatAction::EditSessionGroup(id, edit) => {
                if route() == WorkspaceRoute::Chat { spawn(edit_session_group(model, client, id, edit)); }
            }
            ChatAction::ReloadTranscript(id) => { spawn(open_session(model, client, id, false)); }
            ChatAction::CreateSession => { spawn(create_session(model, client)); }
            ChatAction::Send(request) => { spawn(send_text(model, drafts, client, request)); }
            ChatAction::Stop(target) => {
                if route()==WorkspaceRoute::Chat { spawn(stop_current_generation(model, client, target)); }
            }
        }
    });
    let (queued_rows, queue_generation) = {
        let state = model.read();
        (state.projection.queued_turns().to_vec(), state.scope.generation)
    };
    let queue_writable = status.transport == TransportKind::SameOriginBrowser && !chat.approval_notice
        && chat.active_session.as_ref().is_some_and(|id| chat.can_send(id));
    let cancel_client = client.clone();
    let close_client = client.clone();
    let review_client = client.clone();
    let close_id = chat.active_session.clone();
    let close_review = close_id.as_ref().is_some_and(|id| model.peek().close_review.as_ref() == Some(id));
    let close_closed = close_id.as_ref().is_some_and(|id| matches!(&chat.transcript, Load::Ready(t)
        if &t.session_id == id && t.closed));
    let close_offer = close_id.as_ref().filter(|id| !close_review && !chat.approval_notice
        && chat.status.transport == TransportKind::SameOriginBrowser && chat.can_send(id))
        .and_then(|id| client.session_close_target(id));
    let close_panel = rsx! {
        crate::session_close::SessionClose {
            key: "session-close-{authority_epoch}-{queue_generation}",
            offer: close_offer, drafts, busy, closed: close_closed, needs_review: close_review,
            on_close: move |target| if route()==WorkspaceRoute::Chat {
                spawn(close_current_session(model, drafts, close_client.clone(), target));
            },
            on_review: move |_| if route()==WorkspaceRoute::Chat {
                if let Some(id) = close_id.clone() { spawn(open_session(model, review_client.clone(), id, false)); }
            }
        }
    };
    let queue_panel = rsx! {
        crate::queued_turns::QueuedTurns {
            key: "queue-{authority_epoch}-{queue_generation}",
            rows: queued_rows, busy, can_write: queue_writable,
            on_cancel: move |target| {
                if route()==WorkspaceRoute::Chat { spawn(cancel_queued_turn(model, cancel_client.clone(), target)); }
            }
        }
    };
    let sidebar_extra = rsx! {
        {close_panel}
        {queue_panel}
        if let Some(panel) = registry_panel { {panel} }
    };
    let sidebar_content = rsx! {
        if current == WorkspaceRoute::Chat {
            ChatSessionRail {
                key: "session-rail-{authority_epoch}", tools: rail_tools, extra: Some(sidebar_extra),
                status, sessions: chat.sessions.clone(), active_session: chat.active_session.clone(),
                creating: chat.creating, has_more_sessions: chat.has_more_sessions,
                loading_more: chat.loading_more, on_action: on_chat_action,
            }
        }
    };
    let chat_heading = (current == WorkspaceRoute::Chat).then(|| {
        rsx! { ChatHeaderContent { model: chat.clone(), matched_title } }
    });
    rsx! {
        crate::appearance::AppearanceHost { appearance }
        WorkspaceFrame {
            route: current,
            status: status_label(status).to_string(),
            connected: status.phase == ConnectionPhase::Connected,
            on_route: route_handler, sidebar_open, sidebar_toggle, sidebar_content, chat_heading,
            if current == WorkspaceRoute::Chat {
                if let Some(text) = notice {
                    p { class: "vade-inline-notice vade-frost-chip", role: "status", "{text}" }
                }
                ChatWorkspace { model: chat, drafts, stop: visible_stop, stop_busy: busy,
                    stored_image_reader: (status.phase == ConnectionPhase::Connected
                        && status.transport == TransportKind::SameOriginBrowser)
                        .then(|| vade_frontend_chat::StoredImageReader::new(client.clone())),
                    approval_summary, on_action: on_chat_action }
            } else if current == WorkspaceRoute::Profile {
                {connection_panel}
                crate::appearance::AppearanceCard { appearance }
            } else if let Some(page) = secondary_route(current) {
                LiveSecondaryPage { key: "{page:?}-{authority_epoch}", route: page, status,
                    client: ReadClient(client.clone()) }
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
    let (archived, epoch) = { let state = model.peek(); (state.archived_view, state.authority_epoch) };
    let result = client.list_sessions(SessionQuery { archived: Some(archived), cursor }).await;
    let mut state = model.write();
    if state.authority_epoch != epoch { return; }
    state.busy = false;
    state.chat.loading_more = false;
    if state.archived_view != archived || client.status().phase != ConnectionPhase::Connected { return; }
    match result {
        Ok(page) => {
            let mut all = if more { match prior { Load::Ready(items) => items, _ => Vec::new() } } else { Vec::new() };
            for row in page.sessions {
                if !all.iter().any(|old| old.id == row.id) { all.push(row); }
            }
            state.cursor = page.next_cursor;
            state.chat.has_more_sessions = page.next_cursor.is_some();
            if let Some(row) = all.iter().find(|row| state.chat.active_session.as_ref() == Some(&row.id)) {
                state.matched_title = row.title.clone();
            }
            state.chat.sessions = Load::Ready(all);
        }
        Err(error) => {
            state.chat.sessions = if more { prior } else { Load::Failed };
            state.notice = Some(error_message(error));
        }
    }
}

async fn switch_archived(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>, archived: bool) {
    {
        let mut state = model.write();
        if state.busy || !state.chat.can_list() || state.archived_view == archived {
            return;
        }
        state.archived_view = archived;
        state.cursor = None;
        state.chat.has_more_sessions = false;
        state.chat.sessions = Load::Idle;
        state.session_search = None;
    }
    list_sessions(model, client, false).await;
}

async fn read_session_groups(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>) {
    if !client.has_session_tools() || !start(model) { return; }
    let epoch = model.peek().authority_epoch;
    if !matches!(model.peek().session_groups, Load::Ready(_)) {
        model.write().session_groups = Load::Loading;
    }
    let result = client.session_groups().await;
    let mut state = model.write();
    if state.authority_epoch != epoch { return; }
    state.busy = false;
    if client.status().phase != ConnectionPhase::Connected { return; }
    match result {
        Ok(rows) => {
            state.session_groups = Load::Ready(rows);
            state.groups_need_review = false;
        }
        Err(_) if matches!(state.session_groups, Load::Ready(_)) => {
            // Keep the controls and draft in place; do not accept old catalog rows as a fresh read.
            state.groups_need_review = true;
            state.notice = Some("未能刷新分组，请重试刷新。");
        }
        Err(_) => state.session_groups = Load::Failed,
    }
}

async fn search_sessions(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>, query: String, more: bool) {
    if !client.has_session_tools() { return; }
    let query = query.trim();
    let previous = if more {
        match model.peek().session_search.as_ref() {
            Some((key, Load::Ready(results))) if key == query && results.next_offset.is_some() => Some(results.clone()),
            _ => return,
        }
    } else { None };
    let offset = previous.as_ref().and_then(|results| results.next_offset).unwrap_or(0);
    let Ok(request) = SearchRequest::new(query, offset) else { return; };
    if !start(model) { return; }
    let epoch = model.peek().authority_epoch;
    if !more { model.write().session_search = Some((query.to_owned(), Load::Loading)); }
    let result = client.search_sessions(request).await;
    let mut state = model.write();
    if state.authority_epoch != epoch { return; }
    state.busy = false;
    if client.status().phase != ConnectionPhase::Connected { return; }
    let load = match result {
        Ok(mut page) => {
            if let Some(before) = previous {
                let mut hits = before.hits;
                for hit in page.hits {
                    if !hits.iter().any(|old| old.id == hit.id) { hits.push(hit); }
                }
                page.hits = hits;
            }
            Load::Ready(page)
        }
        Err(error) => {
            if let Some(before) = previous {
                state.notice = Some(error_message(error));
                Load::Ready(before)
            } else { Load::Failed }
        }
    };
    state.session_search = Some((query.to_owned(), load));
}

async fn edit_session(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>, id: SessionId, edit: SessionEdit) {
    let authorized = {
        let state = model.peek();
        state.chat.can_send(&id) && state.projection.can_submit()
            && state.scope.selected.as_ref() == Some(&id)
            && client.has_session_tools()
    };
    if !authorized || !start(model) { return; }
    let epoch = model.peek().authority_epoch;
    let generation = model.peek().scope.generation;
    let result = client.edit_session(id.clone(), edit).await;
    let mut state = model.write();
    if state.authority_epoch != epoch { return; }
    state.busy = false;
    if !state.selection_is(&id, generation) || client.status().phase != ConnectionPhase::Connected { return; }
    match result {
        Ok(()) => {
            // Discard old remote search rows; the next real list reply, not an optimistic value,
            // reflects a rename, reordered pin, moved group, or archived row.
            state.session_search = None;
            state.want_catalog = true;
            state.notice = Some("Core 已确认修改会话。");
        }
        Err(ClientError::OutcomeUnknown | ClientError::Timeout | ClientError::CoreUnavailable) => {
            state.notice = Some("未确认修改结果。请先刷新会话列表核对。");
        }
        Err(error) => state.notice = Some(error_message(error)),
    }
}

async fn edit_session_group(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>, id: SessionId, edit: SessionGroupEdit) {
    let authorized = {
        let state = model.peek();
        !state.groups_need_review && state.chat.can_send(&id) && state.projection.can_submit()
            && state.scope.selected.as_ref() == Some(&id) && client.has_session_tools()
            && matches!(&state.session_groups, Load::Ready(rows) if edit.can_apply_to(rows))
    };
    if !authorized || !start(model) { return; }
    let (epoch, generation) = { let state = model.peek(); (state.authority_epoch, state.scope.generation) };
    let is_create = matches!(edit, SessionGroupEdit::Create(_));
    let result = client.edit_session_group(id.clone(), edit).await;
    let mut state = model.write();
    if state.authority_epoch != epoch { return; }
    state.busy = false;
    if !state.selection_is(&id, generation) || client.status().phase != ConnectionPhase::Connected { return; }
    match result {
        Ok(rows) => {
            state.session_groups = Load::Ready(rows);
            state.notice = Some(if is_create { "Core 已确认新建分组。" } else { "Core 已确认分组名称。" });
        }
        Err(ClientError::OutcomeUnknown | ClientError::Timeout | ClientError::CoreUnavailable) => {
            state.groups_need_review = true;
            state.notice = Some("还不能确认分组修改。请先刷新分组核对，不要重复提交。");
        }
        Err(ClientError::NotFound) => {
            state.groups_need_review = true;
            state.notice = Some("当前分组列表已经变化，请先刷新分组。");
        }
        Err(error) => state.notice = Some(error_message(error)),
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
        state.stop_requested = None;
        state.queue_requested = None;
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
        Ok(data) if state.projection.commit_attach(&ticket, data.clone()) == ApplyEvent::Applied => {
            if !refresh && state.close_review.as_ref() == Some(&id) { state.close_review = None; }
            state.current_transcript();
        }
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
        model.write().matched_title = None;
        open_session(model, client, created.session_id, false).await;
    }
}

async fn close_current_session(
    mut model: Signal<WorkspaceState>, drafts: Signal<DraftBook>, client: Rc<dyn FrontendClient>, target: SessionCloseTarget,
) {
    let id = target.session_id().clone();
    let authorized = {
        let state = model.peek();
        state.scope.selected.as_ref() == Some(&id) && state.close_review.as_ref() != Some(&id)
            && !state.chat.approval_notice && state.projection.can_submit() && state.chat.can_send(&id)
            && crate::session_close::empty_confirmable_draft(&drafts.peek(), &id)
            && client.session_close_target(&id).as_ref() == Some(&target)
    };
    if !authorized || !start(model) { return; }
    let (epoch,generation) = { let state = model.peek(); (state.authority_epoch,state.scope.generation) };
    let result = client.close_session(target).await;
    let mut state = model.write();
    if state.authority_epoch != epoch { return; }
    state.busy = false;
    if !state.selection_is(&id, generation) { return; }
    match result {
        Ok(transcript) if transcript.session_id == id && transcript.closed && !transcript.writable => {
            state.consume(ClientEvent::Snapshot(transcript));
            state.want_catalog = true;
            state.close_review = None;
            state.notice = Some("会话已结束，历史仍可查看。");
        }
        Err(ClientError::Busy) => {
            state.notice = Some("Core 正在处理另一项操作，未发出结束请求。");
        }
        Err(ClientError::InvalidArgument) => {
            state.close_review = Some(id);
            state.notice = Some("Core 拒绝结束会话，可能仍有回合未完成。请先刷新核对。");
        }
        _ => {
            state.close_review = Some(id);
            state.notice = Some("还不能确认会话是否已结束。请先刷新核对，不要重复提交。");
        }
    }
}

async fn cancel_queued_turn(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>, target: QueuedCancelTarget) {
    let authorized = {
        let state = model.peek();
        state.scope.selected.as_ref()==Some(target.session_id()) && !state.chat.approval_notice
            && state.projection.can_cancel(&target) && state.queue_requested.as_ref()!=Some(&target)
    };
    if !authorized || !start(model) { return; }
    let (epoch,generation) = {
        let mut state = model.write();
        state.queue_requested = Some(target.clone());
        (state.authority_epoch,state.scope.generation)
    };
    let result = client.cancel_queued_turn(target.clone()).await;
    let mut state = model.write();
    if state.authority_epoch!=epoch || !state.selection_is(target.session_id(),generation) { return; }
    state.busy=false;
    if state.queue_requested.as_ref()!=Some(&target) { return; } // already has the matching stream outcome
    if result != Err(ClientError::Busy) {
        state.projection.suppress_queue_cancel(&target);
    }
    state.notice = Some(match result {
        Ok(()) => "Core 已接受取消请求，等待队列更新。",
        Err(ClientError::Busy) => {
            state.queue_requested = None;
            "Core 正在处理另一项操作，未发出取消请求。"
        }
        Err(ClientError::NotFound | ClientError::InvalidArgument) => "该排队项已变化，未取消其它回合。",
        Err(ClientError::OutcomeUnknown | ClientError::CoreUnavailable | ClientError::Timeout) =>
            "未收到取消确认，请先刷新会话核对。",
        Err(err) => error_message(err),
    });
}

async fn stop_current_generation(mut model: Signal<WorkspaceState>, client: Rc<dyn FrontendClient>, target: StopTarget) {
    let authorized = {
        let state = model.peek();
        state.scope.selected.as_ref()==Some(target.session_id()) && !state.chat.approval_notice
            && state.projection.stop_target()==Some(&target) && state.stop_requested.as_ref()!=Some(&target)
    };
    if !authorized || !start(model) { return; }
    let (epoch,generation) = {
        let mut state = model.write();
        state.stop_requested=Some(target.clone());
        (state.authority_epoch,state.scope.generation)
    };
    let result = client.stop_generation(target.clone()).await;
    let mut state = model.write();
    if state.authority_epoch!=epoch || !state.selection_is(target.session_id(),generation) { return; }
    state.busy=false;
    state.notice = Some(match result {
        Ok(()) => "Core 已接受停止请求，等待会话更新。",
        Err(ClientError::Busy) => {
            state.stop_requested=None;
            "Core 正在处理另一项操作，未发送停止请求。"
        }
        Err(ClientError::NotFound) => "这次生成已经变化，未停止其它回复。",
        Err(ClientError::OutcomeUnknown | ClientError::CoreUnavailable | ClientError::Timeout) =>
            "未收到停止确认，请先刷新会话核对。",
        Err(err) => error_message(err),
    });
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
