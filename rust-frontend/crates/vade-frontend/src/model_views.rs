//! Scoped model and usage panel. Only explicit controls may change the selected session.
use std::rc::Rc;
use dioxus::prelude::*;
use vade_frontend_core::{BudgetState, ClientError, FrontendClient, ModelCatalog, ModelChoice, ModelSource, SessionId, SessionModelChange, SessionUsage};

#[derive(Clone)]
pub struct ModelViewClient(Rc<dyn FrontendClient>);
impl ModelViewClient { pub fn new(client: Rc<dyn FrontendClient>) -> Self { Self(client) } }
impl PartialEq for ModelViewClient {
    fn eq(&self, other: &Self) -> bool { Rc::ptr_eq(&self.0, &other.0) }
}

#[component]
pub fn ModelsAndUsage(
    client: ModelViewClient,
    #[props(!optional)] session: Option<SessionId>,
    generation: u64,
    connected: bool,
    can_edit: bool,
) -> Element {
    if !connected { return rsx! {}; }
    let identity = format!("{generation}:{}", session.as_ref().map_or("", SessionId::as_str));
    rsx! { Panel { key: "{identity}", client, session, can_edit } }
}

#[derive(Clone, Copy)]
enum Tab { Models, Usage, Changing }

#[derive(Clone)]
enum ResultView {
    Models(Result<ModelCatalog, ClientError>, Option<Result<ModelChoice, ClientError>>),
    Usage(Result<SessionUsage, ClientError>),
}

