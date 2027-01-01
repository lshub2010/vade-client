//! Minimal data-only results from the paired Core. No tool invocation, URLs,
//! credentials, raw log content or module-defined action/state objects are projected.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TaskCursor(String);
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TaskKindFilter { Subagent, Job }
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TaskStateFilter { Queued, Running, WaitingApproval, Cancelling, Completed, Failed, Cancelled }
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct TaskFilter { pub state: Option<TaskStateFilter>, pub kind: Option<TaskKindFilter> }
impl TaskFilter {
    pub fn active(self) -> bool { self.state.is_some() || self.kind.is_some() }
}
macro_rules! task_values {
    ($name:ident { $($variant:ident => $value:literal),+ $(,)? }) => {
        impl $name {
            pub const fn wire(self) -> &'static str {
                match self { $(Self::$variant => $value,)+ }
            }
            pub fn from_wire(value: &str) -> Option<Self> {
                match value { $($value => Some(Self::$variant),)+ _ => None }
            }
        }
    }
}
task_values!(TaskKindFilter { Subagent => "subagent", Job => "job" });
task_values!(TaskStateFilter {
    Queued => "queued", Running => "running", WaitingApproval => "waiting_approval",
    Cancelling => "cancelling", Completed => "completed", Failed => "failed", Cancelled => "cancelled",
});
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TaskPage {
    pub tasks: Vec<TaskRow>,
    pub next: Option<TaskCursor>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TaskRow {
    pub id: String,
    pub name: String,
    pub state: String,
    pub session_id: String,
    pub summary: Option<String>,
    pub duration_ms: Option<u64>,
    pub elapsed_ms: Option<u64>,
    pub started_at_ms: Option<u64>,
    pub ended_at_ms: Option<u64>,
    pub kind: Option<TaskKindFilter>,
    pub failure_code: Option<String>,
}
/// Opaque read reference minted only for a version-1 page declared by an
/// online, caller-visible instance that needs no attached session. It is
/// revalidated against a fresh catalog on the same connection before use.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ModulePageRef {
    pub(crate) module: String, pub(crate) instance: String, pub(crate) page: String,
    pub(crate) title: String, pub(crate) display: String,
}
impl ModulePageRef {
    pub fn title(&self) -> &str { &self.title }
    pub fn label(&self) -> String { format!("{}（{}）· {}", self.display, self.instance, self.title) }
    pub fn key(&self) -> String { format!("{}:{}{}:{}{}",self.module.len(),self.module,self.instance.len(),self.instance,self.page) }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PassivePage { pub lines: Vec<String>, pub unsupported_parts: bool }

#[cfg(feature="web")]
#[cfg_attr(not(any(target_arch="wasm32",test)),allow(dead_code))]
pub(crate) mod passive;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ModuleEntry {
    pub module_id: String,
    pub instance_id: String,
    pub title: Option<String>,
    pub online: bool,
    pub version: Option<String>,
    pub page_titles: Vec<String>,
    pub readable: Vec<ModulePageRef>,
}
#[cfg(feature = "web")]
#[cfg_attr(not(any(target_arch = "wasm32", test)), allow(dead_code))]
pub(crate) mod decode {
    use std::collections::HashSet;
    use serde_json::{json, Value};
    use crate::ClientError;
    use super::*;
    const BAD: ClientError = ClientError::ProtocolMismatch;
    const PAGE: usize = 50;

    pub(crate) fn tasks_request(cursor: Option<&TaskCursor>, filter: TaskFilter) -> Value {
        let mut result=json!({"limit":PAGE});
        if let Some(c) = cursor { result["cursor"]=json!(c.0); }
        if let Some(state) = filter.state { result["states"]=json!([state.wire()]); }
        if let Some(kind) = filter.kind { result["kinds"]=json!([kind.wire()]); }
        result
    }

