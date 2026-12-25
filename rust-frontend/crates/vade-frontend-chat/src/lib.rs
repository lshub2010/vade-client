//! Vade's shared Dioxus conversation workspace. Contains no transport, platform bridge or fixture.
#![forbid(unsafe_code)]

mod state;
mod stored_image;
pub use stored_image::StoredImageReader;
mod session_tools;
pub use session_tools::SessionRailTools;
use session_tools::{SearchResults, SessionManagement};

use dioxus::{events::MountedData, prelude::*};
use std::rc::Rc;
use vade_frontend_core::{
    ApprovalAccess, ClientStatus, ConnectionPhase, Message, MessageRole, MessageState, TranscriptPart,
    SessionId, SessionSummary, TransportKind,
};

pub use state::{
    ChatAction, ChatModel, ChatSubmission, DraftBook, Load, MAX_MESSAGE_CHARACTERS, SendOutcome,
    SendPhase,
};

const CHAT_STYLE: Asset = asset!("/assets/workspace-chat.css");

/// The session list lives inside the shell’s single navigation surface.
#[component]
pub fn ChatSessionRail(
    status: ClientStatus,
    sessions: Load<Vec<SessionSummary>>,
    active_session: Option<SessionId>,
    creating: bool,
    has_more_sessions: bool,
    loading_more: bool,
    on_action: EventHandler<ChatAction>,
    #[props(default)] tools: SessionRailTools,
    #[props(default)] extra: Option<Element>,
) -> Element {
    let mut filter = use_signal(String::new);
    let search = filter();
    let list_can_refresh = status.phase == ConnectionPhase::Connected && status.capabilities.list_sessions;
    let create_enabled = list_can_refresh && status.transport == TransportKind::SameOriginBrowser && !creating;
    let side_create_label = if creating { "正在新建…" } else { "新建" };
    let query = search.trim().to_lowercase();
    let visible: Vec<_> = if let Load::Ready(rows) = &sessions {
        rows.iter().filter(|row| {
            query.is_empty() || row.title.as_deref().filter(|title| !title.trim().is_empty())
                .unwrap_or("未命名会话").to_lowercase().contains(&query)
        }).cloned().collect()
    } else { Vec::new() };
    let from_core = tools.search.as_ref().filter(|(key, _)| key == search.trim()).cloned();
    let active = match &sessions {
        Load::Ready(rows) => rows.iter().find(|row| active_session.as_ref() == Some(&row.id)).cloned(),
        _ => None,
    };
    let show_filter = tools.enabled || matches!(&sessions, Load::Ready(rows) if !rows.is_empty());
    let can_search = tools.enabled && !tools.busy && !search.trim().is_empty();
    rsx! {
        document::Stylesheet { href: CHAT_STYLE }
        section { class: "chat-rail", aria_labelledby: "chat-session-list-title",
            div { class: "chat-rail-head",
                h2 { id: "chat-session-list-title", "会话列表" }
                if create_enabled || creating {
                    button { class: "chat-button chat-rail-action vade-frost-chip", r#type: "button",
                        aria_label: "{side_create_label}", title: "{side_create_label}",
                        disabled: !create_enabled, onclick: move |_| on_action.call(ChatAction::CreateSession),
                        ChatIcon { path_data: "M12 5v14M5 12h14" }
                    }
                }
            }
            if show_filter {
                div { class: "chat-session-search-row",
                    div { class: "chat-session-filter vade-field-shell vade-field-search",
                        label { class: "vade-field-name", r#for: "chat-session-filter",
                            "data-empty": search.is_empty().to_string(), "筛选已加载的会话"
                        }
                        input { id: "chat-session-filter", class: "vade-field vade-frost-input", r#type: "search",
                            maxlength: "200", autocomplete: "off", value: "{search}",
                            oninput: move |event| filter.set(event.value()),
                            onkeydown: move |event| {
                                if event.key() == Key::Enter && !event.is_composing() && can_search {
                                    event.prevent_default();
                                    on_action.call(ChatAction::SearchSessions { query: filter(), more: false });
                                }
                            },
                        }
                    }
                    if tools.enabled {
                        button { class: "chat-button chat-rail-action vade-frost-chip", r#type: "button",
                            aria_label: "搜索 Core", title: "搜索 Core", disabled: !can_search,
                            onclick: move |_| on_action.call(ChatAction::SearchSessions { query: filter(), more: false }),
                            ChatIcon { path_data: "M10.5 17.5a7 7 0 1 1 0-14 7 7 0 0 1 0 14ZM16 16l4.4 4.4" }
                        }
                    }
                }
            }
            div { class: "chat-session-scroll",
                if let Some((query, result)) = from_core.clone() {
                    SearchResults { query, result, busy: tools.busy, on_action }
                } else {
                match &sessions {
                    Load::Ready(sessions) if sessions.is_empty() => rsx! {
                        p { class: "chat-rail-hint", "还没有会话。" }
                    },
                    Load::Ready(_) if visible.is_empty() => rsx! {
                        p { class: "chat-rail-hint", role: "status", "已加载的会话里没有匹配项。" }
                    },
                    Load::Ready(_) => rsx! {
                        ul { class: "chat-session-list",
                            for session in visible {
                                SessionItem {
                                    key: "{session.id}",
                                    session: session.clone(),
                                    active: active_session.as_ref() == Some(&session.id),
                                    can_change: list_can_refresh,
                                    on_action,
                                }
                            }
                        }
                    },
                    Load::Loading => rsx! {
                        p { class: "chat-rail-hint", role: "status", "正在加载会话…" }
                    },
                    Load::Failed => rsx! {
                        p { class: "chat-rail-hint", role: "status", "未能加载会话。" }
                    },
                    Load::Idle => rsx! {
                        p { class: "chat-rail-hint",
                            if list_can_refresh { "会话列表尚未加载。" }
                            else { "连接 Core 后查看会话。" }
                        }
                    },
                }
                }
            }
            if from_core.is_none() && has_more_sessions && matches!(sessions, Load::Ready(_)) {
                button { class: "chat-button chat-rail-footer vade-frost-chip", r#type: "button",
                    disabled: loading_more || !list_can_refresh,
                    onclick: move |_| on_action.call(ChatAction::LoadMoreSessions),
                    if loading_more { "正在加载…" } else { "加载更多会话" }
                }
            } else if from_core.is_none() && list_can_refresh && !matches!(sessions, Load::Loading) {
                button { class: "chat-button chat-rail-footer vade-frost-chip", r#type: "button",
                    onclick: move |_| on_action.call(ChatAction::RefreshSessions), "刷新列表"
                }
            }
            if tools.enabled {
                SessionManagement {
                    archived: tools.archived, active, can_edit: tools.can_edit, groups: tools.groups,
                    groups_need_review: tools.groups_need_review,
                    busy: tools.busy, on_action,
                }
            }
            if let Some(extra) = extra { {extra} }
        }
    }
}