#[component]
fn Panel(client: ModelViewClient, #[props(!optional)] session: Option<SessionId>, can_edit: bool) -> Element {
    let mut loading = use_signal(|| None::<Tab>);
    let mut result = use_signal(|| None::<ResultView>);
    let mut change_notice = use_signal(|| None::<&'static str>);
    let model_session = session.clone();
    let model_client = client.clone();
    let model_click = move |_| {
        if loading.peek().is_some() { return; }
        loading.set(Some(Tab::Models));
        change_notice.set(None);
        result.set(None);
        let session = model_session.clone();
        let client = model_client.0.clone();
        spawn(async move {
            // The shared data plane intentionally has one pending request.
            let catalog = client.list_models().await;
            let effective = match session {
                Some(id) if catalog.is_ok() => Some(client.session_model(id).await),
                _ => None,
            };
            result.set(Some(ResultView::Models(catalog, effective)));
            loading.set(None);
        });
    };
    let has_session = session.is_some();
    let change_session = session.clone();
    let change_client = client.clone();
    let edit_model = move |choice: SessionModelChange| {
        if !can_edit || loading.peek().is_some() { return; }
        let Some(id) = change_session.clone() else { return; };
        let catalog = match result.peek().as_ref() {
            Some(ResultView::Models(Ok(catalog), Some(Ok(_)))) => catalog.clone(),
            _ => return,
        };
        loading.set(Some(Tab::Changing));
        change_notice.set(None);
        let client = change_client.0.clone();
        spawn(async move {
            let updated = client.set_session_model(id, choice).await;
            let message = match &updated {
                Ok(_) => "会话设置已保存，从下一轮开始生效。",
                Err(ClientError::OutcomeUnknown) => "还不能确认设置结果。请先重新查看模型，不要重复提交。",
                Err(ClientError::ReadOnlySession | ClientError::PermissionDenied) => "当前会话不能修改模型。",
                Err(ClientError::NotFound) => "模型已不在当前可用列表。请重新查看模型。",
                Err(_) => "Core 未确认设置。请重新查看模型。",
            };
            result.set(Some(ResultView::Models(Ok(catalog), Some(updated))));
            change_notice.set(Some(message));
            loading.set(None);
        });
    };
    let usage_click = move |_| {
        if loading.peek().is_some() { return; }
        let Some(id) = session.clone() else { return; };
        loading.set(Some(Tab::Usage));
        change_notice.set(None);
        result.set(None);
        let client = client.0.clone();
        spawn(async move {
            let read = client.session_usage(id).await;
            result.set(Some(ResultView::Usage(read)));
            loading.set(None);
        });
    };
    let pending = loading();
    rsx! {
        section { class: "chat-rail", aria_label: "模型和会话用量",
            div { class: "chat-rail-head", style: "flex-wrap:wrap;",
                button { class: "vade-button vade-frost-chip", r#type: "button", aria_disabled: pending.is_some().to_string(),
                    aria_controls: "vade-model-usage-result", onclick: model_click, "查看模型" }
                if has_session {
                    button { class: "vade-button vade-frost-chip", r#type: "button", aria_disabled: pending.is_some().to_string(),
                        aria_controls: "vade-model-usage-result", onclick: usage_click, "查看用量" }
                }
            }
            div { id: "vade-model-usage-result", class: "chat-session-scroll", style: "overflow-wrap:anywhere;", aria_busy: pending.is_some().to_string(),
                if let Some(tab) = pending {
                    p { class: "chat-rail-hint", role: "status",
                        match tab {
                            Tab::Models => "正在读取模型…", Tab::Usage => "正在读取用量…",
                            Tab::Changing => "正在核对并保存会话模型…",
                        }
                    }
                } else if let Some(notice) = change_notice() {
                    p { class: "chat-rail-hint", role: "status", "{notice}" }
                }
                // Keep the focused picker buttons mounted through mutation and outcome.
                if let Some(view) = result() {
                    match view {
                        ResultView::Models(Ok(catalog), effective) => rsx! {
                            CatalogView { catalog, effective, can_edit, busy: pending.is_some(), on_change: edit_model }
                        },
                        ResultView::Usage(Ok(usage)) => rsx! { UsageView { usage } },
                        ResultView::Models(Err(error), _) | ResultView::Usage(Err(error)) => rsx! {
                            p { class: "chat-rail-hint", role: "status", "{read_error(error)}" }
                        },
                    }
                }
            }
        }
    }
}

#[component]
fn CatalogView(catalog: ModelCatalog, #[props(!optional)] effective: Option<Result<ModelChoice, ClientError>>,
    can_edit: bool, busy: bool, on_change: EventHandler<SessionModelChange>,
) -> Element {
    let default = choice_label(&catalog.default_model, &catalog);
    let count = catalog.models.len();
    rsx! {
        p { class: "chat-rail-hint", role: "status", "默认模型：{default}" }
        if let Some(value) = &effective {
            match value {
                Ok(choice) => {
                    let name = choice_label(choice, &catalog);
                    let source = match choice.source {
                        ModelSource::Session => "会话设定",
                        ModelSource::Global => "全局默认",
                        ModelSource::Priority => "按优先级",
                        ModelSource::None => "无可用配置",
                    };
                    rsx! { p { class: "chat-rail-hint", "本会话：{name}（{source}）" } }
                }
                Err(err) => rsx! { p { class: "chat-rail-hint", "本会话模型：{read_error(*err)}" } },
            }
        }
        if can_edit && let Some(active) = &effective {
            ModelPicker {
                catalog: catalog.clone(), ready: !busy && active.is_ok(),
                explicit_override: active.as_ref().is_ok_and(|model| model.source == ModelSource::Session),
                on_change
            }
        }
        if count == 0 {
            p { class: "chat-rail-hint", "Core 没有报告可列出的模型。" }
        } else {
            ul { class: "chat-session-list",
                for entry in catalog.models.iter().take(12) {
                    li { key: "{entry.id}", class: "chat-rail-hint",
                        "{entry.display_name}"
                        if !entry.available { "（离线）" }
                    }
                }
            }
            if count > 12 { p { class: "chat-rail-hint", "显示 12 个，共 {count} 个模型。" } }
        }
    }
}

#[component]
fn ModelPicker(catalog: ModelCatalog, ready: bool, explicit_override: bool, on_change: EventHandler<SessionModelChange>) -> Element {
    let mut chosen = use_signal(String::new);
    let candidate = SessionModelChange::select(&catalog, &chosen()).ok().filter(|_| ready);
    let has_available = catalog.models.iter().any(|entry| entry.available);
    let may_clear = ready && explicit_override;
    rsx! {
        if has_available {
            div { class: "chat-rail-head", style: "flex-wrap:wrap;",
                label { r#for: "vade-model-pick", "从下一轮使用" }
                select {
                    id: "vade-model-pick", class: "vade-field vade-frost-input",
                    value: "{chosen}", disabled: !ready, onchange: move |ev| if ready { chosen.set(ev.value()); },
                    option { value: "", "选择可用模型" }
                    for entry in catalog.models.iter().filter(|entry| entry.available) {
                        option { key: "{entry.id}", value: "{entry.id}", "{entry.display_name}" }
                    }
                }
                button { class: "vade-button vade-frost-chip", r#type: "button", aria_disabled: candidate.is_none().to_string(),
                    onclick: move |_| { if let Some(change) = candidate.clone() { on_change.call(change); } },
                    "应用模型"
                }
            }
        }
        button { class: "vade-button vade-frost-chip", r#type: "button", aria_disabled: (!may_clear).to_string(),
            onclick: move |_| if may_clear { on_change.call(SessionModelChange::clear()); }, "恢复默认模型" }
    }
}

fn choice_label(selection: &ModelChoice, catalog: &ModelCatalog) -> String {
    let Some(id) = &selection.model_id else { return "未配置".into(); };
    let name = catalog.models.iter().find(|row| &row.id == id).map_or(id, |row| &row.display_name);
    if selection.resolved { name.to_string() } else { format!("{name}（当前不可用）") }
}

#[component]
fn UsageView(usage: SessionUsage) -> Element {
    let budget = match usage.budget.state {
        BudgetState::Off => "不限额", BudgetState::Ok => "正常",
        BudgetState::Warn => "接近限额", BudgetState::Exceeded => "达到限额",
    };
    let day = &usage.day.utc_date;
    rsx! {
        p { class: "chat-rail-hint", role: "status", "会话累计：{usage.total_tokens} tokens" }
        p { class: "chat-rail-hint", "对话 {usage.chat_tokens} · 辅助 {usage.aux_tokens}" }
        if usage.partial_turns > 0 {
            p { class: "chat-rail-hint", "{usage.partial_turns} 个轮次未完整上报，不代表 0 用量。" }
        }
        if usage.budget.limit > 0 {
            p { class: "chat-rail-hint", "预算：{usage.budget.used} / {usage.budget.limit} · {budget}" }
        } else {
            p { class: "chat-rail-hint", "预算：{budget}" }
        }
        p { class: "chat-rail-hint", "{day} UTC 本会话：{usage.day.session_tokens} tokens" }
    }
}

fn read_error(err: ClientError) -> &'static str {
    match err {
        ClientError::Unsupported => "当前 Core 不支持这项查询。",
        ClientError::PermissionDenied | ClientError::ReadOnlySession => "当前连接未获准查看。",
        ClientError::NotFound => "Core 没有返回此项目。",
        ClientError::PairingChanged => "连接或会话已切换，请重新查看。",
        ClientError::ProtocolMismatch => "Core 返回的数据无法确认，未显示数值。",
        ClientError::Busy => "另一项操作还在处理，请稍后重试。",
        _ => "暂未读取到 Core 数据，请重试。",
    }
}
