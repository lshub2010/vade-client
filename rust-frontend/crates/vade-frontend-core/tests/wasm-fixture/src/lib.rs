//! Deliberate test-only bridge. This crate is not included in a frontend deployment.
use vade_frontend_core::*;
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::JsFuture;

#[wasm_bindgen]
extern "C" {
    #[wasm_bindgen(js_name = rotateFixtureBrowserCookie)]
    fn rotate_fixture_browser_cookie();
    #[wasm_bindgen(js_name = showFixtureStopTurn)]
    fn show_fixture_stop_turn();
    #[wasm_bindgen(js_name = finishFixtureStopTurn)]
    fn finish_fixture_stop_turn();
    #[wasm_bindgen(js_name = holdNextFixtureTaskRead)]
    fn hold_next_task_read();
    #[wasm_bindgen(js_name = releaseHeldFixtureTaskRead)]
    fn release_held_task_read();
    #[wasm_bindgen(js_name = modelUnavailableOnNextCatalog)]
    fn model_unavailable_on_next_catalog();
    #[wasm_bindgen(js_name = corruptNextModelReceipt)]
    fn corrupt_next_model_receipt();
    #[wasm_bindgen(js_name = hideFixturePage)]
    fn hide_fixture_page();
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
    // A routed page unmounting mid-read must release only that read's pending
    // slot. Its eventual reply cannot satisfy or retire the next request.
    hold_next_task_read();
    {
        let mut abandoned = client.read_tasks(None);
        let mut cx = std::task::Context::from_waker(std::task::Waker::noop());
        check(abandoned.as_mut().poll(&mut cx).is_pending(), "unmounted read not in flight")?;
    }
    let mut replacement = client.read_tasks(None);
    {
        let mut cx = std::task::Context::from_waker(std::task::Waker::noop());
        check(replacement.as_mut().poll(&mut cx).is_pending(), "abandoned read blocked next request")?;
    }
    release_held_task_read();
    let first = replacement.await.map_err(map)?;
    check(first.tasks.len() == 1 && first.tasks[0].state == "waiting_approval", "incorrect task status")?;
    let next = first.next.ok_or_else(|| JsValue::from_str("lost opaque task cursor"))?;
    let tail = client.read_tasks(Some(next)).await.map_err(map)?;
    check(tail.tasks.is_empty() && tail.next.is_none(), "terminal task page")?;
    let modules = client.read_modules().await.map_err(map)?;
    check(modules.len()==2 && !modules[0].online && modules[0].readable.is_empty()
        && modules[0].page_titles == ["Info"] && modules[1].readable.len()==1, "incorrect module visibility")?;
    let open = modules[1].readable[0].clone();
    let page = client.read_module_page(open.clone()).await.map_err(map)?;
    check(page.lines == ["Visible text","42"] && page.unsupported_parts, "unsafe or missing passive page output")?;
    hide_fixture_page();
    check(client.read_module_page(open).await==Err(ClientError::PermissionDenied),
        "disappeared page was probed instead of refusing selection")?;
    let sessions = client.list_sessions(SessionQuery::default()).await.map_err(map)?;
    check(sessions.sessions.len() == 1 && sessions.sessions[0].id.as_str() == "one", "invalid fixture sessions")?;
    let id = SessionId::new("one").map_err(map)?;
    let group = SessionGroupId::new("group-one").map_err(map)?;
    let groups = client.session_groups().await.map_err(map)?;
    check(groups.len() == 1 && groups[0].id == group && groups[0].session_count == 1,
        "wrong group projection")?;
    let query = SearchRequest::new("测试", 0).map_err(map)?;
    let found = client.search_sessions(query).await.map_err(map)?;
    check(found.total == 1 && found.next_offset.is_none() && found.hits[0].id == id,
        "wrong search projection")?;
    check(client.edit_session(id.clone(), SessionEdit::Pin(true)).await == Err(ClientError::ReadOnlySession),
        "catalog row pretended to authorize metadata write")?;
    check(client.set_session_model(id.clone(), SessionModelChange::clear()).await == Err(ClientError::ReadOnlySession),
        "a session-list row cannot authorize a model write")?;
    let thread = client.open_session(id.clone()).await.map_err(map)?;
    let foreign = SessionId::new("other").map_err(map)?;
    check(client.edit_session(foreign, SessionEdit::Archive(true)).await == Err(ClientError::ReadOnlySession),
        "unattached record received metadata write")?;
    client.edit_session(id.clone(), SessionEdit::Rename(SessionTitle::from_text("重命名").map_err(map)?)).await.map_err(map)?;
    client.edit_session(id.clone(), SessionEdit::Pin(true)).await.map_err(map)?;
    client.edit_session(id.clone(), SessionEdit::Archive(false)).await.map_err(map)?;
    client.edit_session(id.clone(), SessionEdit::AssignGroup(Some(group))).await.map_err(map)?;
    client.edit_session(id.clone(), SessionEdit::AssignGroup(None)).await.map_err(map)?;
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
    let sent = client.submit_text(Submission::new(id.clone(), "once", "真实测试").map_err(map)?).await.map_err(map)?;
    check(sent.turn_id == "sent" && sent.queue_position == 1, "receipt did not come from fixture")?;
    // A successful submit or text delta never creates an interrupt offer.
    check(!client.drain_events().iter().any(|e|matches!(e,ClientEvent::StopAvailability{target:Some(_),..})),
          "a submit acknowledgement or text delta created stop authority")?;
    show_fixture_stop_turn();
    let _ = JsFuture::from(js_sys::Promise::resolve(&JsValue::UNDEFINED)).await;
    let witnessed = client.drain_events().into_iter().find_map(|e|match e {
        ClientEvent::StopAvailability {target:Some(t),..}=>Some(t), _=>None,
    }).ok_or_else(||JsValue::from_str("missing authoritative turn.started witness"))?;
    check(witnessed.session_id().as_str()=="one" && witnessed.turn_id()=="running-a","incorrect targeted turn")?;
    client.stop_generation(witnessed.clone()).await.map_err(map)?;
    check(client.stop_generation(witnessed.clone()).await==Err(ClientError::NotFound),"duplicate explicit request was not suppressed")?;
    finish_fixture_stop_turn();
    let _ = JsFuture::from(js_sys::Promise::resolve(&JsValue::UNDEFINED)).await;
    check(client.stop_generation(witnessed).await==Err(ClientError::NotFound),"stale A was permitted to stop current B")?;
    let catalog = client.list_models().await.map_err(map)?;
    check(SessionModelChange::select(&catalog, "sample/offline") == Err(ClientError::NotFound),
        "offline catalog entry offered an override")?;
    let change = SessionModelChange::select(&catalog, "sample/second").map_err(map)?;
    model_unavailable_on_next_catalog();
    check(client.set_session_model(id.clone(), change.clone()).await == Err(ClientError::NotFound),
        "stale model picker skipped the live catalog recheck")?;
    check(client.set_session_model(SessionId::new("other").map_err(map)?, change.clone()).await == Err(ClientError::ReadOnlySession),
        "a different session received an override")?;
    let chosen = client.set_session_model(id.clone(), change.clone()).await.map_err(map)?;
    check(chosen.model_id.as_deref() == Some("sample/second") && chosen.source == ModelSource::Session,
        "the confirmed model was not read back")?;
    let cleared = client.set_session_model(id.clone(), SessionModelChange::clear()).await.map_err(map)?;
    check(cleared.model_id.as_deref() == Some("sample/default") && cleared.source == ModelSource::Global,
        "clearing did not show the actual server default")?;
    corrupt_next_model_receipt();
    check(client.set_session_model(id.clone(), change.clone()).await == Err(ClientError::OutcomeUnknown),
        "wrong next-turn receipt treated as success")?;
    let readonly = SessionId::new("readonly").map_err(map)?;
    let read_thread = client.open_session(readonly.clone()).await.map_err(map)?;
    check(!read_thread.writable, "closed fixture acquired write permission")?;
    check(read_thread.messages.len() == 1
        && read_thread.messages[0].text == "before\nafter"
        && read_thread.messages[0].display_parts == [
            TranscriptPart::Text("before".into()),
            TranscriptPart::Attachment(AttachmentMetadata {
                kind: AttachmentKind::Image, name: "<literal>.png".into(), size: 1536,
            }),
            TranscriptPart::Text("after".into()),
        ], "passive attachment metadata not limited to the authorized ordered history")?;
    check(client.session_model(readonly.clone()).await.map_err(map)?.source == ModelSource::Global,
        "read-only viewer could not read its model")?;
    check(client.set_session_model(readonly, change).await == Err(ClientError::ReadOnlySession),
        "closed/read-only session emitted a model mutation")?;
    client.open_session(id.clone()).await.map_err(map)?;
    rotate_fixture_browser_cookie();
    check(client.set_session_model(id, SessionModelChange::clear()).await == Err(ClientError::PairingChanged),
        "replaced lease did not disable the model write")?;
    client.disconnect().await.map_err(map)?;
    let client = BrowserClient::new();
    client.pair_browser(BrowserPairingCode::new("fixture-fresh").map_err(map)?).await.map_err(map)?;
    check(client.disconnect().await.map_err(map)?.phase == ConnectionPhase::Disconnected,
        "matched lease did not revoke correctly")?;
    Ok(())
}