/// Title and real connection state for the host’s single responsive toolbar.
#[component]
pub fn ChatHeaderContent(model: ChatModel, #[props(default)] matched_title: Option<String>) -> Element {
    let current_label = session_title(&model).or(matched_title.as_deref())
        .unwrap_or(if model.active_session.is_some() { "未命名会话" } else { "对话" });
    let connection_label = phase_label(model.status);
    let connection_kind = phase_style(model.status.phase);
    let active = model.active_session.as_ref().and_then(|session| model.transcript_for(session));
    let closed = active.is_some_and(|transcript| transcript.closed);
    let read_only = model.status.phase == ConnectionPhase::Connected
        && active.is_some_and(|transcript| !transcript.closed && !transcript.writable);
    rsx! {
        div { class: "vade-header-title",
            h1 { id: "chat-title", title: "{current_label}", "{current_label}" }
            if closed {
                p { class: "vade-eyebrow", "已关闭 · 只读" }
            } else if read_only {
                p { class: "vade-eyebrow", "只读会话" }
            }
        }
        div { class: "vade-status vade-frost-chip", "data-phase": "{connection_kind}", role: "status", title: "{connection_label}",
            span { class: "vade-status-dot", aria_hidden: "true" }
            span { class: "vade-status-label", "{connection_label}" }
        }
    }
}

