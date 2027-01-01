use std::rc::Rc;

use dioxus::{events::MountedData, prelude::*};

const WORKSPACE_CSS: Asset = asset!("/assets/workspace.css");

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WorkspaceRoute {
    Chat,
    Activity,
    Capabilities,
    Memory,
    Modules,
    Skills,
    Profile,
}

impl WorkspaceRoute {
    pub const WORKSPACE: [Self; 3] = [Self::Chat, Self::Activity, Self::Capabilities];
    pub const LIBRARY: [Self; 3] = [Self::Memory, Self::Modules, Self::Skills];

    pub const fn name(self) -> &'static str {
        match self {
            Self::Chat => "会话",
            Self::Activity => "活动",
            Self::Capabilities => "能力",
            Self::Memory => "记忆",
            Self::Modules => "模块",
            Self::Skills => "技能",
            Self::Profile => "连接设置",
        }
    }

    pub const fn heading(self) -> &'static str {
        match self {
            Self::Chat | Self::Activity | Self::Capabilities => "工作区",
            Self::Memory | Self::Modules | Self::Skills => "资料",
            Self::Profile => "设置",
        }
    }

    pub const fn icon(self) -> &'static str {
        match self {
            Self::Chat => "M3 4.5h14A1.5 1.5 0 0 1 18.5 6v7a1.5 1.5 0 0 1-1.5 1.5H8l-4.5 3v-3H3A1.5 1.5 0 0 1 1.5 13V6A1.5 1.5 0 0 1 3 4.5Z",
            Self::Activity => "M2 11h4l2.3-6 3.4 11 2.1-5H18",
            Self::Capabilities => "M3 3h5v5H3zm9 0h5v5h-5zM3 12h5v5H3zm9 0h5v5h-5z",
            Self::Memory => "M4 3.5h11a2 2 0 0 1 2 2v11H5a2 2 0 0 1-2-2v-9a2 2 0 0 1 1-2zm3 4h6m-6 4h5",
            Self::Modules => "m10 2 7.5 4.3v7.5L10 18l-7.5-4.2V6.3L10 2zm0 8 7.5-3.7M10 10 2.5 6.3M10 10v8",
            Self::Skills => "m10 2 2 5.8 6 .3-4.8 3.6 1.6 5.9-4.8-3.5-4.8 3.5 1.6-5.9L2 8.1l6-.3z",
            Self::Profile => "M3 6h14M3 14h14M7 4v4m6 4v4",
        }
    }
}

