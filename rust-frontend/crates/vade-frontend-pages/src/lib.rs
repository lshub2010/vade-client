//! Dioxus RSX presentation of authorized, read-only secondary workspace records.
mod catalog;
mod model;

pub use model::*;

use catalog::{CatalogContent, ResultRow, Tone, content, labels, matches};
use dioxus::prelude::*;

/// Scoped rules for the component; host color, spacing and radius tokens are used when present.
pub const SECONDARY_STYLESHEET: Asset = asset!("/assets/secondary.css");

#[derive(Props, Clone, PartialEq)]
pub struct SecondaryPageProps {
    pub route: SecondaryRoute,
    #[props(default)]
    pub snapshot: SecondarySnapshot,
    /// Only used in the absence of a route-specific snapshot, when the host knows Core is offline.
    #[props(default)]
    pub disconnected: bool,
    /// The host toolbar provides the page heading when this is specified.
    #[props(default)]
    pub external_heading: Option<&'static str>,
    /// Optional authorized read retry. The component never calls Core, IPC or a URL directly.
    #[props(default)]
    pub on_retry: Option<Callback<()>>,
    #[props(default)]
    pub toolbar: Option<Element>,
}

#[allow(non_snake_case)]
pub fn SecondaryPage(props: SecondaryPageProps) -> Element {
    let copy = labels(props.route);
    let content = content(props.route, &props.snapshot, props.disconnected);
    let route_id = props.route.id();
    let heading_id = props.external_heading.map(str::to_owned)
        .unwrap_or_else(|| format!("vd-secondary-{route_id}"));
    let filtered_activity = props.route == SecondaryRoute::Activity && props.snapshot.activity_filtered;
    let is_ready = matches!(&content, CatalogContent::Ready { .. });
    let is_fixture = matches!(
        &content,
        CatalogContent::Ready {
            origin: DataOrigin::Fixture,
            ..
        }
    );
    rsx! {
        section { class: "vd-secondary", aria_labelledby: "{heading_id}",
            document::Stylesheet { href: SECONDARY_STYLESHEET }
            div { class: "vd-secondary-head",
                div {
                    if props.external_heading.is_none() {
                        h1 { id: "{heading_id}", {copy.title} }
                    }
                    p { {copy.description} }
                }
                if is_ready {
                    div { class: "vd-secondary-markers",
                        span { class: "vd-secondary-marker vade-frost-chip", "只读" }
                        if is_fixture { span { class: "vd-secondary-marker vade-frost-chip", "离线示例 · 未连接 Core" } }
                    }
                }
            }
            {props.toolbar}
            match content {
                CatalogContent::Notice { title, body, tone, busy, retry } => rsx! {
                    StatusPanel { title, body, tone, busy, retry: if retry { props.on_retry } else { None } }
                },
                CatalogContent::Ready { rows, .. } if rows.is_empty() => rsx! {
                    if filtered_activity {
                        StatusPanel { title: "没有匹配的任务", body: "Core 没有返回符合所选状态与类型的任务。" }
                    } else {
                        StatusPanel { title: "没有记录", body: copy.empty }
                    }
                },
                CatalogContent::Ready { rows, .. } => rsx! {
                    RecordList { key: "{route_id}", rows, search_label: copy.search, route_id }
                },
            }
        }
    }
}

#[component]
fn StatusPanel(
    title: &'static str,
    body: &'static str,
    #[props(default = Tone::Neutral)] tone: Tone,
    #[props(default)] busy: bool,
    #[props(default)] retry: Option<Callback<()>>,
) -> Element {
    let announcement = if tone == Tone::Danger {
        "alert"
    } else {
        "status"
    };
    rsx! {
        div { class: "vd-secondary-panel vd-secondary-state vade-frost-card", "data-tone": tone.name(),
            div { role: announcement,
                h2 { {title} }
                p { {body} }
            }
            if busy {
                progress { class: "vd-secondary-progress", aria_label: "正在读取 Core" }
            }
            if let Some(retry) = retry {
                button { class: "vd-secondary-button vade-frost-chip", r#type: "button", onclick: move |_| retry.call(()), "重新读取" }
            }
        }
    }
}

#[component]
fn RecordList(rows: Vec<ResultRow>, search_label: &'static str, route_id: &'static str) -> Element {
    let mut search = use_signal(String::new);
    let input_id = format!("vd-secondary-search-{route_id}");
    let query = search.read();
    let filtered = rows
        .iter()
        .filter(|row| matches(row, &query))
        .collect::<Vec<_>>();
    let (visible, loaded) = (filtered.len(), rows.len());
    let has_search = !query.is_empty();
    rsx! {
        div { class: "vd-secondary-toolbar",
            div { class: "vd-secondary-search", role: "search",
                div { class: "vd-secondary-inputgroup",
                    div { class: "vade-field-shell vade-field-search",
                        label { class: "vade-field-name", r#for: "{input_id}",
                            "data-empty": (!has_search).to_string(), {search_label}
                        }
                        input {
                            id: "{input_id}", r#type: "search", class: "vade-field vade-frost-input", autocomplete: "off",
                            value: "{query}", oninput: move |event| search.set(event.value()),
                            onkeydown: move |event| {
                                if event.key() == Key::Escape && !search.peek().is_empty() {
                                    event.stop_propagation();
                                    search.set(String::new());
                                }
                            },
                        }
                    }
                    if has_search {
                        button {
                            class: "vd-secondary-button vade-frost-chip", r#type: "button",
                            onclick: move |_| search.set(String::new()),
                            "清空"
                        }
                    }
                }
            }
            p { class: "vd-secondary-count", aria_live: "polite", "显示 {visible} / 已加载 {loaded} 条" }
        }
        if visible == 0 {
            StatusPanel { title: "没有匹配项", body: "换个关键词，或清空搜索以查看所有已加载记录。" }
        } else {
            ul { class: "vd-secondary-panel vd-secondary-list vade-frost-card",
                for row in filtered {
                    li { key: "{row.id}",
                        details { class: "vd-secondary-disclosure",
                            summary { class: "vade-frost-chip",
                                span { class: "vd-secondary-row-name",
                                    span { class: "vd-secondary-row-title", "{row.title}" }
                                    if !row.metadata.is_empty() {
                                        span { class: "vd-secondary-row-meta", "{row.metadata}" }
                                    }
                                }
                                span { class: "vd-secondary-row-state", "data-tone": row.tone.name(), "{row.state}" }
                            }
                            dl { class: "vd-secondary-facts",
                                for (index, (label, detail)) in row.facts.iter().enumerate() {
                                    div { key: "{index}",
                                        dt { "{label}" }
                                        dd { "{detail}" }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
