use crate::{ClientError, ClientEvent, ClientStatus, ConnectionPhase, SessionId, Transcript};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ApplyEvent {
    Applied,
    Ignored,
    ReloadSessionList,
}

/// Internal generation returned when a user navigates. A stale async snapshot cannot forge it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AttachTicket {
    generation: u64,
    target: SessionId,
}

pub struct Projection {
    status: ClientStatus,
    generation: u64,
    selected: Option<SessionId>,
    transcript: Option<Transcript>,
    seq: u64,
    expiries: Vec<u64>,
    approval_endings: u16,
    stop: Option<crate::StopTarget>,
    stop_seq: Option<u64>,
    queue: Vec<crate::QueuedTurn>,
    queue_seq: Option<u64>,
}

impl Default for Projection {
    fn default() -> Self {
        Self::new(ClientStatus::unavailable(ClientError::CoreUnavailable))
    }
}
impl Projection {
    pub fn new(status: ClientStatus) -> Self {
        Self {
            status,
            generation: 0,
            selected: None,
            transcript: None,
            seq: 0,
            expiries: Vec::new(),
            approval_endings: 0,
            stop: None,
            stop_seq: None,
            queue: Vec::new(),
            queue_seq: None,
        }
    }

    pub fn status(&self) -> ClientStatus {
        self.status
    }
    pub fn transcript(&self) -> Option<&Transcript> {
        self.transcript.as_ref()
    }
    pub fn approval_expiries(&self) -> &[u64] {
        &self.expiries
    }
    pub fn approval_summary(&self, now_ms: u64) -> crate::ApprovalNoticeSummary {
        if self.status.phase != ConnectionPhase::Connected
            || self.status.capabilities.approvals != crate::ApprovalAccess::NoticesOnly
            || self.transcript.as_ref().is_none_or(|transcript| transcript.closed)
        {
            return crate::ApprovalNoticeSummary::default();
        }
        let pending = self.expiries.iter().filter(|&&deadline| deadline > now_ms).count();
        crate::ApprovalNoticeSummary {
            pending,
            deadline_passed_without_result: self.expiries.len() - pending,
            ended_observed: self.approval_endings,
        }
    }
    pub fn stop_target(&self) -> Option<&crate::StopTarget> {
        if self.can_submit() { self.stop.as_ref() } else { None }
    }
    pub fn can_submit(&self) -> bool {
        self.status.phase == ConnectionPhase::Connected
            && self.status.capabilities.submit_text
            && self
                .transcript
                .as_ref()
                .is_some_and(|t| t.writable && !t.closed)
    }

    pub fn queued_turns(&self) -> &[crate::QueuedTurn] { &self.queue }
    pub fn can_cancel(&self, target: &crate::QueuedCancelTarget) -> bool {
        self.can_submit() && self.queue.iter().any(|row| row.cancel.as_ref() == Some(target))
    }
    pub fn suppress_queue_cancel(&mut self, target: &crate::QueuedCancelTarget) {
        if let Some(row) = self.queue.iter_mut().find(|row| row.cancel.as_ref() == Some(target)) {
            row.cancel = None;
        }
    }

    pub fn begin_attach(&mut self, target: SessionId) -> AttachTicket {
        self.generation = self.generation.wrapping_add(1);
        self.selected = Some(target.clone());
        self.transcript = None;
        self.seq = 0;
        self.expiries.clear();
        self.approval_endings = 0;
        self.stop = None;
        self.stop_seq = None;
        self.queue.clear();
        self.queue_seq = None;
        AttachTicket {
            generation: self.generation,
            target,
        }
    }

    pub fn commit_attach(&mut self, ticket: &AttachTicket, transcript: Transcript) -> ApplyEvent {
        if self.status.phase != ConnectionPhase::Connected
            || ticket.generation != self.generation
            || self.selected.as_ref() != Some(&ticket.target)
            || transcript.session_id != ticket.target
            || (transcript.closed && transcript.writable)
        {
            return ApplyEvent::Ignored;
        }
        self.seq = transcript.cursor;
        self.transcript = Some(transcript);
        ApplyEvent::Applied
    }

