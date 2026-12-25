use std::task::{Context, Poll, Waker};
use vade_frontend_core::*;

fn sid(s: &str) -> SessionId {
    SessionId::new(s).unwrap()
}
fn connected() -> ClientStatus {
    ClientStatus {
        phase: ConnectionPhase::Connected,
        transport: TransportKind::SameOriginBrowser,
        capabilities: Capabilities {
            list_sessions: true,
            submit_text: true,
            pair_browser: false,
            approvals: ApprovalAccess::NoticesOnly,
        },
        reason: None,
    }
}
fn snap(id: &str, cursor: u64, writable: bool) -> Transcript {
    Transcript {
        session_id: sid(id),
        messages: vec![],
        closed: false,
        writable,
        cursor,
    }
}
fn delta(id: &str, seq: u64) -> ClientEvent {
    ClientEvent::TextDelta {
        session_id: sid(id),
        turn_id: "turn".into(),
        seq,
        part_index: 0,
        text: "fixture".into(),
    }
}

#[test]
fn desktop_never_fabricates_connection_data() {
    let client: &dyn FrontendClient = &UnavailableClient::desktop();
    assert_eq!(client.status().phase, ConnectionPhase::Unavailable);
    assert!(!client.status().capabilities.submit_text);
    assert_eq!(
        client.status().capabilities.approvals,
        ApprovalAccess::Unavailable
    );
    assert!(client.drain_events().is_empty());
    let mut future = client.list_sessions(SessionQuery::default());
    assert_eq!(
        future
            .as_mut()
            .poll(&mut Context::from_waker(Waker::noop())),
        Poll::Ready(Err(ClientError::NativeTransportUnavailable))
    );
}

#[test]
fn stale_duplicate_and_foreign_frames_do_not_reach_new_thread() {
    let mut model = Projection::new(connected());
    let opening = model.begin_attach(sid("first"));
    let current = model.begin_attach(sid("second"));
    assert_eq!(
        model.commit_attach(&opening, snap("first", 8, true)),
        ApplyEvent::Ignored
    );
    assert_eq!(
        model.commit_attach(&current, snap("second", 10, true)),
        ApplyEvent::Applied
    );
    assert_eq!(model.apply_event(&delta("first", 11)), ApplyEvent::Ignored);
    assert_eq!(model.apply_event(&delta("second", 9)), ApplyEvent::Ignored);
    assert_eq!(model.apply_event(&delta("second", 11)), ApplyEvent::Applied);
    assert_eq!(model.apply_event(&delta("second", 11)), ApplyEvent::Ignored);
    assert!(model.can_submit());
}

#[test]
fn disconnect_revokes_writability_and_cancels_previous_attach_ticket() {
    let mut model = Projection::new(connected());
    let opening = model.begin_attach(sid("only"));
    assert_eq!(
        model.apply_event(&ClientEvent::Status(ClientStatus::unavailable(
            ClientError::CoreUnavailable
        ))),
        ApplyEvent::Applied
    );
    model.apply_event(&ClientEvent::Status(connected()));
    assert_eq!(
        model.commit_attach(&opening, snap("only", 12, true)),
        ApplyEvent::Ignored
    );
    assert!(!model.can_submit());
    let reopened = model.begin_attach(sid("only"));
    let mut closed = snap("only", 12, true);
    closed.closed = true;
    assert_eq!(model.commit_attach(&reopened, closed), ApplyEvent::Ignored);
    assert!(!model.can_submit());
}

#[test]
fn code_and_submission_do_not_print_secrets_and_lengths_count_unicode() {
    let code = BrowserPairingCode::new("测试码-123").unwrap();
    assert!(!format!("{code:?}").contains("123"));
    assert!(BrowserPairingCode::new("bad\ncode").is_err());
    let submission = Submission::new(sid("s"), "user_id", "🧪".repeat(32_000)).unwrap();
    assert_eq!(submission.text().chars().count(), 32_000);
    assert!(!format!("{submission:?}").contains("user_id"));
    assert!(Submission::new(sid("s"), "user_id", "🧪".repeat(32_001)).is_err());
    assert!(Submission::new(sid("s"), "invalid id", "content").is_err());
}
