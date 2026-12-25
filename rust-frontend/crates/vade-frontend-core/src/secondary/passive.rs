//! A fixed, passive projection of C-19 v1. Never evaluate module markup,
//! actions, icons, links, forms, templates or external resources.
use crate::ClientError;
use super::PassivePage;
use serde_json::Value;

const BAD: ClientError = ClientError::ProtocolMismatch;
enum Piece { Text(String), State(Vec<String>) }
pub(crate) struct Plan { pieces: Vec<Piece>, partial: bool }

fn safe_path(path:&str)->Option<Vec<String>> {
    let mut names=path.strip_prefix("page.state.")?.split('.').collect::<Vec<_>>();
    if names.len()!=1 || names.iter().any(|s| s.is_empty() || s.len()>32
        || !s.bytes().all(|c| c.is_ascii_lowercase()||c.is_ascii_digit()||c==b'_')
        || ["pass","secret","token","credential","cookie","csrf","key","auth"].iter().any(|word|s.contains(word))) { return None; }
    Some(names.drain(..).map(str::to_owned).collect())
}

fn safe_text(s: &str) -> Option<String> {
    ((!s.trim().is_empty()) && s.chars().count()<=4096
        && !s.chars().any(|c| c.is_control() && !matches!(c,'\n'|'\t'))).then(||s.to_owned())
}

pub(crate) fn plan(reply:&Value)->Result<Plan,ClientError> {
    let hash=reply["sha256"].as_str().filter(|s|s.len()==64 && s.bytes().all(|c|c.is_ascii_hexdigit())).ok_or(BAD)?;
    let _=hash; // Core validates the manifest's digest for referenced schemas.
    let schema=reply.get("schema").filter(|s|s.is_object()).ok_or(BAD)?;
    if schema.to_string().len()>64*1024 { return Err(BAD); }
    let mut plan=Plan{pieces:vec![],partial:false};
    let mut count=0;
    visit(schema,1,&mut count,&mut plan)?;
    Ok(plan)
}
fn visit(node:&Value, depth:usize, count:&mut usize, plan:&mut Plan)->Result<(),ClientError> {
    *count+=1;
    if depth>8 || *count>256 || !node.is_object() { return Err(BAD); }
    // Conditional or interactive nodes cannot reveal their contents in this reader.
    match node.get("visible") { None|Some(Value::Bool(true))=>(),Some(Value::Bool(false))=>return Ok(()),Some(_)=>{plan.partial=true;return Ok(())} }
    if node.get("on").is_some() { plan.partial=true;return Ok(()) }
    match node["type"].as_str().ok_or(BAD)? {
        "column"|"row"|"component" if node["type"]!="component" || node["component"]=="Card" => {
            let children=match node.get("children") {
                Some(v)=>v.as_array().filter(|c|c.len()<=32).ok_or(BAD)?,
                None=>return Ok(()),
            };
            for child in children { visit(child,depth+1,count,plan)?; }
        }
        "text" => {
            if node.get("children").is_some() { return Err(BAD); }
            let raw=node.get("data_ref").or_else(||node["props"]["text"].get("bind"));
            if let Some(value)=raw {
                if let Some(path)=value.as_str().and_then(safe_path) { plan.pieces.push(Piece::State(path)); }
                else { plan.partial=true; }
            } else if let Some(s)=node["props"]["text"].as_str() {
                if let Some(s)=safe_text(s) { plan.pieces.push(Piece::Text(s)); }
                else if !s.is_empty() { plan.partial=true; }
            } else {plan.partial=true}
        }
        _ => plan.partial=true,
    }
    Ok(())
}
impl Plan {
    pub(crate) fn needs_state(&self)->bool { self.pieces.iter().any(|p|matches!(p,Piece::State(_))) }
    pub(crate) fn render(self,state:Option<&Value>)->Result<PassivePage,ClientError> {
        let root=if self.needs_state() {
            let r=state.ok_or(BAD)?;
            r["rev"].as_u64().ok_or(BAD)?;
            let v=r.get("state").filter(|v|v.is_object()).ok_or(BAD)?;
            let entries=v.as_object().ok_or(BAD)?;
            if entries.len()>64 || v.to_string().len()>8*1024 || entries.iter().any(|(k,value)|
                k.is_empty() || k.len()>32 || !k.bytes().all(|c|c.is_ascii_lowercase()||c.is_ascii_digit()||c==b'_')
                || value.is_array() || value.is_object()
            ) {return Err(BAD)} Some(v)
        } else {None};
        let mut lines=vec![]; let mut partial=self.partial; let mut bytes=0usize;
        for piece in self.pieces {
            let s=match piece {
                Piece::Text(s)=>Some(s),
                Piece::State(path)=>{
                    let leaf=path.iter().try_fold(root.ok_or(BAD)?,|v,k|v.get(k));
                    match leaf {
                        Some(Value::String(s))=>safe_text(s),
                        Some(Value::Number(n))=>Some(n.to_string()),
                        Some(Value::Bool(b))=>Some(b.to_string()),
                        _=>None,
                    }
                }
            };
            if let Some(s)=s {
                bytes=bytes.saturating_add(s.len()); if bytes>64*1024{return Err(BAD)}
                lines.push(s);
            } else {partial=true;}
        }
        Ok(PassivePage{lines,unsupported_parts:partial})
    }
}

#[cfg(test)] mod tests {
    use super::*; use serde_json::json;
    fn wrap(nodes:Value)->Value {json!({"sha256":"1".repeat(64),"schema":nodes})}
    #[test] fn precise_visible_public_text_only() {
        let p=plan(&wrap(json!({"type":"column","children":[
            {"type":"text","props":{"text":"<img src=x>"}},
            {"type":"text","data_ref":"page.state.count"},
            {"type":"text","data_ref":"page.state.token"},
            {"type":"text","visible":false,"props":{"text":"hidden"}},
            {"type":"component","component":"Button","on":{"click":{"kind":"tools/call"}}},
            {"type":"text","visible":{"bind":"page.state.show"},"props":{"text":"conditional"}}
        ]}))).unwrap();
        assert!(p.needs_state());
        let body=p.render(Some(&json!({"rev":1,"state":{"count":42,"token":"private","unused":"private"}}))).unwrap();
        assert_eq!(body.lines,["<img src=x>","42"]);assert!(body.unsupported_parts);
    }
    #[test] fn no_requests_for_unsupported_bindings_or_controls() {
        let r=plan(&wrap(json!({"type":"text","data_ref":"page.state.api_key"}))).unwrap();
        assert!(!r.needs_state());assert!(r.render(None).unwrap().lines.is_empty());
        assert!(plan(&wrap(json!({"type":"row","children":vec![json!({"type":"text","props":{"text":"x"}});33]}))).is_err());
    }
}
