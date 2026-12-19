//! Lazy, route-scoped catalogs. Unmount this component on route or authority changes.
//! Never borrow the connected data-plane identity for administrative endpoints.
use std::rc::Rc;
use dioxus::prelude::*;
use vade_frontend_core::{ClientError, ClientStatus, ConnectionPhase, FrontendClient, ModuleEntry, ModulePageRef, TaskCursor, TaskRow};
use vade_frontend_pages::*;

#[derive(Clone)]
pub(crate) struct ReadClient(pub Rc<dyn FrontendClient>);
impl PartialEq for ReadClient {
    fn eq(&self, other: &Self) -> bool { Rc::ptr_eq(&self.0, &other.0) }
}

#[derive(Clone, Debug, PartialEq)]
struct Request {
    generation: u64,
    cursors: Vec<Option<TaskCursor>>,
}
impl Default for Request {
    fn default() -> Self { Self { generation: 0, cursors: vec![None] } }
}
impl Request {
    fn refresh(&mut self) { self.generation = self.generation.wrapping_add(1); }
    fn next(&mut self, cursor: TaskCursor) {
        if !self.cursors.contains(&Some(cursor.clone())) && self.cursors.len() < 256 {
            self.cursors.push(Some(cursor));
            self.refresh();
        }
    }
    fn back(&mut self) {
        if self.cursors.len() > 1 { self.cursors.pop(); self.refresh(); }
    }
}
type Answer = (SecondarySnapshot, Option<TaskCursor>,Vec<ModulePageRef>);

fn failure<T>(err: ClientError) -> PageState<T> {
    match err {
        ClientError::Unsupported | ClientError::NotFound => PageState::Unavailable,
        ClientError::PermissionDenied | ClientError::ReadOnlySession => PageState::Restricted(Restriction::Forbidden),
        ClientError::PairingChanged | ClientError::PairingRequired | ClientError::PairingExpired | ClientError::BrowserCookieUnavailable => PageState::Disconnected,
        _ => PageState::Fault { retryable: matches!(err, ClientError::Busy | ClientError::CoreUnavailable | ClientError::Timeout) },
    }
}

fn render_tasks(row: TaskRow) -> ActivityRow {
    let state = match row.state.as_str() {
        "queued" => ActivityState::Queued, "running" => ActivityState::Running,
        "waiting_approval" => ActivityState::WaitingApproval, "cancelling" => ActivityState::Cancelling,
        "completed" => ActivityState::Completed, "cancelled" => ActivityState::Cancelled, "failed" => ActivityState::Failed,
        _ => ActivityState::Unknown,
    };
    ActivityRow { id: row.id, title: row.name, state, summary: row.summary, time: None,
        session_title: Some(row.session_id), duration: row.duration_ms.map(|ms| format!("{} 毫秒", ms)),
        failure: row.failure_code, steps: Vec::new() }
}
fn module_id(row: &ModuleEntry) -> String {
    // Tuple key, even if untrusted display text contains separators.
    format!("{}:{}{}", row.module_id.len(), row.module_id, row.instance_id)
}
fn render_modules(row: ModuleEntry) -> ModuleRow {
    ModuleRow { id: module_id(&row), title: row.title.unwrap_or(row.module_id), instance: Some(row.instance_id),
        state: if row.online { ModuleState::Online } else { ModuleState::Offline },
        version: row.version, description: None, readable_page_titles: row.page_titles }
}
fn render_capabilities(row: ModuleEntry) -> CapabilityRow {
    CapabilityRow { id: module_id(&row), title: row.title.unwrap_or(row.module_id), kind: CapabilityKind::Integration,
        state: if row.online { CapabilityState::Available } else { CapabilityState::Unavailable },
        version: row.version, description: Some(format!("实例：{}",row.instance_id)),
        unavailable_reason: (!row.online).then(|| "Core 报告此实例离线。".to_owned()), permissions: Vec::new() }
}
fn ready<T>(rows: Vec<T>) -> PageState<T> { PageState::Ready { origin: DataOrigin::Live, rows } }