#[component]
pub fn ChatWorkspace(
    model: ChatModel,
    drafts: Signal<DraftBook>,
    #[props(default)] stop: Option<vade_frontend_core::StopTarget>,
    #[props(default)] stop_busy: bool,
    #[props(default)] stored_image_reader: Option<StoredImageReader>,
    #[props(default)] approval_summary: vade_frontend_core::ApprovalNoticeSummary,
    on_action: EventHandler<ChatAction>,
) -> Element {
    let list_can_refresh = model.can_list();
    let create_enabled = list_can_refresh && model.status.transport == TransportKind::SameOriginBrowser && !model.creating;
    let transcript_busy = matches!(model.transcript, Load::Loading);
    let active_transcript = model
        .active_session
        .as_ref()
        .and_then(|session| model.transcript_for(session));
    let context_kind = if active_transcript.is_some() { "transcript" } else { "message" };

    rsx! {
        document::Stylesheet { href: CHAT_STYLE }
        section { class: "chat-workspace", aria_label: "会话工作区",
            div { class: "chat-main",
                div { class: "chat-context", "data-context": "{context_kind}", aria_busy: transcript_busy.to_string(),
                    aria_labelledby: "chat-title",
                    if let Some(session_id) = &model.active_session {
                        if let Some(transcript) = active_transcript {
                            TranscriptPane {
                                key: "{session_id}",
                                messages: transcript.messages.clone(),
                                closed: transcript.closed,
                                stored_image_reader: stored_image_reader.clone(),
                                approval_notice: model.approval_notice
                                    && model.status.phase == ConnectionPhase::Connected
                                    && model.status.capabilities.approvals == ApprovalAccess::NoticesOnly,
                                approval_summary: if model.status.phase == ConnectionPhase::Connected
                                    && model.status.capabilities.approvals == ApprovalAccess::NoticesOnly
                                    && !transcript.closed { approval_summary } else { Default::default() },
                            }
                        } else if matches!(model.transcript, Load::Failed) {
                            EmptyPane {
                                title: "无法打开会话", state: "error",
                                detail: "可重新读取这个会话。",
                                action_label: list_can_refresh.then_some("重新读取"),
                                on_action: {
                                    let session_id = session_id.clone();
                                    move |_| on_action.call(ChatAction::ReloadTranscript(session_id.clone()))
                                },
                            }
                        } else if transcript_busy {
                            EmptyPane { title: "正在读取会话…", detail: "准备好后会显示消息。", state: "loading", loading: true }
                        } else {
                            EmptyPane { title: "会话内容尚未读取", detail: "连接后可以读取消息。", state: "idle",
                                action_label: list_can_refresh.then_some("读取会话"),
                                on_action: {
                                    let session_id = session_id.clone();
                                    move |_| on_action.call(ChatAction::ReloadTranscript(session_id.clone()))
                                },
                            }
                        }
                    } else {
                        match model.status.phase {
                            ConnectionPhase::Connected => rsx! {
                                EmptyPane { title: "开始一段对话", detail: "在侧栏选择一个会话，或新建会话。", state: "welcome",
                                    action_label: create_enabled.then_some("新建会话"),
                                    on_action: move |_| on_action.call(ChatAction::CreateSession),
                                }
                            },
                            ConnectionPhase::Connecting => rsx! {
                                EmptyPane { title: "正在连接 Core…", detail: "连接确认后才可以打开会话。", state: "loading", loading: true }
                            },
                            ConnectionPhase::Reconnecting => rsx! {
                                EmptyPane { title: "正在恢复连接…", detail: "恢复前不会发送任何消息。", state: "loading", loading: true }
                            },
                            ConnectionPhase::Disconnected => rsx! {
                                EmptyPane { title: "连接后开始", detail: "连接 Vade Core，即可打开会话和发送消息。", state: "disconnected",
                                    action_label: model.status.capabilities.pair_browser.then_some("连接 Core"),
                                    on_action: move |_| on_action.call(ChatAction::Connect),
                                }
                            },
                            ConnectionPhase::Unavailable => rsx! {
                                EmptyPane { title: "当前环境无法连接 Core", state: "unavailable",
                                    detail: "请从受信任的 Vade Core 入口打开工作区。连接后才会显示会话。",
                                }
                            },
                        }
                    }
                }

                if let Some(session_id) = &model.active_session {
                    Composer {
                        key: "{session_id}",
                        session_id: session_id.clone(),
                        stop: stop.clone().filter(|target| target.session_id()==session_id && model.can_send(session_id)),
                        stop_busy,
                        writable: model.can_send(session_id),
                        can_reload: list_can_refresh && !transcript_busy,
                        blocked_reason: composer_blocked_reason(&model, session_id),
                        drafts,
                        on_action,
                    }
                }
            }
        }
    }
}

fn session_title(model: &ChatModel) -> Option<&str> {
    let active = model.active_session.as_ref()?;
    if let Load::Ready(sessions) = &model.sessions {
        sessions.iter()
            .find(|session| &session.id == active)
            .and_then(|session| session.title.as_deref())
            .filter(|title| !title.trim().is_empty())
    } else {
        None
    }
}

fn phase_label(status: ClientStatus) -> &'static str {
    match status.phase {
        ConnectionPhase::Connected => "已连接 Core",
        ConnectionPhase::Connecting => "连接中",
        ConnectionPhase::Reconnecting => "重连中",
        ConnectionPhase::Disconnected => "未连接",
        ConnectionPhase::Unavailable => "Core 不可用",
    }
}

fn phase_style(phase: ConnectionPhase) -> &'static str {
    match phase {
        ConnectionPhase::Connected => "connected",
        ConnectionPhase::Connecting | ConnectionPhase::Reconnecting => "pending",
        ConnectionPhase::Disconnected | ConnectionPhase::Unavailable => "inactive",
    }
}

fn composer_blocked_reason(model: &ChatModel, session: &SessionId) -> Option<&'static str> {
    if model.status.phase != ConnectionPhase::Connected {
        return Some("连接 Core 后才可发送。");
    }
    if model.approval_notice {
        return Some("等待 Core 处理确认后才能发送。");
    }
    if let Some(transcript) = model.transcript_for(session) {
        if transcript.closed {
            return Some("此会话已关闭，只能查看。");
        }
        if !transcript.writable || !model.status.capabilities.submit_text {
            return Some("此会话当前只读。");
        }
        return None;
    }
    Some("等会话读取完毕后再发送。")
}

