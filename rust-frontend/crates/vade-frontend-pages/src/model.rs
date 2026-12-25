/// `Live` is for a successful, independently authorized read; fixtures are never presented as live.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DataOrigin {
    Live,
    Fixture,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Restriction {
    SignIn,
    Forbidden,
}

/// A missing bridge, an in-flight request, denied access, and a confirmed empty read are distinct.
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum PageState<T> {
    Unavailable,
    Disconnected,
    Loading,
    Restricted(Restriction),
    Fault { retryable: bool },
    Ready { origin: DataOrigin, rows: Vec<T> },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SecondaryRoute {
    Activity,
    Capabilities,
    Memory,
    Modules,
    Skills,
    Profile,
}

impl SecondaryRoute {
    pub(crate) fn id(self) -> &'static str {
        match self {
            Self::Activity => "activity",
            Self::Capabilities => "capabilities",
            Self::Memory => "memory",
            Self::Modules => "modules",
            Self::Skills => "skills",
            Self::Profile => "profile",
        }
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct SecondarySnapshot {
    pub activity: Option<PageState<ActivityRow>>,
    pub activity_filtered: bool,
    pub capabilities: Option<PageState<CapabilityRow>>,
    pub memory: Option<PageState<MemoryRow>>,
    pub modules: Option<PageState<ModuleRow>>,
    pub skills: Option<PageState<SkillRow>>,
    pub profile: Option<PageState<SettingRow>>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ActivityState {
    Unknown,
    Queued,
    Running,
    WaitingApproval,
    Cancelling,
    Completed,
    Failed,
    Cancelled,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CapabilityKind {
    Unknown,
    Tool,
    Model,
    Skill,
    Integration,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CapabilityState {
    Unknown,
    Available,
    Unavailable,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MemoryScope {
    Unknown,
    Session,
    Global,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MemoryState {
    Unknown,
    Staging,
    Active,
    Archived,
    Superseded,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ModuleState {
    Unknown,
    Online,
    Offline,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SkillState {
    Unknown,
    Enabled,
    Disabled,
    Pending,
    Unavailable,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SettingGroup {
    Connection,
    Appearance,
    Notifications,
    Application,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ActivityStep {
    pub id: String,
    pub title: String,
    pub time: Option<String>,
    pub succeeded: Option<bool>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ActivityRow {
    pub id: String,
    pub title: String,
    pub state: ActivityState,
    pub summary: Option<String>,
    pub kind: Option<&'static str>,
    pub ended: Option<String>,
    pub elapsed: Option<String>,
    pub time: Option<String>,
    pub session_title: Option<String>,
    pub duration: Option<String>,
    pub failure: Option<String>,
    pub steps: Vec<ActivityStep>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CapabilityRow {
    pub id: String,
    pub title: String,
    pub kind: CapabilityKind,
    pub state: CapabilityState,
    pub version: Option<String>,
    pub description: Option<String>,
    pub unavailable_reason: Option<String>,
    pub permissions: Vec<String>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MemoryRow {
    pub id: String,
    pub text: String,
    pub scope: MemoryScope,
    pub state: MemoryState,
    pub namespace: Option<String>,
    pub time: Option<String>,
    pub tags: Vec<String>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ModuleRow {
    /// Stable key for the instance, not a bare module ID when multiple instances are present.
    pub id: String,
    pub title: String,
    pub state: ModuleState,
    pub instance: Option<String>,
    pub version: Option<String>,
    pub description: Option<String>,
    pub readable_page_titles: Vec<String>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SkillRow {
    pub id: String,
    pub title: String,
    pub state: SkillState,
    pub description: Option<String>,
    pub source: Option<String>,
    pub revision: Option<u32>,
    pub awaiting_review: bool,
    pub unavailable_reason: Option<String>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SettingRow {
    pub id: String,
    pub title: String,
    pub group: SettingGroup,
    /// Display summary only, never a credential or secret file location.
    pub value: String,
    pub description: Option<String>,
}