fn loading(route: SecondaryRoute) -> SecondarySnapshot {
    let mut s=SecondarySnapshot::default();
    match route {
        SecondaryRoute::Activity => s.activity=Some(PageState::Loading),
        SecondaryRoute::Capabilities => s.capabilities=Some(PageState::Loading),
        SecondaryRoute::Modules => s.modules=Some(PageState::Loading),
        _=>(),
    }
    s
}
fn admin(route: SecondaryRoute) -> Option<SecondarySnapshot> {
    let mut s=SecondarySnapshot::default();
    match route {
        SecondaryRoute::Memory => s.memory=Some(PageState::Restricted(Restriction::SignIn)),
        SecondaryRoute::Skills => s.skills=Some(PageState::Restricted(Restriction::SignIn)),
        _ => return None,
    }
    Some(s)
}
async fn when_quiet<T,F: std::future::Future<Output=Result<T,ClientError>>>(mut read: impl FnMut()->F) -> Result<T,ClientError> {
    // A chat refresh may already own the single request slot. Retry Busy (not sent)
    // briefly; do not retry failures or permissions, and never retry a write.
    #[cfg(all(feature="web",target_arch="wasm32"))]
    for _ in 0..5 {
        match read().await {
            Err(ClientError::Busy) => gloo_timers::future::TimeoutFuture::new(120).await,
            result => return result,
        }
    }
    read().await
}
async fn fetch(client: &dyn FrontendClient, route: SecondaryRoute, cursor: Option<TaskCursor>) -> Answer {
    let mut snapshot=SecondarySnapshot::default();
    let mut next=None;
    let mut pages=Vec::new();
    match route {
        SecondaryRoute::Activity => snapshot.activity=Some(match when_quiet(||client.read_tasks(cursor.clone())).await {
            Ok(page) => {next=page.next; ready(page.tasks.into_iter().map(render_tasks).collect())}
            Err(e)=>failure(e),
        }),
        SecondaryRoute::Modules => snapshot.modules=Some(match when_quiet(||client.read_modules()).await {
            Ok(rows)=>{pages=rows.iter().flat_map(|m|m.readable.iter().cloned()).collect();ready(rows.into_iter().map(render_modules).collect())}, Err(e)=>failure(e),
        }),
        SecondaryRoute::Capabilities => snapshot.capabilities=Some(match when_quiet(||client.read_modules()).await {
            Ok(rows)=>ready(rows.into_iter().map(render_capabilities).collect()), Err(e)=>failure(e),
        }),
        _ => (),
    }
    (snapshot,next,pages)
}

#[component]
pub(crate) fn LiveSecondaryPage(route: SecondaryRoute, status: ClientStatus, client: ReadClient) -> Element {
    if let Some(s)=admin(route) {
        return rsx!{SecondaryPage { route, external_heading: Some("vade-page-title"), snapshot: s }};
    }
    if status.phase != ConnectionPhase::Connected {
        return rsx!{SecondaryPage {route, external_heading: Some("vade-page-title"), disconnected: status.phase != ConnectionPhase::Unavailable}};
    }
    rsx! { ConnectedRead { route, client } }
}

