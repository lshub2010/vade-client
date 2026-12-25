use std::{collections::HashMap, fmt};

use vade_frontend_core::{ClientStatus, ConnectionPhase, SessionId, SessionSummary, Transcript};

pub const MAX_MESSAGE_CHARACTERS: usize = 32_000;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Load<T> {
    Idle,
    Loading,
    Ready(T),
    Failed,
}

#[derive(Clone, PartialEq, Eq)]
pub struct ChatModel {
    pub status: ClientStatus,
    pub sessions: Load<Vec<SessionSummary>>,
    pub active_session: Option<SessionId>,
    pub transcript: Load<Transcript>,
    pub creating: bool,
    pub has_more_sessions: bool,
    pub loading_more: bool,
    /// True only for a currently valid notice scoped to the active session.
    pub approval_notice: bool,
}

impl ChatModel {
    pub fn new(status: ClientStatus) -> Self {
        Self {
            status,
            sessions: Load::Idle,
            active_session: None,
            transcript: Load::Idle,
            creating: false,
            has_more_sessions: false,
            loading_more: false,
            approval_notice: false,
        }
    }

    pub fn transcript_for(&self, session_id: &SessionId) -> Option<&Transcript> {
        if self.active_session.as_ref() == Some(session_id)
            && let Load::Ready(transcript) = &self.transcript
            && &transcript.session_id == session_id
        {
            Some(transcript)
        } else {
            None
        }
    }

    pub fn can_list(&self) -> bool {
        self.status.phase == ConnectionPhase::Connected && self.status.capabilities.list_sessions
    }

    pub fn can_send(&self, session_id: &SessionId) -> bool {
        self.status.phase == ConnectionPhase::Connected
            && self.status.capabilities.submit_text
            && !self.approval_notice
            && self
                .transcript_for(session_id)
                .is_some_and(|transcript| transcript.writable && !transcript.closed)
    }
}

#[derive(Clone, PartialEq, Eq)]
pub enum ChatAction {
    Connect,
    RefreshSessions,
    LoadMoreSessions,
    SelectSession(SessionId),
    SelectSearchHit(vade_frontend_core::SessionSearchHit),
    SearchSessions { query: String, more: bool },
    ReadSessionGroups,
    ArchivedView(bool),
    EditSession(SessionId, vade_frontend_core::SessionEdit),
    EditSessionGroup(SessionId, vade_frontend_core::SessionGroupEdit),
    CreateSession,
    ReloadTranscript(SessionId),
    Send(ChatSubmission),
    Stop(vade_frontend_core::StopTarget),
}

#[derive(Clone, PartialEq, Eq)]
pub struct ChatSubmission {
    pub attempt: u64,
    pub session_id: SessionId,
    pub text: String,
    revision: u64,
}

