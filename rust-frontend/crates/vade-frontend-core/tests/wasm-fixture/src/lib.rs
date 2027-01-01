//! Deliberate test-only bridge. This crate is not included in a frontend deployment.
use vade_frontend_core::*;
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::JsFuture;

#[wasm_bindgen]
extern "C" {
    #[wasm_bindgen(js_name = queueFixtureCloseable)]
    fn queue_fixture_closeable();
    #[wasm_bindgen(js_name = rotateFixtureBrowserCookie)]
    fn rotate_fixture_browser_cookie();
    #[wasm_bindgen(js_name = showFixtureQueue)]
    fn show_fixture_queue();
    #[wasm_bindgen(js_name = dequeueFixtureA)]
    fn dequeue_fixture_a();
    #[wasm_bindgen(js_name = finishFixtureQueueCancel)]
    fn finish_fixture_queue_cancel();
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
    #[wasm_bindgen(js_name = corruptNextGroupReceipt)]
    fn corrupt_next_group_receipt();
    #[wasm_bindgen(js_name = hideFixturePage)]
    fn hide_fixture_page();
}

fn check(result: bool, message: &str) -> Result<(), JsValue> {
    if result { Ok(()) } else { Err(JsValue::from_str(message)) }
}

fn last_queue(events: &[ClientEvent]) -> Option<Vec<QueuedTurn>> {
    events.iter().rev().find_map(|event| match event {
        ClientEvent::QueueAvailability { rows, .. } => Some(rows.clone()),
        _ => None,
    })
}
fn find_token(rows: &[QueuedTurn], turn: &str) -> Result<QueuedCancelTarget, JsValue> {
    rows.iter().find(|row| row.turn_id==turn).and_then(|row| row.cancel.clone())
        .ok_or_else(||JsValue::from_str("missing authoritative queued cancel token"))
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
    let filters = TaskFilter { state:Some(TaskStateFilter::Failed),kind:Some(TaskKindFilter::Subagent) };
    let filtered = client.read_filtered_tasks(None,filters).await.map_err(map)?;
    let failed = filtered.tasks.first().ok_or_else(||JsValue::from_str("missing exact filtered task"))?;
    check(failed.kind==Some(TaskKindFilter::Subagent) && failed.started_at_ms==Some(1000)
        && failed.ended_at_ms==Some(3000) && failed.duration_ms==Some(2000) && failed.elapsed_ms.is_none(),
        "incorrect filtered task metadata")?;
    let cursor=filtered.next.ok_or_else(||JsValue::from_str("filtered opaque cursor missing"))?;
    check(client.read_filtered_tasks(Some(cursor),filters).await.map_err(map)?.tasks.is_empty(),"filtered page must use same exact selectors")?;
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
    let create_group = SessionGroupEdit::Create(SessionGroupName::from_text(" 设计组 ").map_err(map)?);
    check(client.edit_session_group(id.clone(), create_group.clone()).await == Err(ClientError::ReadOnlySession),
        "group creation was sent before a confirmed writable attachment")?;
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
    check(client.edit_session_group(SessionId::new("other").map_err(map)?, create_group.clone()).await == Err(ClientError::ReadOnlySession),
        "an unrelated selected session was used as a group mutation grant")?;
    let fake = SessionGroup { id: SessionGroupId::new("out-of-scope").map_err(map)?, name:"fake".into(), session_count:0 };
    check(client.edit_session_group(id.clone(), SessionGroupEdit::rename(&fake, SessionGroupName::from_text("外部").map_err(map)?)).await
        == Err(ClientError::NotFound), "unobserved group was written")?;
    let after_create = client.edit_session_group(id.clone(), create_group.clone()).await.map_err(map)?;
    let created = after_create.iter().find(|row| row.name=="设计组").ok_or_else(||JsValue::from_str("created group not confirmed by refetch"))?;
    check(client.edit_session_group(id.clone(), create_group).await==Err(ClientError::NotFound),
        "duplicate creation was sent after fresh catalog")?;
    let after_rename = client.edit_session_group(id.clone(), SessionGroupEdit::rename(created, SessionGroupName::from_text("发布组").map_err(map)?))
        .await.map_err(map)?;
    let renamed = after_rename.iter().find(|row| row.name=="发布组" && row.id==created.id)
        .ok_or_else(||JsValue::from_str("updated group not confirmed by refetch"))?;
    check(client.edit_session_group(id.clone(), SessionGroupEdit::rename(created, SessionGroupName::from_text("过时").map_err(map)?))
        .await==Err(ClientError::NotFound), "stale visible name wrote to newly changed group")?;
    corrupt_next_group_receipt();
    check(client.edit_session_group(id.clone(), SessionGroupEdit::rename(renamed, SessionGroupName::from_text("待核对").map_err(map)?))
        .await==Err(ClientError::OutcomeUnknown), "unscoped group receipt was trusted")?;
    let reviewed = client.session_groups().await.map_err(map)?;
    check(reviewed.iter().any(|row| row.name=="待核对" && row.id==renamed.id), "explicit review did not refetch group catalog")?;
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
    show_fixture_queue();
    let _ = JsFuture::from(js_sys::Promise::resolve(&JsValue::UNDEFINED)).await;
    let first = last_queue(&client.drain_events()).ok_or_else(||JsValue::from_str("no queue delivery"))?;
    check(first.iter().map(|row|row.turn_id.as_str()).collect::<Vec<_>>() == ["queue-a","queue-b"],
        "foreign offer entered our queue")?;
    let old_a = find_token(&first,"queue-a")?;
    let old_b = find_token(&first,"queue-b")?;
    dequeue_fixture_a();
    let _ = JsFuture::from(js_sys::Promise::resolve(&JsValue::UNDEFINED)).await;
    let current = last_queue(&client.drain_events()).ok_or_else(||JsValue::from_str("no dequeue update"))?;
    check(current.len() == 1 && current[0].turn_id == "queue-b" && current[0].position == 1,
        "stale queued frame resurrected running A")?;
    check(client.cancel_queued_turn(old_a).await == Err(ClientError::NotFound)
        && client.cancel_queued_turn(old_b).await == Err(ClientError::NotFound),
        "stale token could target a different queue revision")?;
    let exact_b = find_token(&current,"queue-b")?;
    client.cancel_queued_turn(exact_b.clone()).await.map_err(map)?;
    check(client.cancel_queued_turn(exact_b).await == Err(ClientError::NotFound), "duplicate cancel escaped")?;
    check(!client.drain_events().iter().any(|e|matches!(e,ClientEvent::TurnFinished{state:MessageState::Cancelled,..})),
        "ack fabricated terminal cancellation")?;
    finish_fixture_queue_cancel();
    let _ = JsFuture::from(js_sys::Promise::resolve(&JsValue::UNDEFINED)).await;
    let terminal = client.drain_events();
    check(terminal.iter().any(|e|matches!(e,ClientEvent::TurnFinished{turn_id,state:MessageState::Cancelled,..} if turn_id=="queue-b")),
        "matching terminal cancellation was not delivered")?;
    let fresh = last_queue(&terminal).ok_or_else(||JsValue::from_str("missing remaining queue"))?;
    let race = find_token(&fresh,"race-running")?;
    check(client.cancel_queued_turn(race.clone()).await == Err(ClientError::InvalidArgument)
        && client.cancel_queued_turn(race).await == Err(ClientError::NotFound),
        "queue-to-running race was treated as a stop or retried")?;
    let unknown = find_token(&fresh,"uncertain")?;
    check(client.cancel_queued_turn(unknown.clone()).await == Err(ClientError::OutcomeUnknown)
        && client.cancel_queued_turn(unknown).await == Err(ClientError::NotFound),
        "missing exact ack was treated as success or retried")?;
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
    check(client.edit_session_group(readonly.clone(), SessionGroupEdit::Create(SessionGroupName::from_text("只读组").map_err(map)?))
        .await==Err(ClientError::ReadOnlySession), "read-only attachment emitted a group write")?;
    let view = last_queue(&client.drain_events()).ok_or_else(||JsValue::from_str("missing read-only queue"))?;
    check(view.len() == 1 && view[0].turn_id == "readonly-pending" && view[0].cancel.is_none(),
        "read-only watcher received a cancel token")?;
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
    check(client.session_close_target(&readonly).is_none(), "read-only attachment offered session close")?;
    check(client.set_session_model(readonly, change).await == Err(ClientError::ReadOnlySession),
        "closed/read-only session emitted a model mutation")?;
    client.open_session(id.clone()).await.map_err(map)?;
    let view = last_queue(&client.drain_events()).ok_or_else(||JsValue::from_str("missing reattach queue"))?;
    let old_lease = find_token(&view,"lease-only")?;
    rotate_fixture_browser_cookie();
    check(client.cancel_queued_turn(old_lease).await == Err(ClientError::PairingChanged),
        "replaced browser lease did not disable queue cancellation")?;
    check(client.set_session_model(id, SessionModelChange::clear()).await.is_err(),
        "replaced lease did not disable the model write")?;
    client.disconnect().await.map_err(map)?;
    let client = BrowserClient::new();
    client.pair_browser(BrowserPairingCode::new("fixture-fresh").map_err(map)?).await.map_err(map)?;
    let closeable = SessionId::new("closeable").map_err(map)?;
    client.open_session(closeable.clone()).await.map_err(map)?;
    let stale = client.session_close_target(&closeable).ok_or_else(||JsValue::from_str("idle snapshot did not witness close"))?;
    queue_fixture_closeable();
    let _ = JsFuture::from(js_sys::Promise::resolve(&JsValue::UNDEFINED)).await;
    check(client.close_session(stale).await == Err(ClientError::NotFound), "now-queued session sent close")?;
    client.open_session(closeable.clone()).await.map_err(map)?;
    let first = client.session_close_target(&closeable).ok_or_else(||JsValue::from_str("missing fresh idle target"))?;
    check(client.close_session(first.clone()).await == Err(ClientError::InvalidArgument), "Core active guard did not deny close")?;
    check(client.close_session(first).await == Err(ClientError::NotFound), "same close attempted again without review")?;
    client.open_session(closeable.clone()).await.map_err(map)?;
    let confirmed = client.session_close_target(&closeable).ok_or_else(||JsValue::from_str("missing reviewed target"))?;
    let closed = client.close_session(confirmed.clone()).await.map_err(map)?;
    check(closed.closed && !closed.writable && closed.messages.len() == 1 && closed.messages[0].text == "close history",
        "closed readback was not retained or attributed correctly")?;
    check(client.session_close_target(&closeable).is_none() && client.close_session(confirmed).await == Err(ClientError::NotFound),
        "closed session still offered write")?;
    let uncertain = SessionId::new("close-not-sure").map_err(map)?;
    client.open_session(uncertain.clone()).await.map_err(map)?;
    let unclear = client.session_close_target(&uncertain).ok_or_else(||JsValue::from_str("missing uncertain fixture target"))?;
    check(client.close_session(unclear.clone()).await == Err(ClientError::OutcomeUnknown),
        "malformed close receipt looked confirmed")?;
    check(client.session_close_target(&uncertain).is_none() && client.close_session(unclear).await == Err(ClientError::NotFound),
        "unknown close could be retried without an explicit reattach")?;
    check(client.open_session(uncertain).await.map_err(map)?.writable, "explicit review did not restore the genuinely open session")?;
    check(client.disconnect().await.map_err(map)?.phase == ConnectionPhase::Disconnected,
        "matched lease did not revoke correctly")?;
    Ok(())
}