#[component]
fn ConnectedRead(route: SecondaryRoute, client: ReadClient) -> Element {
    let mut request=use_signal(Request::default);
    let read_client=client.clone();
    let mut picked=use_signal(||None::<ModulePageRef>);
    let published=use_resource(move || {
        let ticket=request();
        let client=client.clone();
        async move {
            let answer=fetch(client.0.as_ref(),route,ticket.cursors.last().cloned().flatten()).await;
            (ticket.generation, answer)
        }
    });
    let wanted=request();
    let present=published.read();
    let answer=present.as_ref().filter(|(generation,_)| *generation==wanted.generation);
    let (snapshot, next, pages)=answer.map(|(_,value)| value.clone()).unwrap_or_else(||(loading(route),None,vec![]));
    let selected=picked().filter(|p|pages.contains(p));
    let valid_next=next.filter(|next| !wanted.cursors.contains(&Some(next.clone())) && wanted.cursors.len()<256);
    let can_back=wanted.cursors.len()>1;
    let is_ready=matches!(&snapshot.activity,Some(PageState::Ready{..}))
        ||matches!(&snapshot.capabilities,Some(PageState::Ready{..}))
        ||matches!(&snapshot.modules,Some(PageState::Ready{..}));
    rsx! {
        SecondaryPage {route, external_heading: Some("vade-page-title"), snapshot,
            on_retry: move |_| request.write().refresh() }
        if !pages.is_empty() {
            details { class: "vd-module-picker",
                summary { class:"vd-secondary-button vade-frost-chip","查看模块页面" }
                div { class:"vd-catalog-actions", role:"group", aria_label:"模块的只读页面",
                    for page in pages {
                        button {key:"{page.key()}", r#type:"button",class:"vd-secondary-button vade-frost-chip",
                            aria_pressed:(selected.as_ref()==Some(&page)).to_string(),
                            onclick:{let page=page.clone();move |_|picked.set(Some(page.clone()))},"{page.label()}"}
                    }
                }
                if let Some(page)=selected {
                    ModuleTextPreview {key:"{page.key()}",page,client:read_client}
                }
            }
        }
        if is_ready || can_back {
            nav {class: "vd-catalog-actions", aria_label: "目录操作",
                if is_ready { button { r#type:"button",class:"vd-secondary-button vade-frost-chip",
                    onclick:move |_| { picked.set(None);request.write().refresh(); },"刷新"} }
                if can_back { button { r#type:"button",class:"vd-secondary-button vade-frost-chip",
                    onclick:move |_| request.write().back(),"上一页"} }
                if let Some(next)=valid_next {
                    button { r#type:"button",class:"vd-secondary-button vade-frost-chip",
                        onclick:move |_| request.write().next(next.clone()),"下一页" }
                }
            }
        }
    }
}

#[component]
fn ModuleTextPreview(page: ModulePageRef, client: ReadClient) -> Element {
    let label=page.label();
    let mut read=use_resource(move || {
        let client=client.clone();
        let page=page.clone();
        async move { when_quiet(||client.0.read_module_page(page.clone())).await }
    });
    let result=read.read().as_ref().cloned();
    rsx! {
        section {class:"vd-secondary-panel vd-secondary-state vade-frost-card", aria_label:"只读模块页面",
            h3 { "{label}" }
            match result {
                None=>rsx!{p {role:"status","正在读取模块页面…"}},
                Some(Err(e))=>rsx!{
                    p {role:"status", match e {
                        ClientError::PermissionDenied|ClientError::ReadOnlySession=> "页面已变更、不可见或无权读取。",
                        ClientError::Unsupported|ClientError::NotFound=>"Core 不提供该页面的读取服务。",
                        ClientError::ProtocolMismatch=>"页面内容不受支持，未显示。",
                        _=>"暂时无法读取该页面。",
                    }}
                    if matches!(e, ClientError::Busy|ClientError::CoreUnavailable|ClientError::Timeout) {
                        button { r#type:"button", class:"vd-secondary-button vade-frost-chip",onclick:move |_|read.restart(),"重新读取页面" }
                    }
                },
                Some(Ok(body))=>rsx!{
                    if body.lines.is_empty() {p {"此页没有可安全展示的文本。"}}
                    for (idx,line) in body.lines.iter().enumerate() {
                        p { key:"{idx}", class:"vd-module-text","{line}" }
                    }
                    if body.unsupported_parts {p {"部分组件或数据不在只读预览范围内。"}}
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn unknown_state_and_no_claimed_steps() {
        let r=render_tasks(TaskRow{id:"t".into(),name:"status".into(),state:"future".into(),session_id:"s".into(),summary:None,duration_ms:None,failure_code:None});
        assert_eq!(r.state,ActivityState::Unknown); assert!(r.steps.is_empty());
    }
    #[test] fn only_real_auth_outcomes_are_used() {
        assert!(matches!(failure::<ActivityRow>(ClientError::PermissionDenied),PageState::Restricted(Restriction::Forbidden)));
        assert!(matches!(failure::<ModuleRow>(ClientError::Unsupported),PageState::Unavailable));
        assert!(matches!(admin(SecondaryRoute::Memory).unwrap().memory,Some(PageState::Restricted(Restriction::SignIn))));
        assert!(admin(SecondaryRoute::Activity).is_none());
    }
}