    fn uint(v: &Value) -> Result<Option<u64>, ClientError> {
        if v.is_null() { return Ok(None); }
        v.as_u64().map(Some).ok_or(BAD)
    }

    fn id(row: &Value, key: &str) -> Result<String, ClientError> {
        row[key].as_str().filter(|s| crate::model::valid_identifier(s)).map(str::to_owned).ok_or(BAD)
    }

    fn text(v: &Value, limit: usize) -> Result<Option<String>, ClientError> {
        if v.is_null() { return Ok(None); }
        let s = v.as_str().filter(|s| s.len() <= limit).ok_or(BAD)?;
        Ok((!s.trim().is_empty()).then(|| s.to_owned()))
    }

    pub(crate) fn tasks(v: &Value) -> Result<TaskPage, ClientError> {
        let rows = v["tasks"].as_array().filter(|rows| rows.len() <= PAGE).ok_or(BAD)?;
        let cursor = v.get("next_cursor").ok_or(BAD)?;
        let next = if cursor.is_null() { None } else {
            Some(TaskCursor(cursor.as_str().filter(|s| !s.is_empty() && s.len() <= 1024 && !s.chars().any(char::is_control)).ok_or(BAD)?.to_owned()))
        };
        if rows.is_empty() && next.is_some() { return Err(BAD); }
        let mut ids = HashSet::new();
        let mut out = Vec::with_capacity(rows.len());
        for row in rows {
            let task_id = id(row, "task_id")?;
            if !ids.insert(task_id.clone()) { return Err(BAD); }
            let state = id(row, "state")?;
            let duration = uint(&row["duration_ms"])?;
            let elapsed = uint(&row["elapsed_ms"])?;
            let known_state = TaskStateFilter::from_wire(&state);
            let terminal = matches!(known_state, Some(TaskStateFilter::Completed|TaskStateFilter::Failed|TaskStateFilter::Cancelled));
            let kind = text(&row["kind"], 256)?.and_then(|value| TaskKindFilter::from_wire(&value));
            out.push(TaskRow {
                name: text(&row["name"], 8192)?.unwrap_or_else(|| task_id.clone()),
                id: task_id, session_id: id(row,"session_id")?,
                failure_code: if state == "failed" { text(&row["code"], 256)? } else { None },
                summary: text(&row["summary"], 16_384)?, state,
                duration_ms: if terminal { duration } else { None },
                elapsed_ms: if known_state.is_some() && !terminal { elapsed } else { None },
                started_at_ms: uint(&row["started_at"])?,
                ended_at_ms: if terminal { uint(&row["ended_at"])? } else { None },
                kind,
            });
        }
        Ok(TaskPage { tasks: out, next })
    }

