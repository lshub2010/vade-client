use dioxus::prelude::*;
use vade_frontend_core::{SessionEdit, SessionGroup, SessionGroupId, SessionSearchHit, SessionSearchPage,
    SessionSummary, SessionTitle};
use crate::{ChatAction, Load};

#[derive(Clone, PartialEq, Eq)]
pub struct SessionRailTools {
    pub enabled: bool,
    pub busy: bool,
    pub archived: bool,
    pub can_edit: bool,
    pub groups: Load<Vec<SessionGroup>>,
    pub search: Option<(String, Load<SessionSearchPage>)>,
}

impl Default for SessionRailTools {
    fn default() -> Self {
        Self { enabled: false, busy: false, archived: false, can_edit: false, groups: Load::Idle, search: None }
    }
}

#[component]
pub(crate) fn SearchResults(
    query: String,
    result: Load<SessionSearchPage>,
    busy: bool,
    on_action: EventHandler<ChatAction>,
) -> Element {
    rsx! {
        match result {
            Load::Loading => rsx! { p { role: "status", class: "chat-rail-hint", "正在搜索 Core…" } },
            Load::Failed => rsx! {
                p { role: "status", class: "chat-rail-hint", "未能从 Core 读取搜索结果。" }
                button { class: "chat-button chat-rail-footer vade-frost-chip", r#type: "button", disabled: busy,
                    onclick: move |_| on_action.call(ChatAction::SearchSessions { query: query.clone(), more: false }),
                    "重试搜索"
                }
            },
            Load::Ready(result) if result.hits.is_empty() => rsx! {
                p { role: "status", class: "chat-rail-hint", "Core 没有返回匹配会话。" }
            },
            Load::Ready(result) => rsx! {
                p { role: "status", class: "chat-rail-hint", "Core 搜索 · {result.total} 条" }
                ul { class: "chat-session-list",
                    for hit in result.hits {
                        HitRow { key: "{hit.id}", hit, busy, on_action }
                    }
                }
                if result.next_offset.is_some() {
                    button { class: "chat-button chat-rail-footer vade-frost-chip", r#type: "button", disabled: busy,
                        onclick: move |_| on_action.call(ChatAction::SearchSessions { query: query.clone(), more: true }),
                        "更多搜索结果"
                    }
                }
            },
            Load::Idle => rsx! {},
        }
    }
}

#[component]
fn HitRow(hit: SessionSearchHit, busy: bool, on_action: EventHandler<ChatAction>) -> Element {
    let title = hit.title.as_deref().filter(|title| !title.trim().is_empty()).unwrap_or("未命名会话");
    rsx! {
        li {
            button { class: "chat-session-item chat-search-hit vade-frost-chip", r#type: "button", disabled: busy,
                title: "{title}", onclick: {
                    let hit = hit.clone();
                    move |_| on_action.call(ChatAction::SelectSearchHit(hit.clone()))
                },
                span { class: "chat-session-title", "{title}" }
                if hit.archived { span { class: "chat-session-detail", "已归档" } }
                if let Some(snippet) = hit.snippet.as_ref() { span { class: "chat-search-snippet", "{snippet}" } }
            }
        }
    }
}

#[component]
pub(crate) fn SessionManagement(
    archived: bool,
    active: Option<SessionSummary>,
    can_edit: bool,
    groups: Load<Vec<SessionGroup>>,
    busy: bool,
    on_action: EventHandler<ChatAction>,
) -> Element {
    rsx! {
        details { class: "chat-session-tools vade-frost-card",
            summary { "会话管理" }
            nav { class: "chat-session-scopes", aria_label: "会话范围",
                button { class: "chat-button vade-frost-chip", r#type: "button", aria_pressed: (!archived).to_string(),
                    disabled: busy || !archived, onclick: move |_| on_action.call(ChatAction::ArchivedView(false)), "未归档"
                }
                button { class: "chat-button vade-frost-chip", r#type: "button", aria_pressed: archived.to_string(),
                    disabled: busy || archived, onclick: move |_| on_action.call(ChatAction::ArchivedView(true)), "已归档"
                }
            }
            if can_edit && let Some(active) = active {
                EditRow { key: "{active.id}", active, groups, busy, on_action }
            }
        }
    }
}

