use std::fmt;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConnectionPhase {
    Unavailable,
    Disconnected,
    Connecting,
    Connected,
    Reconnecting,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TransportKind {
    None,
    SameOriginBrowser,
    Native,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ApprovalAccess {
    Unavailable,
    NoticesOnly,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Capabilities {
    pub list_sessions: bool,
    pub submit_text: bool,
    pub pair_browser: bool,
    pub approvals: ApprovalAccess,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ClientStatus {
    pub phase: ConnectionPhase,
    pub transport: TransportKind,
    pub capabilities: Capabilities,
    pub reason: Option<ClientError>,
}

impl ClientStatus {
    pub const fn unavailable(reason: ClientError) -> Self {
        Self {
            phase: ConnectionPhase::Unavailable,
            transport: TransportKind::None,
            capabilities: Capabilities {
                list_sessions: false,
                submit_text: false,
                pair_browser: false,
                approvals: ApprovalAccess::Unavailable,
            },
            reason: Some(reason),
        }
    }

    #[cfg(all(target_arch = "wasm32", feature = "web"))]
    pub(crate) fn browser(
        phase: ConnectionPhase,
        writable: bool,
        reason: Option<ClientError>,
    ) -> Self {
        if phase == ConnectionPhase::Unavailable {
            return Self::unavailable(reason.unwrap_or(ClientError::SameOriginRequired));
        }
        let connected = phase == ConnectionPhase::Connected;
        Self {
            phase,
            transport: TransportKind::SameOriginBrowser,
            capabilities: Capabilities {
                list_sessions: connected,
                submit_text: connected && writable,
                pair_browser: phase == ConnectionPhase::Disconnected,
                approvals: if connected {
                    ApprovalAccess::NoticesOnly
                } else {
                    ApprovalAccess::Unavailable
                },
            },
            reason,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub struct SessionId(String);
impl SessionId {
    pub fn new(value: impl Into<String>) -> Result<Self, ClientError> {
        let value = value.into();
        if !valid_identifier(&value) {
            return Err(ClientError::InvalidArgument);
        }
        Ok(Self(value))
    }
    pub fn as_str(&self) -> &str {
        &self.0
    }
}
impl fmt::Display for SessionId {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

pub(crate) fn valid_identifier(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 256
        && !value.trim().is_empty()
        && !value.chars().any(char::is_control)
}

/// The code is supplied intentionally through a verified Core page, never read from its URL.
/// The type has no Display, serialization, clone, or plaintext Debug implementation.
pub struct BrowserPairingCode(String);
impl BrowserPairingCode {
    pub fn new(value: impl Into<String>) -> Result<Self, ClientError> {
        let value = value.into();
        let trimmed = value.trim();
        if trimmed.is_empty() || value.len() > 256 || value.chars().any(char::is_control) {
            return Err(ClientError::InvalidArgument);
        }
        Ok(Self(trimmed.into()))
    }

    #[cfg(all(target_arch = "wasm32", feature = "web"))]
    pub(crate) fn wire_value(&self) -> &str {
        &self.0
    }
}
impl fmt::Debug for BrowserPairingCode {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        // Read length only to avoid printing or exposing the secret with any feature configuration.
        let _ = self.0.len();
        f.write_str("BrowserPairingCode(<redacted>)")
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct SessionQuery {
    pub archived: Option<bool>,
    pub cursor: Option<u32>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionSummary {
    pub id: SessionId,
    pub title: Option<String>,
    pub updated_at_ms: u64,
    pub archived: bool,
    pub pinned: bool,
    pub unread: u32,
    pub closed: bool,
    pub group_id: Option<crate::SessionGroupId>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionPage {
    pub sessions: Vec<SessionSummary>,
    pub next_cursor: Option<u32>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MessageRole {
    User,
    Assistant,
    System,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MessageState {
    Queued,
    Running,
    Completed,
    Failed,
    Interrupted,
    Cancelled,
}

/// Passive presentation, bound to one authenticated transcript snapshot. No blob locator.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum TranscriptPart {
    Text(String),
    Attachment(AttachmentMetadata),
    StoredImage(AttachmentMetadata, crate::StoredImageTarget),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AttachmentKind { Image, Document, Archive, Text, File }

impl AttachmentKind {
    pub const fn label(self) -> &'static str {
        match self {
            Self::Image => "图片", Self::Document => "文档", Self::Archive => "压缩包",
            Self::Text => "文本", Self::File => "文件",
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AttachmentMetadata {
    pub kind: AttachmentKind,
    pub name: String,
    pub size: u64,
}

impl AttachmentMetadata {
    pub fn size_label(&self) -> String {
        const MIB: u64 = 1_048_576;
        const KIB: u64 = 1024;
        match self.size {
            n if n >= MIB => format!("{:.1} MiB", n as f64 / MIB as f64),
            n if n >= KIB => format!("{:.1} KiB", n as f64 / KIB as f64),
            n => format!("{n} B"),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Message {
    pub id: String,
    pub role: MessageRole,
    pub text: String,
    pub state: MessageState,
    /// Ordered when Core sends structured displayable parts; streaming/fallback rows use text.
    pub display_parts: Vec<TranscriptPart>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Transcript {
    pub session_id: SessionId,
    pub messages: Vec<Message>,
    pub closed: bool,
    pub writable: bool,
    pub cursor: u64,
}

pub struct Submission {
    session_id: SessionId,
    client_message_id: String,
    text: String,
}
impl Submission {
    pub fn new(
        session_id: SessionId,
        client_message_id: impl Into<String>,
        text: impl Into<String>,
    ) -> Result<Self, ClientError> {
        let client_message_id = client_message_id.into();
        let text = text.into();
        if client_message_id.is_empty()
            || client_message_id.len() > 128
            || !client_message_id
                .bytes()
                .all(|v| v.is_ascii_alphanumeric() || matches!(v, b'-' | b'_'))
            || text.len() > 128_000
            || text.trim().is_empty()
            || text.chars().take(32_001).count() > 32_000
        {
            return Err(ClientError::InvalidArgument);
        }
        Ok(Self {
            session_id,
            client_message_id,
            text,
        })
    }
    pub fn session_id(&self) -> &SessionId {
        &self.session_id
    }
    pub fn client_message_id(&self) -> &str {
        &self.client_message_id
    }
    pub fn text(&self) -> &str {
        &self.text
    }
}
impl fmt::Debug for Submission {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("Submission(<redacted>)")
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SendReceipt {
    pub turn_id: String,
    pub queue_position: u32,
}

/// Evidence of a particular running turn and the attachment that witnessed it.
/// A decoded text delta or successful send receipt cannot construct it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct StopTarget {
    pub(crate) session_id: SessionId,
    pub(crate) turn_id: String,
    pub(crate) attachment: u32,
}
impl StopTarget {
    pub fn session_id(&self) -> &SessionId { &self.session_id }
    pub fn turn_id(&self) -> &str { &self.turn_id }
}

/// Argument-free observations for the currently attached session only.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct ApprovalNoticeSummary {
    pub pending: usize,
    pub deadline_passed_without_result: usize,
    pub ended_observed: u16,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ClientEvent {
    Status(ClientStatus),
    SessionListChanged,
    SessionClosed { session_id: SessionId, seq: u64 },
    Snapshot(Transcript),
    QueueAvailability {
        session_id: SessionId,
        seq: u64,
        from_snapshot: bool,
        rows: Vec<crate::QueuedTurn>,
    },
    StopAvailability {
        session_id: SessionId,
        seq: u64,
        from_snapshot: bool,
        target: Option<StopTarget>,
    },
    TextDelta {
        session_id: SessionId,
        turn_id: String,
        seq: u64,
        part_index: u32,
        text: String,
    },
    TurnFinished {
        session_id: SessionId,
        turn_id: String,
        seq: u64,
        state: MessageState,
    },
    ApprovalNotices {
        session_id: SessionId,
        expires_at_ms: Vec<u64>,
        ended_observed: u16,
    },
    Writability {
        session_id: SessionId,
        writable: bool,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ClientError {
    SameOriginRequired,
    CoreUnavailable,
    NativeTransportUnavailable,
    PairingRequired,
    PairingRejected,
    PairingExpired,
    BrowserCookieUnavailable,
    PairingChanged,
    RevocationUnconfirmed,
    Busy,
    Timeout,
    ProtocolMismatch,
    InvalidArgument,
    PermissionDenied,
    ReadOnlySession,
    NotFound,
    QueueFull,
    Unsupported,
    OutcomeUnknown,
}

impl ClientError {
    pub const fn code(self) -> &'static str {
        match self {
            Self::SameOriginRequired => "SAME_ORIGIN_REQUIRED",
            Self::CoreUnavailable => "UNAVAILABLE",
            Self::NativeTransportUnavailable => "NATIVE_TRANSPORT_UNAVAILABLE",
            Self::PairingRequired => "BROWSER_PAIRING_REQUIRED",
            Self::PairingRejected => "CODE_INVALID",
            Self::PairingExpired => "CODE_EXPIRED",
            Self::BrowserCookieUnavailable => "BROWSER_COOKIE_UNAVAILABLE",
            Self::PairingChanged => "BROWSER_PAIRING_CHANGED",
            Self::RevocationUnconfirmed => "REVOCATION_UNCONFIRMED",
            Self::Busy => "BUSY",
            Self::Timeout => "TIMEOUT",
            Self::ProtocolMismatch => "PROTOCOL_MISMATCH",
            Self::InvalidArgument => "INVALID_ARGUMENT",
            Self::PermissionDenied => "PERMISSION_DENIED",
            Self::ReadOnlySession => "READ_ONLY_SESSION",
            Self::NotFound => "NOT_FOUND",
            Self::QueueFull => "QUEUE_FULL",
            Self::Unsupported => "UNSUPPORTED",
            Self::OutcomeUnknown => "OUTCOME_UNKNOWN",
        }
    }
}

impl fmt::Display for ClientError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.code())
    }
}
impl std::error::Error for ClientError {}