#[component]
fn SessionItem(
    session: SessionSummary,
    active: bool,
    can_change: bool,
    on_action: EventHandler<ChatAction>,
) -> Element {
    let title = session
        .title
        .as_deref()
        .filter(|title| !title.trim().is_empty())
        .unwrap_or("未命名会话");
    let suffix = if session.closed { "已关闭" } else if session.archived { "已归档" } else { "" };
    let aria_current = if active { "true" } else { "false" };
    let unread = if session.unread > 99 { "99+".to_owned() } else { session.unread.to_string() };
    rsx! {
        li {
            button { class: "chat-session-item vade-frost-chip", r#type: "button",
                aria_current,
                disabled: !can_change && !active,
                title: "{title}",
                onclick: move |_| {
                    if !active && can_change {
                        on_action.call(ChatAction::SelectSession(session.id.clone()));
                    }
                },
                span { class: "chat-session-title", "{title}" }
                if !suffix.is_empty() {
                    span { class: "chat-session-detail", "{suffix}" }
                }
                if session.unread > 0 {
                    span { class: "chat-unread vade-frost-chip", aria_label: "{unread} 条未读消息", "{unread}" }
                }
            }
        }
    }
}

#[component]
fn EmptyPane(
    title: &'static str,
    detail: &'static str,
    #[props(default)] action_label: Option<&'static str>,
    #[props(default)] on_action: EventHandler<MouseEvent>,
    #[props(default)] loading: bool,
    #[props(default)] state: &'static str,
) -> Element {
    rsx! {
        div { class: "chat-empty", "data-state": "{state}",
            div { class: "chat-empty-mark vade-frost-chip", aria_hidden: "true",
                svg { view_box: "0 0 24 24", width: "25", height: "25", fill: "none",
                    path { d: "M5 5h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2h-8l-5 4v-4H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2zM7 10h10M7 13h6",
                        stroke: "currentColor", stroke_width: "1.5", stroke_linecap: "round", stroke_linejoin: "round",
                    }
                }
            }
            div { class: "chat-empty-copy", role: if loading { "status" } else { "group" },
                h2 { "{title}" }
                p { "{detail}" }
            }
            if let Some(action_label) = action_label {
                button { class: "chat-button chat-primary vade-frost-chip", r#type: "button", onclick: on_action,
                    "{action_label}"
                }
            }
        }
    }
}

#[component]
fn TranscriptPane(
    messages: Vec<Message>,
    closed: bool,
    approval_notice: bool,
    approval_summary: vade_frontend_core::ApprovalNoticeSummary,
    stored_image_reader: Option<StoredImageReader>,
) -> Element {
    let mut last_marker: Signal<Option<Rc<MountedData>>> = use_signal(|| None);
    let show_jump = messages.len() > 3;
    let empty_detail = if closed { "这个会话已关闭。" } else { "会话已打开，发出的消息会显示在这里。" };
    rsx! {
        div { class: "chat-transcript-wrap",
            if !closed && (approval_notice || approval_summary != vade_frontend_core::ApprovalNoticeSummary::default()) {
                div { class: "chat-notice vade-frost-card", role: "status",
                    if approval_summary.pending > 0 {
                        strong { "{approval_summary.pending} 项等待审批" }
                        p { "请在已授权的设备上处理，网页只显示状态。" }
                    } else if approval_notice && approval_summary.deadline_passed_without_result == 0 {
                        strong { "需要确认" }
                        p { "请在已授权的设备上处理，网页只显示状态。" }
                    }
                    if approval_summary.deadline_passed_without_result > 0 {
                        p { "{approval_summary.deadline_passed_without_result} 项已到显示期限，尚未收到 Core 的结果。" }
                    }
                    if approval_summary.ended_observed > 0 {
                        p { "本次打开会话后收到至少 {approval_summary.ended_observed} 条结束通知。" }
                    }
                }
            }
            div { class: "chat-transcript", tabindex: "0", role: "region", aria_label: "消息记录",
                if messages.is_empty() {
                    EmptyPane { title: "还没有消息", state: "empty",
                        detail: empty_detail,
                    }
                } else {
                    ol { class: "chat-message-list",
                        for message in messages {
                            MessageRow { key: "{message.id}", message, stored_image_reader: stored_image_reader.clone() }
                        }
                    }
                    div { aria_hidden: "true", onmounted: move |element| last_marker.set(Some(element.data())) }
                }
            }
            if show_jump {
                div { class: "chat-transcript-tools",
                    button { class: "chat-button chat-jump vade-frost-chip", r#type: "button",
                        aria_label: "跳到最新", title: "跳到最新",
                        onclick: move |_| async move {
                            let marker = last_marker.read().clone();
                            if let Some(marker) = marker {
                                let _ = marker.scroll_to(ScrollBehavior::Instant).await;
                            }
                        },
                        ChatIcon { path_data: "M12 5v13m-6-6 6 6 6-6M5 21h14" }
                    }
                }
            }
        }
    }
}