#[component]
fn EditRow(active: SessionSummary, groups: Load<Vec<SessionGroup>>, busy: bool, on_action: EventHandler<ChatAction>) -> Element {
    let mut title = use_signal(|| active.title.clone().unwrap_or_default());
    let title_now = title();
    let can_rename = SessionTitle::from_text(&title_now).is_ok_and(|value| Some(value.as_str()) != active.title.as_deref());
    let rename_id = active.id.clone();
    let pinned = active.pinned;
    let pinned_id = active.id.clone();
    let archived = active.archived;
    let archived_id = active.id.clone();
    rsx! {
        div { class: "chat-session-edit",
            label { r#for: "chat-session-rename", "会话名称" }
            input { id: "chat-session-rename", class: "vade-field vade-frost-input", r#type: "text",
                maxlength: "200", disabled: busy, value: "{title_now}", oninput: move |event| title.set(event.value())
            }
            button { class: "chat-button vade-frost-chip", r#type: "button", disabled: busy || !can_rename,
                onclick: move |_| if let Ok(value) = SessionTitle::from_text(&title()) {
                    on_action.call(ChatAction::EditSession(rename_id.clone(), SessionEdit::Rename(value)));
                },
                "重命名"
            }
            div { class: "chat-session-edit-actions",
                button { class: "chat-button vade-frost-chip", r#type: "button", disabled: busy,
                    onclick: move |_| on_action.call(ChatAction::EditSession(pinned_id.clone(), SessionEdit::Pin(!pinned))),
                    if pinned { "取消置顶" } else { "置顶" }
                }
                button { class: "chat-button vade-frost-chip", r#type: "button", disabled: busy,
                    onclick: move |_| on_action.call(ChatAction::EditSession(archived_id.clone(), SessionEdit::Archive(!archived))),
                    if archived { "取消归档" } else { "归档" }
                }
            }
            match groups {
                Load::Ready(rows) => rsx! { GroupPicker { active, rows, busy, on_action } },
                Load::Loading => rsx! { p { class: "chat-rail-hint", role: "status", "正在读取分组…" } },
                Load::Failed => rsx! {
                    p { class: "chat-rail-hint", role: "status", "未能从 Core 读取分组。" }
                    button { class: "chat-button vade-frost-chip", r#type: "button", disabled: busy,
                        onclick: move |_| on_action.call(ChatAction::ReadSessionGroups), "重试读取分组" }
                },
                Load::Idle => rsx! {
                    button { class: "chat-button vade-frost-chip", r#type: "button", disabled: busy,
                        onclick: move |_| on_action.call(ChatAction::ReadSessionGroups), "读取分组" }
                },
            }
        }
    }
}

#[component]
fn GroupPicker(active: SessionSummary, rows: Vec<SessionGroup>, busy: bool, on_action: EventHandler<ChatAction>) -> Element {
    let current = active.group_id.as_ref().map(SessionGroupId::as_str).unwrap_or("");
    let mut choice = use_signal(|| current.to_owned());
    let chosen = choice();
    let can_move = current != chosen && (chosen.is_empty() || rows.iter().any(|row| row.id.as_str() == chosen));
    let session_id = active.id.clone();
    let unknown = !current.is_empty() && !rows.iter().any(|row| row.id.as_str() == current);
    rsx! {
        label { r#for: "chat-session-group", "会话分组" }
        select { id: "chat-session-group", class: "vade-field vade-frost-input",
            value: "{chosen}", disabled: busy, onchange: move |event| choice.set(event.value()),
            option { value: "", "未分组" }
            if unknown { option { value: "{current}", disabled: true, "现有分组未在列表中" } }
            for row in rows {
                option { key: "{row.id.as_str()}", value: "{row.id.as_str()}", "{row.name}" }
            }
        }
        button { class: "chat-button vade-frost-chip", r#type: "button", disabled: busy || !can_move,
            onclick: move |_| {
                let raw = choice();
                let selected = if raw.is_empty() { None } else {
                    let Ok(id) = SessionGroupId::new(raw) else { return; };
                    Some(id)
                };
                on_action.call(ChatAction::EditSession(session_id.clone(), SessionEdit::AssignGroup(selected)));
            },
            "移动到分组"
        }
    }
}
