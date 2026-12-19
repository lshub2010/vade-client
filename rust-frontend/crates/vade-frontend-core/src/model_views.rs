//! Read-only projections of the pinned Core catalog, model resolution and token ledger.
use crate::SessionId;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ModelSource { Session, Global, Priority, None }

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ModelChoice {
    pub model_id: Option<String>,
    pub source: ModelSource,
    pub resolved: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ModelSummary {
    pub id: String,
    pub provider: String,
    pub display_name: String,
    pub input_modalities: Option<Vec<String>>,
    pub max_image_bytes: Option<u64>,
    pub max_image_px: Option<u64>,
    pub max_images_per_turn: Option<u64>,
    pub context_window: Option<u64>,
    pub supports_tools: Option<bool>,
    pub priority: i64,
    pub available: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ModelCatalog {
    pub revision: u64,
    pub models: Vec<ModelSummary>,
    pub default_model: ModelChoice,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BudgetState { Off, Ok, Warn, Exceeded }

#[derive(Clone, Debug, PartialEq)]
pub struct SessionUsage {
    pub session: SessionId,
    pub prompt_tokens: u64,
    pub completion_tokens: u64,
    pub chat_tokens: u64,
    pub aux_tokens: u64,
    pub aux_calls: u64,
    pub total_tokens: u64,
    pub turns: u64,
    pub partial_turns: u64,
    pub by_model: Vec<ModelUsage>,
    pub day: UsageDay,
    pub budget: SessionBudget,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ModelUsage {
    pub model_id: Option<String>,
    pub total_tokens: u64,
    pub turns: u64,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct UsageDay {
    pub utc_date: String,
    pub core_total_tokens: u64,
    pub core_limit: u64,
    pub session_tokens: u64,
    pub state: BudgetState,
}

#[derive(Clone, Debug, PartialEq)]
pub struct SessionBudget {
    pub limit: u64,
    pub used: u64,
    pub ratio: Option<f64>,
    pub state: BudgetState,
    pub enforced: bool,
}

#[cfg(feature = "web")]
#[cfg_attr(not(any(target_arch = "wasm32", test)), allow(dead_code))]
pub(crate) mod decode {
    use super::*;
    use crate::ClientError;
    use serde_json::Value;
    use std::collections::HashSet;

    const BAD: ClientError = ClientError::ProtocolMismatch;
    const MAX_ROWS: usize = 1024;

    fn bounded(s: &Value, limit: usize) -> Result<String, ClientError> {
        let s = s.as_str().ok_or(BAD)?;
        if s.trim().is_empty() || s.len() > limit || s.chars().any(char::is_control) {
            return Err(BAD);
        }
        Ok(s.to_string())
    }
    fn rows(val: &Value) -> Result<&[Value], ClientError> {
        let rows = val.as_array().ok_or(BAD)?;
        if rows.len() > MAX_ROWS { return Err(BAD); }
        Ok(rows)
    }
    fn nullable<T>(val: &Value, field: &str, decode: impl FnOnce(&Value) -> Result<T, ClientError>) -> Result<Option<T>, ClientError> {
        let val = val.get(field).ok_or(BAD)?;
        if val.is_null() { Ok(None) } else { decode(val).map(Some) }
    }
    fn uint(val: &Value) -> Result<u64, ClientError> { val.as_u64().ok_or(BAD) }
    fn boolean(val: &Value) -> Result<bool, ClientError> { val.as_bool().ok_or(BAD) }

    pub(crate) fn choice(val: &Value) -> Result<ModelChoice, ClientError> {
        let model_id = nullable(val, "model_id", |v| bounded(v, 512))?;
        let source = match val["source"].as_str() {
            Some("session") => ModelSource::Session,
            Some("global") => ModelSource::Global,
            Some("priority") => ModelSource::Priority,
            Some("none") => ModelSource::None,
            _ => return Err(BAD),
        };
        let resolved = boolean(&val["resolved"])?;
        if resolved && model_id.is_none() { return Err(BAD); }
        Ok(ModelChoice { model_id, source, resolved })
    }

    pub(crate) fn catalog(val: &Value) -> Result<ModelCatalog, ClientError> {
        // The client always requests a complete page. An unsolicited not_modified
        // is an error, never an authoritative empty catalog.
        if boolean(&val["not_modified"])? { return Err(BAD); }
        let mut seen = HashSet::new();
        let models = rows(&val["models"])?.iter().map(|row| {
            let id = bounded(&row["id"], 512)?;
            if !seen.insert(id.clone()) { return Err(BAD); }
            let input_modalities = nullable(row, "input_modalities", |v| {
                let modes = rows(v)?;
                if modes.len() > 32 { return Err(BAD); }
                modes.iter().map(|x| bounded(x, 64)).collect()
            })?;
            Ok(ModelSummary {
                id,
                provider: bounded(&row["provider"], 256)?,
                display_name: bounded(&row["display_name"], 512)?,
                input_modalities,
                max_image_bytes: nullable(row, "max_image_bytes", uint)?,
                max_image_px: nullable(row, "max_image_px", uint)?,
                max_images_per_turn: nullable(row, "max_images_per_turn", uint)?,
                context_window: nullable(row, "context_window", uint)?,
                supports_tools: nullable(row, "supports_tools", boolean)?,
                priority: row["priority"].as_i64().ok_or(BAD)?,
                available: boolean(&row["available"])?,
            })
        }).collect::<Result<Vec<_>, ClientError>>()?;
        Ok(ModelCatalog { revision: uint(&val["revision"])?, models, default_model: choice(&val["default"])? })
    }

    fn budget_state(val: &Value) -> Result<BudgetState, ClientError> {
        match val.as_str() {
            Some("off") => Ok(BudgetState::Off), Some("ok") => Ok(BudgetState::Ok),
            Some("warn") => Ok(BudgetState::Warn), Some("exceeded") => Ok(BudgetState::Exceeded),
            _ => Err(BAD),
        }
    }

    fn utc_date(val: &Value) -> Result<String, ClientError> {
        let date = val.as_str().ok_or(BAD)?;
        let bytes = date.as_bytes();
        if bytes.len() != 10 || bytes[4] != b'-' || bytes[7] != b'-'
            || bytes.iter().enumerate().any(|(i, b)| i != 4 && i != 7 && !b.is_ascii_digit()) {
            return Err(BAD);
        }
        let y: u16 = date[..4].parse().map_err(|_| BAD)?;
        let m: u8 = date[5..7].parse().map_err(|_| BAD)?;
        let d: u8 = date[8..].parse().map_err(|_| BAD)?;
        let max = match m {
            4 | 6 | 9 | 11 => 30, 2 if y.is_multiple_of(4) && (!y.is_multiple_of(100) || y.is_multiple_of(400)) => 29,
            2 => 28, 1..=12 => 31, _ => return Err(BAD),
        };
        if y == 0 || d == 0 || d > max { return Err(BAD); }
        Ok(date.to_string())
    }

    pub(crate) fn usage(val: &Value, expected: &SessionId) -> Result<SessionUsage, ClientError> {
        if val["session_id"].as_str() != Some(expected.as_str()) { return Err(BAD); }
        let chat = &val["chat"];
        let aux = &val["aux"];
        let total_tokens = uint(&val["total_tokens"])?;
        let chat_tokens = uint(&chat["total_tokens"])?;
        let aux_tokens = uint(&aux["total_tokens"])?;
        let turns = uint(&chat["turns"])?;
        let partial_turns = uint(&chat["partial_turns"])?;
        if chat_tokens.checked_add(aux_tokens) != Some(total_tokens) || partial_turns > turns { return Err(BAD); }
        let by_model = rows(&val["by_model"])?.iter().map(|row| {
            Ok(ModelUsage { model_id: nullable(row, "model_id", |x| bounded(x, 512))?,
                total_tokens: uint(&row["total_tokens"])?, turns: uint(&row["turns"])? })
        }).collect::<Result<Vec<_>, ClientError>>()?;

        let day = &val["day"];
        let budget = &val["budget"];
        if budget["scope"].as_str() != Some("session") { return Err(BAD); }
        let limit = uint(&budget["limit"])?;
        let budget_state_value = budget_state(&budget["state"])?;
        let ratio = nullable(budget, "ratio", |x| x.as_f64().filter(|r| r.is_finite() && *r >= 0.).ok_or(BAD))?;
        if (limit == 0) != ratio.is_none() || (limit == 0) != (budget_state_value == BudgetState::Off) { return Err(BAD); }
        let enforced = boolean(&budget["enforced"])?;
        if enforced && budget_state_value != BudgetState::Exceeded { return Err(BAD); }
        Ok(SessionUsage {
            session: expected.clone(),
            prompt_tokens: uint(&chat["prompt_tokens"])?,
            completion_tokens: uint(&chat["completion_tokens"])?,
            chat_tokens, aux_tokens, aux_calls: uint(&aux["calls"])?,
            total_tokens, turns, partial_turns, by_model,
            day: UsageDay { utc_date: utc_date(&day["day"])?, core_total_tokens: uint(&day["core_total_tokens"])?,
                core_limit: uint(&day["core_limit"])?, session_tokens: uint(&day["session_tokens"])?,
                state: budget_state(&day["state"])? },
            budget: SessionBudget { limit, used: uint(&budget["used"])?, ratio,
                state: budget_state_value, enforced },
        })
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use serde_json::json;

        #[test]
        fn full_catalog_preserves_unknown_and_offline_without_erasing_cache() {
            let data = json!({"revision":8,"not_modified":false,"models":[
                {"id":"builtin/read-only-fixture","provider":"builtin","display_name":"合成模型",
                 "available":false,"priority":-1,"input_modalities":null,"supports_tools":false,
                 "max_image_bytes":null,"max_image_px":null,"max_images_per_turn":null,"context_window":null}
            ],"default":{"model_id":null,"source":"none","resolved":false}});
            let read = catalog(&data).unwrap();
            assert_eq!((read.models[0].input_modalities.clone(), read.models[0].supports_tools, read.models[0].available), (None, Some(false), false));
            assert_eq!(catalog(&json!({"revision":8,"not_modified":true,"models":null})), Err(BAD));
            assert!(!choice(&json!({"model_id":"module/offline","source":"session","resolved":false})).unwrap().resolved);
            assert!(choice(&json!({"model_id":null,"source":"none","resolved":true})).is_err());
        }

        fn ledger() -> Value {
            json!({"session_id":"session-a","chat":{"prompt_tokens":9,"completion_tokens":12,"total_tokens":21,"turns":2,"partial_turns":1},
                "aux":{"total_tokens":4,"calls":1},"total_tokens":25,"by_model":[{"model_id":null,"total_tokens":21,"turns":2}],
                "day":{"day":"2026-12-19","core_total_tokens":29,"session_tokens":25,"core_limit":0,"state":"off"},
                "budget":{"scope":"session","limit":0,"used":21,"ratio":null,"state":"off","enforced":false}})
        }

        #[test]
        fn usage_verifies_echo_and_totals_without_guessing_aux_budget() {
            let id = SessionId::new("session-a").unwrap();
            let mut data = ledger();
            let read = usage(&data, &id).unwrap();
            assert_eq!((read.total_tokens,read.budget.used,read.partial_turns), (25,21,1));
            assert_eq!(usage(&data, &SessionId::new("session-b").unwrap()), Err(BAD));
            data["total_tokens"] = json!(24);
            assert_eq!(usage(&data, &id), Err(BAD));
            data["chat"]["total_tokens"] = json!(u64::MAX);
            assert_eq!(usage(&data, &id), Err(BAD));
        }

        #[test]
        fn budget_and_utc_day_are_not_synthesized() {
            let id = SessionId::new("session-a").unwrap();
            let mut data = ledger();
            data["day"]["day"] = json!("2026-02-29");
            assert_eq!(usage(&data, &id), Err(BAD));
            data["day"]["day"] = json!("2028-02-29");
            data["budget"]["ratio"] = json!(0);
            assert_eq!(usage(&data, &id), Err(BAD));
            data["budget"]["ratio"] = Value::Null;
            assert!(usage(&data, &id).is_ok());
        }
    }
}