impl fmt::Debug for ChatSubmission {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("ChatSubmission(<redacted>)")
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SendOutcome {
    /// Core issued an authenticated receipt; an assistant reply is not implied.
    Accepted,
    /// The receiver definitively refused this submission before accepting it.
    Rejected,
    /// Request may have reached Core. Require a deliberate review before sending again.
    Unconfirmed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SendPhase {
    Idle,
    Sending,
    Accepted,
    Rejected,
    Unconfirmed,
}

#[derive(Default)]
struct Draft {
    text: String,
    revision: u64,
    outcome: Option<SendOutcome>,
}

/// Volatile UI drafts. Keep this signal at app scope; reset it when Core authority changes.
#[derive(Default)]
pub struct DraftBook {
    by_session: HashMap<String, Draft>,
    in_flight: Option<ChatSubmission>,
    next_attempt: u64,
}

impl DraftBook {
    pub fn clear(&mut self) {
        self.by_session.clear();
        self.in_flight = None;
        // Keep monotonically increasing attempts so a previous authority receipt cannot match.
    }

    pub fn text(&self, session: &SessionId) -> &str {
        self.by_session
            .get(session.as_str())
            .map_or("", |draft| draft.text.as_str())
    }

    pub fn edit(&mut self, session: &SessionId, text: String) {
        let draft = self.by_session.entry(session.as_str().to_owned()).or_default();
        if draft.text != text {
            draft.text = text;
            draft.revision = draft.revision.saturating_add(1);
            if draft.outcome == Some(SendOutcome::Accepted) {
                draft.outcome = None;
            }
        }
    }

    pub fn phase(&self, session: &SessionId) -> SendPhase {
        if self.in_flight.as_ref().is_some_and(|item| &item.session_id == session) {
            return SendPhase::Sending;
        }
        match self.by_session.get(session.as_str()).and_then(|draft| draft.outcome) {
            Some(SendOutcome::Accepted) => SendPhase::Accepted,
            Some(SendOutcome::Rejected) => SendPhase::Rejected,
            Some(SendOutcome::Unconfirmed) => SendPhase::Unconfirmed,
            None => SendPhase::Idle,
        }
    }

    pub fn can_submit(&self, session: &SessionId) -> bool {
        self.in_flight.is_none()
            && self.phase(session) != SendPhase::Unconfirmed
            && valid_draft(self.text(session))
    }

    pub fn begin(&mut self, session: &SessionId) -> Option<ChatSubmission> {
        if !self.can_submit(session) {
            return None;
        }
        let draft = self.by_session.get_mut(session.as_str())?;
        self.next_attempt = self.next_attempt.checked_add(1)?;
        draft.outcome = None;
        let submission = ChatSubmission {
            attempt: self.next_attempt,
            session_id: session.clone(),
            text: draft.text.clone(),
            revision: draft.revision,
        };
        self.in_flight = Some(submission.clone());
        Some(submission)
    }

    /// Ignore duplicate, cross-session, stale-authority or forged/mismatched UI completions.
    pub fn settle(&mut self, submission: &ChatSubmission, outcome: SendOutcome) -> bool {
        if self.in_flight.as_ref() != Some(submission) {
            return false;
        }
        self.in_flight = None;
        if let Some(draft) = self.by_session.get_mut(submission.session_id.as_str()) {
            if outcome == SendOutcome::Accepted && draft.revision == submission.revision {
                draft.text.clear();
            }
            draft.outcome = Some(outcome);
        }
        true
    }

    /// This does not send anything. It only unlocks the ordinary explicit Send button.
    pub fn acknowledge_unconfirmed(&mut self, session: &SessionId) {
        if let Some(draft) = self.by_session.get_mut(session.as_str())
            && draft.outcome == Some(SendOutcome::Unconfirmed)
        {
            draft.outcome = None;
        }
    }
}

fn valid_draft(text: &str) -> bool {
    !text.trim().is_empty()
        && text.len() <= 128_000
        && text.chars().take(MAX_MESSAGE_CHARACTERS + 1).count() <= MAX_MESSAGE_CHARACTERS
}

#[cfg(test)]
mod tests {
    use super::*;
    use vade_frontend_core::{ApprovalAccess, Capabilities, TransportKind};

    fn id(value: &str) -> SessionId {
        SessionId::new(value).expect("test session")
    }

    fn connected() -> ClientStatus {
        ClientStatus {
            phase: ConnectionPhase::Connected,
            transport: TransportKind::SameOriginBrowser,
            capabilities: Capabilities {
                list_sessions: true,
                submit_text: true,
                pair_browser: true,
                approvals: ApprovalAccess::NoticesOnly,
            },
            reason: None,
        }
    }

    fn transcript(session: &str) -> Transcript {
        Transcript { session_id: id(session), messages: vec![], closed: false, writable: true, cursor: 0 }
    }

    #[test]
    fn only_current_visible_confirmed_writable_session_can_send() {
        let mut model = ChatModel::new(connected());
        model.active_session = Some(id("first"));
        assert!(!model.can_send(&id("first")));
        model.transcript = Load::Ready(transcript("second"));
        assert!(!model.can_send(&id("first")));
        assert!(!model.can_send(&id("second")));
        model.transcript = Load::Ready(transcript("first"));
        assert!(model.can_send(&id("first")));
        model.approval_notice = true;
        assert!(!model.can_send(&id("first")));
    }

    #[test]
    fn offline_readonly_closed_and_no_capability_stay_gated() {
        let mut model = ChatModel::new(connected());
        model.active_session = Some(id("first"));
        let mut current = transcript("first");
        current.closed = true;
        model.transcript = Load::Ready(current.clone());
        assert!(!model.can_send(&id("first")));
        current.closed = false;
        current.writable = false;
        model.transcript = Load::Ready(current.clone());
        assert!(!model.can_send(&id("first")));
        current.writable = true;
        model.transcript = Load::Ready(current);
        model.status.capabilities.submit_text = false;
        assert!(!model.can_send(&id("first")));
        model.status.capabilities.submit_text = true;
        model.status.phase = ConnectionPhase::Reconnecting;
        assert!(!model.can_send(&id("first")));
        assert!(!model.can_list());
    }

    #[test]
    fn empty_and_oversize_drafts_never_submit_but_unicode_is_preserved() {
        let mut drafts = DraftBook::default();
        let id = id("first");
        drafts.edit(&id, " \n ".into());
        assert!(drafts.begin(&id).is_none());
        drafts.edit(&id, "🙂".repeat(MAX_MESSAGE_CHARACTERS + 1));
        assert!(drafts.begin(&id).is_none());
        let text = format!(" 你好\n{}", "汉".repeat(MAX_MESSAGE_CHARACTERS - 4));
        drafts.edit(&id, text.clone());
        assert_eq!(drafts.begin(&id).unwrap().text, text);
    }

    #[test]
    fn drafts_are_isolated_by_session_and_only_one_send_is_in_flight() {
        let mut drafts = DraftBook::default();
        let (alpha, beta) = (id("alpha"), id("beta"));
        drafts.edit(&alpha, "甲".into());
        drafts.edit(&beta, "乙".into());
        let sent = drafts.begin(&alpha).unwrap();
        assert_eq!(drafts.phase(&alpha), SendPhase::Sending);
        assert!(drafts.begin(&alpha).is_none());
        assert!(drafts.begin(&beta).is_none());
        assert!(drafts.settle(&sent, SendOutcome::Accepted));
        assert_eq!(drafts.text(&alpha), "");
        assert_eq!(drafts.text(&beta), "乙");
        assert_eq!(drafts.phase(&alpha), SendPhase::Accepted);
    }

    #[test]
    fn new_edit_is_not_lost_on_ack_even_if_text_returns_to_same_value() {
        let mut drafts = DraftBook::default();
        let id = id("first");
        drafts.edit(&id, "之前的文字".into());
        let sent = drafts.begin(&id).unwrap();
        drafts.edit(&id, "新编辑".into());
        drafts.edit(&id, "之前的文字".into());
        assert!(drafts.settle(&sent, SendOutcome::Accepted));
        assert_eq!(drafts.text(&id), "之前的文字");
    }

    #[test]
    fn unknown_never_retries_without_explicit_review_and_retains_text() {
        let mut drafts = DraftBook::default();
        let id = id("first");
        drafts.edit(&id, "可能送达".into());
        let sent = drafts.begin(&id).unwrap();
        assert!(drafts.settle(&sent, SendOutcome::Unconfirmed));
        assert_eq!(drafts.phase(&id), SendPhase::Unconfirmed);
        drafts.edit(&id, "修改后仍需确认".into());
        assert!(drafts.begin(&id).is_none());
        drafts.acknowledge_unconfirmed(&id);
        assert_eq!(drafts.phase(&id), SendPhase::Idle);
        assert!(drafts.begin(&id).is_some());
    }

    #[test]
    fn reject_retains_draft_and_old_authority_receipt_cannot_clear_new_draft() {
        let mut drafts = DraftBook::default();
        let id = id("same_id");
        drafts.edit(&id, "旧会话".into());
        let old = drafts.begin(&id).unwrap();
        drafts.clear();
        drafts.edit(&id, "新会话".into());
        let new = drafts.begin(&id).unwrap();
        assert_ne!(old.attempt, new.attempt);
        assert!(!drafts.settle(&old, SendOutcome::Accepted));
        assert!(drafts.settle(&new, SendOutcome::Rejected));
        assert_eq!(drafts.text(&id), "新会话");
        assert_eq!(drafts.phase(&id), SendPhase::Rejected);
    }

    #[test]
    fn sensitive_draft_not_in_debug_output() {
        let mut drafts = DraftBook::default();
        let id = id("opaque_id");
        drafts.edit(&id, "private text".into());
        assert_eq!(format!("{:?}", drafts.begin(&id).unwrap()), "ChatSubmission(<redacted>)");
    }
}