    /// Returns Applied for a current stream item, so the view can consume the event as a transient delta.
    pub fn apply_event(&mut self, event: &ClientEvent) -> ApplyEvent {
        match event {
            ClientEvent::Status(status) => {
                let was_connected = self.status.phase == ConnectionPhase::Connected;
                self.status = *status;
                if was_connected && status.phase != ConnectionPhase::Connected {
                    self.generation = self.generation.wrapping_add(1);
                    self.expiries.clear();
                    self.approval_endings = 0;
                    self.stop = None;
                    self.stop_seq = None;
                    self.queue.clear();
                    self.queue_seq = None;
                    if let Some(t) = self.transcript.as_mut() {
                        t.writable = false;
                    }
                }
                ApplyEvent::Applied
            }
            ClientEvent::SessionListChanged if self.status.capabilities.list_sessions => {
                ApplyEvent::ReloadSessionList
            }
            ClientEvent::SessionListChanged => ApplyEvent::Ignored,
            _ if self.status.phase != ConnectionPhase::Connected => ApplyEvent::Ignored,
            ClientEvent::SessionClosed { session_id, seq } => {
                if !self.current(session_id) || *seq <= self.seq { return ApplyEvent::Ignored; }
                if let Some(transcript) = &mut self.transcript {
                    transcript.writable = false;
                    transcript.closed = true;
                }
                self.seq = *seq;
                self.expiries.clear();
                self.approval_endings = 0;
                self.stop = None;
                self.queue.clear();
                ApplyEvent::Applied
            }
            ClientEvent::Snapshot(snapshot) => {
                if self.selected.as_ref() != Some(&snapshot.session_id)
                    || self.transcript.is_none()
                    || self.transcript.as_ref().is_some_and(|old| old.closed && !snapshot.closed)
                    || snapshot.cursor < self.seq
                    || (snapshot.closed && snapshot.writable)
                {
                    return ApplyEvent::Ignored;
                }
                self.stop = None;
                self.stop_seq = None;
                self.queue.clear();
                self.queue_seq = None;
                self.expiries.clear();
                self.approval_endings = 0;
                self.seq = snapshot.cursor;
                self.transcript = Some(snapshot.clone());
                ApplyEvent::Applied
            }
            ClientEvent::QueueAvailability { session_id, seq, from_snapshot, rows } => {
                if !self.current(session_id)
                    || if *from_snapshot { *seq != self.seq } else { *seq <= self.seq }
                    || self.queue_seq.is_some_and(|previous| *seq <= previous)
                    || rows.iter().any(|row| row.cancel.as_ref().is_some_and(|target|
                        target.session_id() != session_id || target.turn_id() != row.turn_id))
                { return ApplyEvent::Ignored; }
                self.queue = rows.clone();
                if !self.can_submit() {
                    for row in &mut self.queue { row.cancel = None; }
                }
                self.queue_seq = Some(*seq);
                ApplyEvent::Applied
            }
            ClientEvent::StopAvailability { session_id, seq, from_snapshot, target } => {
                if !self.current(session_id)
                    || if *from_snapshot { *seq != self.seq } else { *seq <= self.seq }
                    || self.stop_seq.is_some_and(|previous| *seq <= previous)
                    || target.as_ref().is_some_and(|t| t.session_id()!=session_id)
                { return ApplyEvent::Ignored; }
                // Do not consume the seq here: a terminal event and its stop revocation may share it.
                self.stop = target.clone();
                self.stop_seq = Some(*seq);
                ApplyEvent::Applied
            }
            ClientEvent::TextDelta {
                session_id, seq, ..
            }
            | ClientEvent::TurnFinished {
                session_id, seq, ..
            } => {
                if !self.current(session_id) || *seq <= self.seq {
                    return ApplyEvent::Ignored;
                }
                if let ClientEvent::TurnFinished { turn_id, .. } = event
                    && self.stop.as_ref().is_some_and(|t| t.turn_id()==turn_id) {
                    self.stop = None;
                }
                self.seq = *seq;
                ApplyEvent::Applied
            }
            ClientEvent::ApprovalNotices {
                session_id,
                expires_at_ms,
                ended_observed,
            } => {
                if !self.current(session_id) {
                    return ApplyEvent::Ignored;
                }
                self.expiries = expires_at_ms.iter().copied().take(256).collect();
                self.approval_endings = (*ended_observed).min(256);
                ApplyEvent::Applied
            }
            ClientEvent::Writability {
                session_id,
                writable,
            } if self.current(session_id) => {
                if let Some(transcript) = self.transcript.as_mut() {
                    if transcript.closed && *writable {
                        return ApplyEvent::Ignored;
                    }
                    transcript.writable = *writable;
                    if !writable {
                        self.stop = None;
                        for row in &mut self.queue { row.cancel = None; }
                    }
                }
                ApplyEvent::Applied
            }
            ClientEvent::Writability { .. } => ApplyEvent::Ignored,
        }
    }

    fn current(&self, session: &SessionId) -> bool {
        self.selected.as_ref() == Some(session)
            && self
                .transcript
                .as_ref()
                .is_some_and(|t| &t.session_id == session)
    }
}

#[cfg(test)]
mod approval_summary_tests {
    use super::*;
    use crate::{ApprovalAccess, Capabilities, TransportKind};

    #[test]
    fn status_is_attachment_scoped_and_elapsed_is_not_a_decision() {
        let status = ClientStatus {
            phase: ConnectionPhase::Connected,
            transport: TransportKind::SameOriginBrowser,
            capabilities: Capabilities {
                list_sessions: true, submit_text: true, pair_browser: false,
                approvals: ApprovalAccess::NoticesOnly,
            },
            reason: None,
        };
        let id = SessionId::new("active").unwrap();
        let other = SessionId::new("other").unwrap();
        let mut projection = Projection::new(status);
        let ticket = projection.begin_attach(id.clone());
        assert_eq!(projection.commit_attach(&ticket, Transcript {
            session_id: id.clone(), messages: vec![], closed: false, writable: true, cursor: 1,
        }), ApplyEvent::Applied);
        let notice = |session_id, expires_at_ms, ended_observed| ClientEvent::ApprovalNotices {
            session_id, expires_at_ms, ended_observed,
        };
        assert_eq!(projection.apply_event(&notice(other.clone(), vec![300], 42)), ApplyEvent::Ignored);
        assert_eq!(projection.apply_event(&notice(id, vec![99, 200], 1)), ApplyEvent::Applied);
        let summary = projection.approval_summary(100);
        assert_eq!(summary.pending, 1);
        assert_eq!(summary.deadline_passed_without_result, 1);
        assert_eq!(summary.ended_observed, 1);
        assert!(projection.can_submit()); // Display counts never change attachment writability.
        projection.begin_attach(other);
        assert_eq!(projection.approval_summary(100), Default::default());
    }
}