#[component]
fn MessageRow(message: Message, stored_image_reader: Option<StoredImageReader>) -> Element {
    let (role, role_kind, mark) = match message.role {
        MessageRole::User => ("你", "user", "你"),
        MessageRole::Assistant => ("Vade", "assistant", "V"),
        MessageRole::System => ("系统", "system", "·"),
    };
    let (status, state_kind) = match message.state {
        MessageState::Queued => (Some("已排队"), "queued"),
        MessageState::Running => (Some("进行中"), "running"),
        MessageState::Completed => (None, "completed"),
        MessageState::Failed => (Some("失败"), "failed"),
        MessageState::Interrupted => (Some("已中断"), "interrupted"),
        MessageState::Cancelled => (Some("已取消"), "cancelled"),
    };
    let replying = message.role == MessageRole::Assistant && message.state == MessageState::Running;
    let show_text = !message.text.is_empty();
    rsx! {
        li { class: "chat-message-row", "data-role": "{role_kind}", "data-state": "{state_kind}",
            article { class: "chat-message",
                span { class: "chat-author-mark vade-frost-chip", aria_hidden: "true", "{mark}" }
                div { class: "chat-message-content",
                    header { class: "chat-message-heading",
                        strong { "{role}" }
                        if replying {
                            span { class: "chat-message-state chat-stream-label", role: "status",
                                span { class: "chat-stream-dot", aria_hidden: "true" }
                                "正在回复"
                            }
                        } else if let Some(status) = status {
                            span { class: "chat-message-state", "{status}" }
                        }
                    }
                    if !message.display_parts.is_empty() {
                        for part in message.display_parts {
                            match part {
                                TranscriptPart::Text(text) => rsx! {
                                    p { class: if role_kind == "user" { "chat-message-text vade-frost-chip" } else { "chat-message-text" }, "{text}" }
                                },
                                TranscriptPart::StoredImage(attachment, target) => rsx! {
                                    div { class: "chat-attachment vade-frost-card", role: "group", aria_label: "图片附件",
                                        strong { class: "chat-attachment-name", "{attachment.name}" }
                                        span { class: "chat-attachment-meta", "{attachment.kind.label()} · {attachment.size_label()}" }
                                        if let Some(reader) = stored_image_reader.clone() {
                                            stored_image::StoredImageControls { target, reader }
                                        }
                                    }
                                },
                                TranscriptPart::Attachment(attachment) => rsx! {
                                    div { class: "chat-attachment vade-frost-card", role: "group", aria_label: "附件",
                                        strong { class: "chat-attachment-name", "{attachment.name}" }
                                        span { class: "chat-attachment-meta", "{attachment.kind.label()} · {attachment.size_label()}" }
                                    }
                                },
                            }
                        }
                    } else if show_text {
                        p { class: if role_kind == "user" { "chat-message-text vade-frost-chip" } else { "chat-message-text" },
                            "{message.text}"
                        }
                    }
                }
            }
        }
    }
}

#[component]
fn ChatIcon(path_data: &'static str) -> Element {
    rsx! {
        span { class: "vade-control-icon", aria_hidden: "true",
            svg { width: "20", height: "20", view_box: "0 0 24 24", fill: "none",
                path { d: path_data, stroke: "currentColor", stroke_width: "1.7",
                    stroke_linecap: "round", stroke_linejoin: "round",
                }
            }
        }
    }
}

