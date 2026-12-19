//! Minimal data-only results from the paired Core. No tool invocation, URLs,
//! credentials, raw log content or module-defined action/state objects are projected.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TaskCursor(String);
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

    pub(crate) fn tasks_request(cursor: Option<&TaskCursor>) -> Value {
        match cursor {
            Some(c) => json!({"limit":PAGE, "cursor":c.0}),
            None => json!({"limit":PAGE}),
        }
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
            let millis = match row.get("duration_ms") {
                Some(v) if !v.is_null() => Some(v.as_u64().ok_or(BAD)?),
                _ => None,
            };
            let state = id(row, "state")?;
            out.push(TaskRow {
                name: text(&row["name"], 8192)?.unwrap_or_else(|| task_id.clone()),
                id: task_id, session_id: id(row,"session_id")?,
                failure_code: if state == "failed" { text(&row["code"], 256)? } else { None },
                summary: text(&row["summary"], 16_384)?, state, duration_ms: millis,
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
            assert_eq!(tasks_request(p.next.as_ref()),json!({"limit":50,"cursor":"abc.1"}));
            assert_eq!(tasks_request(None),json!({"limit":50}));
            assert!(tasks(&json!({"tasks":[], "next_cursor":"abc"})).is_err());
            assert!(tasks(&json!({"tasks":[]})).is_err());
            assert!(tasks(&json!({"tasks":[t,t],"next_cursor":null})).is_err());
            assert!(tasks(&json!({"tasks":[],"next_cursor":null})).unwrap().tasks.is_empty());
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
