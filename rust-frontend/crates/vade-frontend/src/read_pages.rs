//! Lazy, route-scoped catalogs. Unmount this component on route or authority changes.
//! Never borrow the connected data-plane identity for administrative endpoints.
use std::rc::Rc;
use dioxus::prelude::*;
use vade_frontend_core::{ClientError, ClientStatus, ConnectionPhase, FrontendClient, ModuleEntry, ModulePageRef, TaskCursor, TaskFilter, TaskKindFilter, TaskRow, TaskStateFilter};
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
    filters: TaskFilter,
}
impl Default for Request {
    fn default() -> Self { Self { generation: 0, cursors: vec![None], filters:TaskFilter::default() } }
}
impl Request {
    fn refresh(&mut self) { self.generation = self.generation.wrapping_add(1); }
    fn set_filters(&mut self, filters: TaskFilter) {
        if self.filters != filters {
            self.filters=filters;
            self.cursors.truncate(1);
            self.refresh();
        }
    }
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

// Core reports Unix milliseconds. Display a fixed, explicitly labelled UTC
// clock without using the viewer's current time or interpreting provider text.
fn format_task_timestamp(ms: u64) -> Option<String> {
    if ms == 0 || ms > 253_402_300_799_999 { return None; }
    let sec = ms / 1_000;
    let day = sec / 86_400 + 719_468;
    // Decompose the proleptic Gregorian calendar into March-based 400-year eras.
    let era = day / 146_097;
    let within = day % 146_097;
    let year_of_era = (within - within / 1_460 + within / 36_524 - within / 146_096) / 365;
    let day_of_year = within - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let month_index = (5 * day_of_year + 2) / 153;
    let month = if month_index < 10 { month_index + 3 } else { month_index - 9 };
    let date = day_of_year - (153 * month_index + 2) / 5 + 1;
    let year = era * 400 + year_of_era + u64::from(month <= 2);
    Some(format!("{year:04}-{month:02}-{date:02} {:02}:{:02}:{:02} UTC",
        sec / 3_600 % 24, sec / 60 % 60, sec % 60))
}

fn format_task_duration(ms: u64) -> String {
    if ms < 1_000 { return format!("{ms} 毫秒"); }
    if ms % 1_000 == 0 { return format!("{} 秒",ms / 1_000); }
    format!("{}.{:03} 秒", ms / 1_000, ms % 1_000)
}

fn render_tasks(row: TaskRow) -> ActivityRow {
    let state = match row.state.as_str() {
        "queued" => ActivityState::Queued, "running" => ActivityState::Running,
        "waiting_approval" => ActivityState::WaitingApproval, "cancelling" => ActivityState::Cancelling,
        "completed" => ActivityState::Completed, "cancelled" => ActivityState::Cancelled, "failed" => ActivityState::Failed,
        _ => ActivityState::Unknown,
    };
    ActivityRow { id: row.id, title: row.name, state, summary: row.summary,
        kind: row.kind.map(|kind| match kind { TaskKindFilter::Subagent=>"子代理", TaskKindFilter::Job=>"后台任务" }),
        time: row.started_at_ms.and_then(format_task_timestamp), ended: row.ended_at_ms.and_then(format_task_timestamp),
        elapsed: row.elapsed_ms.map(format_task_duration), duration: row.duration_ms.map(format_task_duration),
        session_title: Some(row.session_id),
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
async fn fetch(client: &dyn FrontendClient, route: SecondaryRoute, cursor: Option<TaskCursor>, filters:TaskFilter) -> Answer {
    let mut snapshot=SecondarySnapshot { activity_filtered: filters.active(),..Default::default() };
    let mut next=None;
    let mut pages=Vec::new();
    match route {
        SecondaryRoute::Activity => snapshot.activity=Some(match when_quiet(||client.read_filtered_tasks(cursor.clone(),filters)).await {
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
            let answer=fetch(client.0.as_ref(),route,ticket.cursors.last().cloned().flatten(),ticket.filters).await;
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
    let filter_toolbar = (route==SecondaryRoute::Activity && !matches!(&snapshot.activity,
        Some(PageState::Restricted(_) | PageState::Unavailable | PageState::Disconnected))).then(||rsx! {
        ActivityFilters {
            filters:wanted.filters,
            change: move |edit| {
                let mut req=request.write();
                let mut filters=req.filters;
                match edit {
                    ActivityFilterEdit::State(state) => filters.state=state,
                    ActivityFilterEdit::Kind(kind) => filters.kind=kind,
                }
                req.set_filters(filters);
            },
        }
    });
    let is_ready=matches!(&snapshot.activity,Some(PageState::Ready{..}))
        ||matches!(&snapshot.capabilities,Some(PageState::Ready{..}))
        ||matches!(&snapshot.modules,Some(PageState::Ready{..}));
    rsx! {
        SecondaryPage {route, external_heading: Some("vade-page-title"), snapshot, toolbar: filter_toolbar,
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

#[derive(Clone,Copy)]
enum ActivityFilterEdit { State(Option<TaskStateFilter>), Kind(Option<TaskKindFilter>) }

#[component]
fn ActivityFilters(filters: TaskFilter, change: EventHandler<ActivityFilterEdit>) -> Element {
    let selected_state=filters.state.map(TaskStateFilter::wire).unwrap_or("");
    let selected_kind=filters.kind.map(TaskKindFilter::wire).unwrap_or("");
    let states=[
        (TaskStateFilter::Queued,"排队中"),(TaskStateFilter::Running,"进行中"),
        (TaskStateFilter::WaitingApproval,"等待审批"),(TaskStateFilter::Cancelling,"正在请求取消"),
        (TaskStateFilter::Completed,"已完成"),(TaskStateFilter::Failed,"失败"),(TaskStateFilter::Cancelled,"已取消"),
    ];
    rsx! {
        fieldset {class:"vd-activity-filters",
            legend {class:"vade-visually-hidden","筛选 Core 任务"}
            label { r#for:"vd-task-state", "任务状态" }
            select {id:"vd-task-state",class:"vd-activity-select vade-field vade-frost-input",
                value:selected_state, onchange:move |event| change.call(ActivityFilterEdit::State(TaskStateFilter::from_wire(&event.value()))),
                option {value:"",selected:filters.state.is_none(),"全部状态"}
                for (status,label) in states {
                    option {key:"{status.wire()}",value:status.wire(),selected:filters.state==Some(status),"{label}"}
                }
            }
            label { r#for:"vd-task-kind", "任务类型" }
            select {id:"vd-task-kind",class:"vd-activity-select vade-field vade-frost-input",
                value:selected_kind, onchange:move |event| change.call(ActivityFilterEdit::Kind(TaskKindFilter::from_wire(&event.value()))),
                option {value:"",selected:filters.kind.is_none(),"全部类型"}
                option {value:"subagent",selected:filters.kind==Some(TaskKindFilter::Subagent),"子代理"}
                option {value:"job",selected:filters.kind==Some(TaskKindFilter::Job),"后台任务"}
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
        let r=render_tasks(TaskRow{id:"t".into(),name:"status".into(),state:"future".into(),session_id:"s".into(),summary:None,duration_ms:None,elapsed_ms:None,started_at_ms:None,ended_at_ms:None,kind:None,failure_code:None});
        assert_eq!(r.state,ActivityState::Unknown); assert!(r.steps.is_empty());
    }
    #[test] fn timestamp_and_duration_are_source_values() {
        assert_eq!(format_task_timestamp(1_582_934_400_000).as_deref(),Some("2020-02-29 00:00:00 UTC"));
        assert_eq!(format_task_timestamp(1_000).as_deref(),Some("1970-01-01 00:00:01 UTC"));
        assert_eq!(format_task_timestamp(u64::MAX),None);
        assert_eq!(format_task_duration(32_208),"32.208 秒");
    }
    #[test] fn changing_filters_resets_page_and_marks_old_read_stale() {
        let mut req=Request::default();
        req.cursors.push(None); // stack contains subsequent position
        let prior=req.generation;
        req.set_filters(TaskFilter{state:Some(TaskStateFilter::Failed),kind:Some(TaskKindFilter::Subagent)});
        assert_eq!(req.cursors,[None]);
        assert!(req.generation!=prior);
        let changed=req.generation;
        req.set_filters(req.filters);
        assert_eq!(req.generation,changed);
    }
    #[test] fn only_real_auth_outcomes_are_used() {
        assert!(matches!(failure::<ActivityRow>(ClientError::PermissionDenied),PageState::Restricted(Restriction::Forbidden)));
        assert!(matches!(failure::<ModuleRow>(ClientError::Unsupported),PageState::Unavailable));
        assert!(matches!(admin(SecondaryRoute::Memory).unwrap().memory,Some(PageState::Restricted(Restriction::SignIn))));
        assert!(admin(SecondaryRoute::Activity).is_none());
    }
}