#[component]
fn Composer(
    session_id: SessionId,
    #[props(default)] stop: Option<vade_frontend_core::StopTarget>,
    #[props(default)] stop_busy: bool,
    writable: bool,
    can_reload: bool,
    blocked_reason: Option<&'static str>,
    mut drafts: Signal<DraftBook>,
    on_action: EventHandler<ChatAction>,
) -> Element {
    let mut expanded = use_signal(|| false);
    let is_expanded = expanded();
    let (text, phase, can_submit) = {
        let book = drafts.read();
        (book.text(&session_id).to_owned(), book.phase(&session_id), book.can_submit(&session_id))
    };
    let count = text.chars().count();
    let limit_exceeded = count > MAX_MESSAGE_CHARACTERS;
    let empty = text.is_empty();
    let show_expand = is_expanded || !empty;
    let expand_label = if is_expanded { "收起消息编辑区" } else { "展开消息编辑区" };
    let expand_icon = if is_expanded { "M4 8h16M4 16h16m-8-6-3 3m3-3 3 3" } else { "M4 5h16M4 19h16m-8-3-3-3m3 3 3-3" };
    let message_description = if limit_exceeded && blocked_reason.is_some() {
        Some("chat-message-error chat-message-blocked")
    } else if limit_exceeded {
        Some("chat-message-error")
    } else {
        blocked_reason.map(|_| "chat-message-blocked")
    };
    let edit_id = session_id.clone();
    let reload_id = session_id.clone();
    let unlock_id = session_id.clone();
    let send_enabled = writable && can_submit;
    let send_label = if phase == SendPhase::Sending { "发送中…" } else { "发送" };
    let send_icon_path = if phase == SendPhase::Sending { "M5 12h2m4 0h2m4 0h2" } else { "M12 19V5m-6 6 6-6 6 6" };
    let status = match phase {
        SendPhase::Idle => "",
        SendPhase::Sending => "正在发送…",
        SendPhase::Accepted => "Core 已接收消息。",
        SendPhase::Rejected => "消息未被接收。草稿已保留。",
        SendPhase::Unconfirmed => "未收到发送确认，消息可能已送达。请先刷新会话核对。",
    };

    rsx! {
        div { class: "chat-composer-area",
            div { class: "chat-composer vade-field vade-frost-input",
                "data-writable": writable.to_string(), "data-expanded": is_expanded.to_string(),
                "data-invalid": limit_exceeded.to_string(),
                div { class: "chat-editor vade-field-shell", title: blocked_reason,
                    label { class: "vade-field-name", r#for: "chat-message-input",
                        "data-empty": empty.to_string(), "消息"
                    }
                    // Keep the native textarea for newline, clipboard, selection and IME behavior.
                    // Changing its displayed height never changes the draft or the element.
                    textarea { id: "chat-message-input", class: "chat-input",
                        aria_describedby: message_description,
                        aria_invalid: limit_exceeded.to_string(), rows: "1",
                        value: "{text}", readonly: !writable,
                        oninput: move |event| {
                            if writable {
                                drafts.write().edit(&edit_id, event.value());
                            }
                        },
                    }
                }
                div { class: "chat-composer-actions",
                    if show_expand {
                        button { class: "chat-button chat-expand vade-frost-chip", r#type: "button",
                            aria_label: "{expand_label}", title: "{expand_label}",
                            aria_controls: "chat-message-input", aria_expanded: is_expanded.to_string(),
                            onclick: move |_| expanded.set(!is_expanded),
                            ChatIcon { path_data: expand_icon }
                        }
                    }
                    if let Some(target) = stop {
                        button { class: "chat-button chat-stop vade-frost-chip", r#type: "button",
                            aria_label: "停止生成", title: "停止生成", disabled: stop_busy,
                            onclick: move |_| on_action.call(ChatAction::Stop(target.clone())),
                            ChatIcon { path_data: "M8 8h8v8H8z" }
                        }
                    }
                    button { class: "chat-button chat-primary chat-send vade-frost-chip", r#type: "button",
                        aria_label: "{send_label}", title: "{send_label}",
                        disabled: !send_enabled,
                        onclick: move |_| {
                            if !writable {
                                return;
                            }
                            let item = drafts.write().begin(&session_id);
                            if let Some(item) = item {
                                expanded.set(false);
                                on_action.call(ChatAction::Send(item));
                            }
                        },
                        ChatIcon { path_data: send_icon_path }
                    }
                }
            }
            if let Some(reason) = blocked_reason {
                span { id: "chat-message-blocked", class: "vade-visually-hidden", "{reason}" }
            }
            if limit_exceeded {
                p { id: "chat-message-error", class: "chat-message-error", role: "alert",
                    "消息超过 32,000 字符，请缩短后再发送。"
                    span { class: "chat-count", " {count} / 32,000" }
                }
            }
            p {
                class: if status.is_empty() || phase == SendPhase::Accepted { "chat-delivery vade-visually-hidden" } else { "chat-delivery" },
                "data-state": if phase == SendPhase::Unconfirmed { "unconfirmed" } else { "normal" },
                role: "status", "{status}"
            }
            if phase == SendPhase::Unconfirmed {
                div { class: "chat-delivery-actions",
                    button { class: "chat-button chat-secondary vade-frost-chip", r#type: "button",
                        disabled: !can_reload,
                        onclick: move |_| on_action.call(ChatAction::ReloadTranscript(reload_id.clone())),
                        "刷新会话"
                    }
                    button { class: "chat-button chat-secondary vade-frost-chip", r#type: "button",
                        disabled: !writable,
                        onclick: move |_| drafts.write().acknowledge_unconfirmed(&unlock_id),
                        "我已核对，允许重发"
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod render_tests {
    use super::*;
    use vade_frontend_core::{Capabilities, ClientError, TransportKind, Transcript};

    #[component]
    fn RenderFixture(
        model: ChatModel,
        #[props(default)] approval_summary: vade_frontend_core::ApprovalNoticeSummary,
    ) -> Element {
        let drafts = use_signal(DraftBook::default);
        rsx! { ChatHeaderContent { model: model.clone() } ChatWorkspace { model, drafts, approval_summary, on_action: move |_| () } }
    }

    fn render(model: ChatModel) -> String {
        dioxus_ssr::render_element(rsx! { RenderFixture { model } })
    }

    fn connected_model() -> ChatModel {
        let mut model = ChatModel::new(ClientStatus {
            phase: ConnectionPhase::Connected,
            transport: TransportKind::SameOriginBrowser,
            capabilities: Capabilities {
                list_sessions: true,
                submit_text: true,
                pair_browser: true,
                approvals: ApprovalAccess::NoticesOnly,
            },
            reason: None,
        });
        let session_id = SessionId::new("fixture_session").unwrap();
        model.active_session = Some(session_id.clone());
        model.transcript = Load::Ready(Transcript {
            session_id,
            messages: vec![Message {
                id: "fixture_message".into(),
                role: MessageRole::Assistant,
                text: "<sample data-demo=yes>".into(),
                state: MessageState::Completed,
                display_parts: Vec::new(),
            }],
            closed: false,
            writable: true,
            cursor: 0,
        });
        model
    }

    #[component]
    fn RenderRailFixture(model: ChatModel, id: SessionId, sessions: Load<Vec<SessionSummary>>) -> Element {
        rsx! {
            ChatSessionRail {
                status: model.status, sessions, active_session: Some(id), creating: false,
                has_more_sessions: true, loading_more: false, on_action: move |_| (),
            }
        }
    }

    #[test]
    fn session_list_is_a_named_mountable_region_with_semantic_selection() {
        let model = connected_model();
        let id = model.active_session.clone().unwrap();
        let sessions = Load::Ready(vec![SessionSummary {
            id: id.clone(), title: Some("审阅清单".into()), updated_at_ms: 0,
            archived: false, pinned: false, unread: 2, closed: false, group_id: None,
        }]);
        let rail = dioxus_ssr::render_element(rsx! {
            RenderRailFixture { model: model.clone(), id, sessions }
        });
        assert!(rail.contains("aria-labelledby=\"chat-session-list-title\""));
        assert!(rail.contains("for=\"chat-session-filter\""));
        assert!(rail.contains("筛选已加载的会话"));
        assert!(rail.contains("type=\"search\""));
        assert!(!rail.contains("placeholder="));
        assert!(rail.contains("aria-current=\"true\""));
        assert!(rail.contains("审阅清单"));
        assert!(rail.contains("加载更多会话"));
        assert!(!rail.contains("<aside"));
        assert!(!render(model).contains("chat-session-list-title"));
    }

    #[test]
    fn disconnected_surface_has_no_composer_and_no_simulated_messages() {
        let model = ChatModel::new(ClientStatus::unavailable(ClientError::SameOriginRequired));
        let html = render(model);
        assert!(html.contains("当前环境无法连接 Core"));
        assert!(!html.contains("<textarea"));
        assert!(!html.contains("<article"));
    }

    #[test]
    fn transcript_content_is_escaped_and_no_form_can_capture_enter() {
        let html = render(connected_model());
        assert!(html.contains("&#60;sample data-demo=yes&#62;"));
        assert!(!html.contains("<sample data-demo=yes>"));
        assert!(html.contains("<textarea"));
        assert!(html.contains("type=\"button\""));
        assert!(!html.contains("<form"));
        assert!(!html.contains("type=\"submit\""));
    }

    #[component]
    fn RenderDraft(text: String, writable: bool) -> Element {
        let session_id = SessionId::new("draft_fixture").unwrap();
        let drafts = use_signal(|| {
            let mut book = DraftBook::default();
            book.edit(&session_id, text);
            book
        });
        rsx! {
            Composer { session_id, writable, can_reload: true,
                blocked_reason: (!writable).then_some("此会话当前只读。"),
                drafts, on_action: move |_| (),
            }
        }
    }

    #[test]
    fn at_rest_composer_is_one_named_row_without_instructions() {
        let html = render(connected_model());
        assert!(html.contains("for=\"chat-message-input\""));
        assert!(html.contains("rows=\"1\""));
        assert!(html.contains("data-expanded=\"false\""));
        assert!(!html.contains("placeholder=") && !html.contains("Enter 换行"));
        assert!(!html.contains("chat-expand") && !html.contains("chat-message-error"));
    }

    #[test]
    fn multiline_drafts_keep_their_text_and_offer_explicit_expansion() {
        let text = "第一行 示例\n第二行 续稿".to_owned();
        let html = dioxus_ssr::render_element(rsx! { RenderDraft { text: text.clone(), writable: true } });
        assert!(html.contains(&text));
        assert!(html.contains("aria-label=\"展开消息编辑区\""));
        assert!(html.contains("aria-controls=\"chat-message-input\""));
        assert!(html.contains("data-expanded=\"false\""));
        assert!(!html.contains("<form"));
    }

    #[test]
    fn actual_limit_and_permission_reasons_remain_named() {
        let text = "字".repeat(MAX_MESSAGE_CHARACTERS + 1);
        let html = dioxus_ssr::render_element(rsx! { RenderDraft { text, writable: false } });
        assert!(html.contains("aria-invalid=\"true\"") && html.contains("readonly"));
        assert!(html.contains("aria-describedby=\"chat-message-error chat-message-blocked\""));
        assert!(html.contains("消息超过 32,000 字符，请缩短后再发送。"));
        assert!(html.contains("此会话当前只读。"));
    }

    #[test]
    fn approval_notice_is_limited_to_verified_connected_notice_capability() {
        let mut model = connected_model();
        model.approval_notice = true;
        let html = render(model.clone());
        assert!(html.contains("需要确认"));
        assert!(!html.contains(">批准<"));
        model.status.capabilities.approvals = ApprovalAccess::Unavailable;
        assert!(!render(model).contains("需要确认"));
    }

    #[test]
    fn approval_summary_never_labels_local_expiry_as_a_verdict() {
        let model = connected_model();
        let approval_summary = vade_frontend_core::ApprovalNoticeSummary {
            pending: 2, deadline_passed_without_result: 1, ended_observed: 1,
        };
        let html = dioxus_ssr::render_element(rsx! { RenderFixture { model, approval_summary } });
        assert!(html.contains("2 项等待审批") && html.contains("尚未收到 Core 的结果"));
        assert!(html.contains("1 条结束通知"));
        for text in ["已批准", "已拒绝", ">批准<", ">拒绝<"] { assert!(!html.contains(text)); }
    }

    #[test]
    fn only_running_assistant_messages_show_reply_feedback() {
        let completed = connected_model();
        assert!(!render(completed.clone()).contains("正在回复"));
        let mut running = completed;
        if let Load::Ready(transcript) = &mut running.transcript {
            transcript.messages[0].state = MessageState::Running;
            transcript.messages.push(Message {
                id: "reader_message".into(),
                role: MessageRole::User,
                text: "示例草稿".into(),
                state: MessageState::Completed,
                display_parts: Vec::new(),
            });
        }
        let html = render(running);
        assert_eq!(html.matches("正在回复").count(), 1);
        assert!(html.contains("data-role=\"assistant\""));
        assert!(html.contains("data-role=\"user\""));
        assert!(html.contains("chat-stream-label"));
    }

    #[test]
    fn attachment_history_is_ordered_literal_text_and_never_a_fetch_target() {
        use vade_frontend_core::{AttachmentKind, AttachmentMetadata};
        let mut model = connected_model();
        if let Load::Ready(transcript) = &mut model.transcript {
            transcript.messages[0].display_parts = vec![
                TranscriptPart::Text("第一段".into()),
                TranscriptPart::Attachment(AttachmentMetadata { kind: AttachmentKind::Image,
                    name: "<img onerror=alert(1)>.png".into(), size: 1536 }),
                TranscriptPart::Text("第二段".into()),
            ];
        }
        let html = render(model);
        let card = html.find("class=\"chat-attachment vade-frost-card\"").unwrap();
        assert!(html.find("第一段").unwrap() < card && card < html.find("第二段").unwrap());
        let decoded = html.replace("&#60;", "<").replace("&#62;", ">").replace("&lt;", "<").replace("&gt;", ">");
        assert!(decoded.contains("<img onerror=alert(1)>.png"));
        assert!(html.contains("图片 · 1.5 KiB"));
        assert!(!html.contains("<img "));
        assert!(!html.contains("src="));
        assert!(!html.contains("download="));
        assert!(!html.contains("https://"));
    }

    #[test]
    fn selected_session_distinguishes_loading_error_empty_and_closed() {
        let mut model = connected_model();
        let loaded = model.transcript.clone();
        model.transcript = Load::Loading;
        let loading = render(model.clone());
        assert!(loading.contains("data-state=\"loading\""));
        assert!(loading.contains("正在读取会话"));
        assert!(loading.contains("readonly"));
        assert!(!loading.contains("data-demo=yes"));
        model.transcript = Load::Failed;
        let error = render(model.clone());
        assert!(error.contains("data-state=\"error\""));
        assert!(error.contains("重新读取"));
        assert!(!error.contains("正在读取会话"));
        model.transcript = loaded;
        if let Load::Ready(transcript) = &mut model.transcript {
            transcript.closed = true;
            transcript.writable = false;
            transcript.messages.clear();
        }
        let empty = render(model);
        assert!(empty.contains("data-state=\"empty\""));
        assert!(empty.contains("已关闭 · 只读"));
        assert!(empty.contains("readonly"));
        assert!(empty.contains("chat-send"));
    }

    #[test]
    fn transcript_from_other_session_never_renders() {
        let mut model = connected_model();
        model.active_session = Some(SessionId::new("different_fixture_session").unwrap());
        let html = render(model);
        assert!(!html.contains("data-demo=yes"));
        assert!(html.contains("会话内容尚未读取"));
        assert!(html.contains("readonly"));
    }
}
