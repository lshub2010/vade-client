//! Deliberate test-only bridge. This crate is not included in a frontend deployment.
use vade_frontend_core::*;
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::JsFuture;

#[wasm_bindgen]
extern "C" {
    #[wasm_bindgen(js_name = rotateFixtureBrowserCookie)]
    fn rotate_fixture_browser_cookie();
}

fn check(result: bool, message: &str) -> Result<(), JsValue> {
    if result { Ok(()) } else { Err(JsValue::from_str(message)) }
}

#[wasm_bindgen]
pub fn http_preview_is_unavailable() -> bool {
    let client = BrowserClient::new();
    client.status().phase == ConnectionPhase::Unavailable && !client.status().capabilities.list_sessions
}

#[wasm_bindgen]
pub async fn run_fixture() -> Result<(), JsValue> {
    let map = |e: ClientError| JsValue::from_str(e.code());
    let client = BrowserClient::new();
    check(client.status().phase == ConnectionPhase::Disconnected, "unexpected phase before pairing")?;
    let phase = client.pair_browser(BrowserPairingCode::new("fixture-once").map_err(map)?).await.map_err(map)?;
    check(phase.phase == ConnectionPhase::Connected && !phase.capabilities.submit_text
        && phase.capabilities.approvals == ApprovalAccess::NoticesOnly, "unearned write/approval capability")?;
    let sessions = client.list_sessions(SessionQuery::default()).await.map_err(map)?;
    check(sessions.sessions.len() == 1 && sessions.sessions[0].id.as_str() == "one", "invalid fixture sessions")?;
    let id = SessionId::new("one").map_err(map)?;
    let thread = client.open_session(id.clone()).await.map_err(map)?;
    check(thread.writable && thread.messages.len() == 1 && thread.messages[0].text == "fixture",
        "invalid named attachment or foreign message exposed")?;
    let _ = JsFuture::from(js_sys::Promise::resolve(&JsValue::UNDEFINED)).await;
    let events = client.drain_events();
    let deltas: Vec<_> = events.iter().filter_map(|e| match e {
        ClientEvent::TextDelta { text, .. } => Some(text.as_str()), _ => None,
    }).collect();
    check(deltas == ["pre", "post"], "notifying snapshot/stream order or session scope violated")?;
    check(events.iter().any(|e| matches!(e, ClientEvent::ApprovalNotices { expires_at_ms, .. }
        if expires_at_ms.len() == 1)), "missing read-only approval notice")?;
    let sent = client.submit_text(Submission::new(id, "once", "真实测试").map_err(map)?).await.map_err(map)?;
    check(sent.turn_id == "sent" && sent.queue_position == 1, "receipt did not come from fixture")?;
    rotate_fixture_browser_cookie();
    check(client.list_sessions(SessionQuery::default()).await == Err(ClientError::PairingChanged),
        "replaced lease did not disable further requests")?;
    client.disconnect().await.map_err(map)?;
    let client = BrowserClient::new();
    client.pair_browser(BrowserPairingCode::new("fixture-fresh").map_err(map)?).await.map_err(map)?;
    check(client.disconnect().await.map_err(map)?.phase == ConnectionPhase::Disconnected,
        "matched lease did not revoke correctly")?;
    Ok(())
}
