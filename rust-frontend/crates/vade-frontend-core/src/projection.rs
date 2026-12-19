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
    pub fn can_submit(&self) -> bool {
        self.status.phase == ConnectionPhase::Connected
            && self.status.capabilities.submit_text
            && self
                .transcript
                .as_ref()
                .is_some_and(|t| t.writable && !t.closed)
    }

    pub fn begin_attach(&mut self, target: SessionId) -> AttachTicket {
        self.generation = self.generation.wrapping_add(1);
        self.selected = Some(target.clone());
        self.transcript = None;
        self.seq = 0;
        self.expiries.clear();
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
            ClientEvent::Snapshot(snapshot) => {
                if self.selected.as_ref() != Some(&snapshot.session_id)
                    || self.transcript.is_none()
                    || snapshot.cursor < self.seq
                    || (snapshot.closed && snapshot.writable)
                {
                    return ApplyEvent::Ignored;
                }
                self.seq = snapshot.cursor;
                self.transcript = Some(snapshot.clone());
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
                self.seq = *seq;
                ApplyEvent::Applied
            }
            ClientEvent::ApprovalNotices {
                session_id,
                expires_at_ms,
            } => {
                if !self.current(session_id) {
                    return ApplyEvent::Ignored;
                }
                self.expiries = expires_at_ms.iter().copied().take(256).collect();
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