    pub(crate) fn modules(v: &Value) -> Result<Vec<ModuleEntry>, ClientError> {
        v["revision"].as_u64().ok_or(BAD)?;
        let rows = v["modules"].as_array().filter(|r| r.len() <= 1024).ok_or(BAD)?;
        let mut ids = HashSet::new();
        let mut out = Vec::with_capacity(rows.len());
        for row in rows {
            let module_id = id(row, "module_id")?;
            let instance_id = id(row, "instance_id")?;
            if !ids.insert((module_id.clone(), instance_id.clone())) { return Err(BAD); }
            let mut readable=Vec::new();
            let mut page_ids=HashSet::new();
            let online=row["online"].as_bool().ok_or(BAD)?;
            let display=text(&row["display_name"],2048)?;
            let page_titles = if row["pages"].is_null() { vec![] } else {
                row["pages"].as_array().filter(|p| p.len() <= 1024).ok_or(BAD)?.iter().map(|p| {
                    let page_id = id(p, "id")?;
                    if !page_ids.insert(page_id.clone()) { return Err(BAD); }
                    let title=text(&p["title"],2048)?.unwrap_or_else(|| page_id.clone());
                    if online && p["version"].as_u64()==Some(1) && p["requires"].as_array().is_some_and(|r|r.is_empty()) {
                        readable.push(ModulePageRef { module: module_id.clone(), instance: instance_id.clone(), page: page_id,
                            title: title.clone(), display: display.clone().unwrap_or_else(|| module_id.clone()) });
                    }
                    Ok(title)
                }).collect::<Result<Vec<_>, ClientError>>()?
            };
            out.push(ModuleEntry { module_id, instance_id, online: row["online"].as_bool().ok_or(BAD)?,
                title: text(&row["display_name"], 2048)?, version: text(&row["version"], 256)?, page_titles, readable });
        }
        Ok(out)
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        #[test]
        fn preserves_opaque_next_not_a_row_offset() {
            let t=json!({"task_id":"a","session_id":"s","state":"new-state","name":"Read","summary":"summary","duration_ms":12});
            let p=tasks(&json!({"tasks":[t],"next_cursor":"abc.1"})).unwrap();
            assert_eq!(p.tasks[0].state,"new-state");
            assert_eq!(tasks_request(p.next.as_ref(),TaskFilter::default()),json!({"limit":50,"cursor":"abc.1"}));
            assert_eq!(tasks_request(None,TaskFilter::default()),json!({"limit":50}));
            assert!(tasks(&json!({"tasks":[], "next_cursor":"abc"})).is_err());
            assert!(tasks(&json!({"tasks":[]})).is_err());
            assert!(tasks(&json!({"tasks":[t,t],"next_cursor":null})).is_err());
            assert!(tasks(&json!({"tasks":[],"next_cursor":null})).unwrap().tasks.is_empty());
        }
        #[test]
        fn closed_filter_wire_and_exact_detail_types() {
            let filter=TaskFilter {state:Some(TaskStateFilter::Failed),kind:Some(TaskKindFilter::Subagent)};
            assert_eq!(tasks_request(None,filter),json!({"limit":50,"states":["failed"],"kinds":["subagent"]}));
            let mut row=json!({"task_id":"a","session_id":"s","name":"x","state":"failed","summary":"test","code":"FAILED",
                "started_at":2000,"ended_at":3220,"duration_ms":1220,"elapsed_ms":950,"kind":"subagent","message":"NOT projected"});
            let page=tasks(&json!({"tasks":[row],"next_cursor":null})).unwrap();
            let detail=&page.tasks[0];
            assert_eq!((detail.kind,detail.started_at_ms,detail.ended_at_ms,detail.duration_ms,detail.elapsed_ms),
                (Some(TaskKindFilter::Subagent),Some(2000),Some(3220),Some(1220),None));
            row["state"]=json!("running");
            let page=tasks(&json!({"tasks":[row],"next_cursor":null})).unwrap();
            assert_eq!((page.tasks[0].ended_at_ms,page.tasks[0].duration_ms,page.tasks[0].elapsed_ms),(None,None,Some(950)));
            row["started_at"]=json!("today");
            assert!(tasks(&json!({"tasks":[row],"next_cursor":null})).is_err());
        }
        #[test]
        fn keeps_offline_instances_separate_ignores_action_shapes() {
            let a=json!({"module_id":"sample","instance_id":"a","online":false,"display_name":null,"version":"1","pages":[{"id":"p","title":"Info","action":{"tool":"never"}}]});
            let mut b=a.clone(); b["instance_id"]=json!("b");
            let out=modules(&json!({"revision":0,"modules":[a,b]})).unwrap();
            assert_eq!(out.len(),2); assert_eq!(out[0].title,None);
            assert!(!out[0].online); assert_eq!(out[0].page_titles,["Info"]);
            assert!(modules(&json!({"revision":1,"modules":[a,a]})).is_err());
            assert!(modules(&json!({"revision":1,"modules":[{"module_id":"m"}]})).is_err());
            assert!(modules(&json!({"revision":1,"modules":[]})).unwrap().is_empty());
        }
    }
}