#[component]
pub fn WorkspaceFrame(
    route: WorkspaceRoute,
    status: String,
    connected: bool,
    on_route: EventHandler<WorkspaceRoute>,
    sidebar_open: Signal<bool>,
    sidebar_toggle: Signal<Option<Rc<MountedData>>>,
    sidebar_content: Element,
    #[props(default)] chat_heading: Option<Element>,
    children: Element,
) -> Element {
    let current = route.name();
    let group = route.heading();
    let expanded = sidebar_open();
    let mut pressed = sidebar_open;
    let mut toggle = sidebar_toggle;
    let toggle_label = if expanded { "收起侧栏" } else { "打开侧栏" };
    let select_route = move |next| {
        on_route.call(next);
        close_sidebar(sidebar_open, sidebar_toggle);
    };
    // Scope Escape to the sidebar and its trigger. Never intercept composer/IME or other inputs.
    let close_on_escape = move |event: KeyboardEvent| {
        if event.key() == Key::Escape && *sidebar_open.peek() {
            event.prevent_default();
            event.stop_propagation();
            close_sidebar(sidebar_open, sidebar_toggle);
        }
    };
    rsx! {
        document::Title { "Vade · 桌面与网页工作区" }
        document::Stylesheet { href: WORKSPACE_CSS }
        a { class: "vade-skip", href: "#workspace-content", "跳到工作区" }
        div { class: "vade-shell",
            "data-route": if route == WorkspaceRoute::Chat { "chat" } else { "secondary" },
            header { class: "vade-header",
                div { class: "vade-glass-ramp", aria_hidden: "true",
                    span {} span {} span {} span {} span {}
                }
                div { class: "vade-header-inner",
                    button { class: "vade-rail-toggle vade-frost-chip", r#type: "button",
                        aria_controls: "vade-sidebar", aria_expanded: expanded.to_string(),
                        aria_label: "{toggle_label}", title: "{toggle_label}", onkeydown: close_on_escape,
                        onmounted: move |event| toggle.set(Some(event.data())),
                        onclick: move |_| { pressed.set(!expanded); },
                        span { class: "vade-control-icon", aria_hidden: "true",
                            svg { width: "20", height: "20", view_box: "0 0 24 24", fill: "none",
                                path {
                                    d: if expanded { "M6 6l12 12M18 6 6 18" } else { "M4 6h16M4 12h16M4 18h16" },
                                    stroke: "currentColor", stroke_width: "1.7", stroke_linecap: "round",
                                }
                            }
                        }
                    }
                    if let Some(heading) = chat_heading {
                        {heading}
                    } else {
                        div { class: "vade-header-title",
                            p { class: "vade-eyebrow", "{group}" }
                            h1 { id: "vade-page-title", "{current}" }
                        }
                        div { class: "vade-status vade-frost-chip", role: "status", aria_live: "polite", title: "{status}",
                            span {
                                class: if connected { "vade-status-dot is-connected" } else { "vade-status-dot" },
                                aria_hidden: "true",
                            }
                            span { class: "vade-status-label", "{status}" }
                        }
                    }
                }
            }
            aside { id: "vade-sidebar", class: "vade-sidebar", aria_label: "工作区与会话",
                onkeydown: close_on_escape,
                "data-open": if expanded { "true" } else { "false" },
                div { class: "vade-sidebar-top",
                    div { class: "vade-brand",
                        span { class: "vade-brandmark vade-frost-chip", aria_hidden: "true", "V" }
                        div { strong { "Vade" } small { "个人工作区" } }
                    }
                }
                div { id: "vade-sidebar-body", class: "vade-sidebar-body",
                nav { class: "vade-nav", aria_label: "主要页面",
                    section { class: "vade-nav-group", aria_label: "工作区",
                        p { class: "vade-nav-label", "工作区" }
                        for item in WorkspaceRoute::WORKSPACE {
                            RouteButton { key: "{item.name()}", item, active: item == route, on_route: select_route }
                        }
                    }
                    section { class: "vade-nav-group", aria_label: "资料",
                        p { class: "vade-nav-label", "资料" }
                        for item in WorkspaceRoute::LIBRARY {
                            RouteButton { key: "{item.name()}", item, active: item == route, on_route: select_route }
                        }
                    }
                    section { class: "vade-nav-group vade-nav-last", aria_label: "设置",
                        RouteButton { item: WorkspaceRoute::Profile, active: route == WorkspaceRoute::Profile, on_route: select_route }
                    }
                }
                {sidebar_content}
                }
            }
            main {
                id: "workspace-content", tabindex: "-1", class: "vade-content", aria_label: "{current}",
                div { class: "vade-route", {children} }
            }
        }
    }
}

/// Collapse only the compact disclosure and return keyboard attention to its trigger.
pub fn close_sidebar(mut open: Signal<bool>, toggle: Signal<Option<Rc<MountedData>>>) {
    if !*open.peek() { return; }
    open.set(false);
    if let Some(button) = toggle.peek().clone() {
        spawn(async move { let _ = button.set_focus(true).await; });
    }
}

#[component]
fn RouteButton(item: WorkspaceRoute, active: bool, on_route: EventHandler<WorkspaceRoute>) -> Element {
    rsx! {
        button {
            class: "vade-route-button", r#type: "button",
            aria_current: if active { Some("page") } else { None },
            onclick: move |_| on_route.call(item),
            svg { width: 20, height: 20, view_box: "0 0 20 20", fill: "none", "aria-hidden": "true",
                path { d: item.icon(), stroke: "currentColor", stroke_width: "1.5",
                    stroke_linecap: "round", stroke_linejoin: "round",
                }
            }
            span { "{item.name()}" }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::WorkspaceRoute;
    #[test]
    fn navigation_groups_have_unique_destination_names() {
        let names: std::collections::BTreeSet<_> = WorkspaceRoute::WORKSPACE.into_iter()
            .chain(WorkspaceRoute::LIBRARY).chain([WorkspaceRoute::Profile]).map(WorkspaceRoute::name).collect();
        assert_eq!(names.len(), 7);
    }
}
