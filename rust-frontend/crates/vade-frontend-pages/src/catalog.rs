use crate::model::*;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Tone {
    Neutral,
    Info,
    Success,
    Notice,
    Danger,
}
impl Tone {
    pub(crate) fn name(self) -> &'static str {
        match self {
            Self::Neutral => "neutral",
            Self::Info => "info",
            Self::Success => "success",
            Self::Notice => "notice",
            Self::Danger => "danger",
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct ResultRow {
    pub id: String,
    pub title: String,
    pub metadata: String,
    pub state: String,
    pub tone: Tone,
    pub facts: Vec<(&'static str, String)>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum CatalogContent {
    Notice {
        title: &'static str,
        body: &'static str,
        tone: Tone,
        busy: bool,
        retry: bool,
    },
    Ready {
        origin: DataOrigin,
        rows: Vec<ResultRow>,
    },
}

#[derive(Clone, Copy)]
pub(crate) struct RouteCopy {
    pub title: &'static str,
    pub description: &'static str,
    pub empty: &'static str,
    pub search: &'static str,
}

pub(crate) fn labels(route: SecondaryRoute) -> RouteCopy {
    use SecondaryRoute::*;
    let (title, description, empty, search) = match route {
        Activity => (
            "任务时间线",
            "查看 Core 报告的任务状态与结果。",
            "当前没有任务。提交任务后，相关记录会显示在这里。",
            "搜索已加载的任务",
        ),
        Capabilities => (
            "能力目录",
            "查看 Core 登记的集成实例与在线状态。",
            "Core 返回了空的能力清单。",
            "搜索已加载的能力",
        ),
        Memory => (
            "记忆库",
            "查看记忆原文、范围与生效状态。",
            "当前可查看的范围内没有记忆。",
            "搜索已加载的记忆",
        ),
        Modules => (
            "模块",
            "查看模块实例、连接状态及其登记页面。",
            "Core 返回了空的模块清单。",
            "搜索已加载的模块",
        ),
        Skills => (
            "技能库",
            "查看已安装技能、启用状态与待审提案。",
            "当前可查看的范围内没有技能。",
            "搜索已加载的技能",
        ),
        Profile => (
            "工作区设置",
            "查看连接、外观、通知与应用信息。",
            "Core 没有返回可读取的工作区设置。",
            "搜索已加载的设置",
        ),
    };
    RouteCopy {
        title,
        description,
        empty,
        search,
    }
}

pub(crate) fn content(
    route: SecondaryRoute,
    snapshot: &SecondarySnapshot,
    disconnected: bool,
) -> CatalogContent {
    match route {
        SecondaryRoute::Activity => project(snapshot.activity.as_ref(), disconnected, activity),
        SecondaryRoute::Capabilities => {
            project(snapshot.capabilities.as_ref(), disconnected, capability)
        }
        SecondaryRoute::Memory => project(snapshot.memory.as_ref(), disconnected, memory),
        SecondaryRoute::Modules => project(snapshot.modules.as_ref(), disconnected, module),
        SecondaryRoute::Skills => project(snapshot.skills.as_ref(), disconnected, skill),
        SecondaryRoute::Profile => project(snapshot.profile.as_ref(), disconnected, setting),
    }
}

fn project<T>(
    value: Option<&PageState<T>>,
    disconnected: bool,
    project_row: impl Fn(&T) -> ResultRow,
) -> CatalogContent {
    use Tone::*;
    let default = if disconnected {
        PageState::Disconnected
    } else {
        PageState::Unavailable
    };
    let (title, body, tone, busy, retry) = match value.unwrap_or(&default) {
        PageState::Unavailable => (
            "此页面未接入 Core",
            "当前客户端没有提供此页面的读取功能。",
            Neutral,
            false,
            false,
        ),
        PageState::Disconnected => (
            "Core 未连接",
            "连接 Core 后才能读取此页面的数据。",
            Neutral,
            false,
            false,
        ),
        PageState::Loading => ("正在读取", "正在等待 Core 返回数据。", Info, true, false),
        PageState::Restricted(Restriction::SignIn) => (
            "需要管理授权",
            "此数据位于独立的管理面。客户端配对不会授予管理权限，请在 Core 管理端查看。",
            Notice,
            false,
            false,
        ),
        PageState::Restricted(Restriction::Forbidden) => (
            "没有读取权限",
            "当前身份无权查看此页面。重试不会更改权限。",
            Notice,
            false,
            false,
        ),
        PageState::Fault { retryable } => (
            "读取失败",
            "暂时无法从 Core 读取此页面。",
            Danger,
            false,
            *retryable,
        ),
        PageState::Ready { origin, rows } => {
            return CatalogContent::Ready {
                origin: *origin,
                rows: rows.iter().map(project_row).collect(),
            };
        }
    };
    CatalogContent::Notice {
        title,
        body,
        tone,
        busy,
        retry,
    }
}

pub(crate) fn matches(row: &ResultRow, query: &str) -> bool {
    if query.trim().is_empty() {
        return true;
    }
    let fields = [
        row.title.as_str(),
        row.state.as_str(),
        row.metadata.as_str(),
    ]
    .into_iter()
    .chain(row.facts.iter().map(|(_, value)| value.as_str()))
    .map(str::to_lowercase)
    .collect::<Vec<_>>();
    query
        .split_whitespace()
        .map(str::to_lowercase)
        .all(|term| fields.iter().any(|field| field.contains(&term)))
}

fn row(
    id: &str,
    title: &str,
    metadata: String,
    state: &str,
    tone: Tone,
    facts: Vec<(&'static str, String)>,
) -> ResultRow {
    ResultRow {
        id: id.into(),
        title: title.into(),
        metadata,
        state: state.into(),
        tone,
        facts,
    }
}

fn join(parts: &[Option<&str>]) -> String {
    parts
        .iter()
        .filter_map(|part| part.filter(|value| !value.trim().is_empty()))
        .collect::<Vec<_>>()
        .join(" · ")
}

fn facts(parts: &[(&'static str, Option<&str>)]) -> Vec<(&'static str, String)> {
    parts
        .iter()
        .filter_map(|(label, value)| {
            value
                .filter(|v| !v.trim().is_empty())
                .map(|v| (*label, v.to_owned()))
        })
        .collect()
}

fn with_lines(facts: &mut Vec<(&'static str, String)>, label: &'static str, lines: &[String]) {
    let value = lines
        .iter()
        .filter(|line| !line.trim().is_empty())
        .map(String::as_str)
        .collect::<Vec<_>>()
        .join("\n");
    if !value.is_empty() {
        facts.push((label, value));
    }
}

fn activity(item: &ActivityRow) -> ResultRow {
    use ActivityState::*;
    use Tone::*;
    let (state, tone) = match item.state {
        Unknown => ("状态未知", Neutral),
        Queued => ("排队中", Neutral),
        Running => ("进行中", Info),
        WaitingApproval => ("等待审批", Notice),
        Cancelling => ("正在请求取消", Notice),
        Completed => ("已完成", Success),
        Failed => ("失败", Danger),
        Cancelled => ("已取消", Neutral),
    };
    let note = match item.state {
        Cancelling => Some("尚未确认执行已停止。已完成的操作不会撤销。"),
        WaitingApproval => Some("此页面只显示等待审批的状态，不会提交审批。"),
        _ => None,
    };
    let mut details = facts(&[
        ("状态", Some(state)),
        ("类型", item.kind),
        ("任务 ID", Some(&item.id)),
        ("摘要", item.summary.as_deref()),
        ("提示", note),
        ("会话", item.session_title.as_deref()),
        ("登记时间", item.time.as_deref()),
        ("结束时间", item.ended.as_deref()),
        ("读取时已用时", item.elapsed.as_deref()),
        ("总用时", item.duration.as_deref()),
        ("失败代码", item.failure.as_deref()),
    ]);
    let steps = item
        .steps
        .iter()
        .map(|step| {
            join(&[
                Some(&step.title),
                step.time.as_deref(),
                step.succeeded
                    .map(|success| if success { "已完成" } else { "失败" }),
            ])
        })
        .collect::<Vec<_>>();
    with_lines(&mut details, "步骤", &steps);
    row(
        &item.id,
        &item.title,
        join(&[item.kind, item.time.as_deref()]),
        state,
        tone,
        details,
    )
}

fn capability(item: &CapabilityRow) -> ResultRow {
    let category = match item.kind {
        CapabilityKind::Unknown => "未分类",
        CapabilityKind::Tool => "工具",
        CapabilityKind::Model => "模型",
        CapabilityKind::Skill => "技能",
        CapabilityKind::Integration => "外部集成",
    };
    let (state, tone) = match item.state {
        CapabilityState::Available => ("可用", Tone::Success),
        CapabilityState::Unavailable => ("不可用", Tone::Danger),
        CapabilityState::Unknown => ("可用性未知", Tone::Neutral),
    };
    let mut details = facts(&[
        ("类别", Some(category)),
        ("状态", Some(state)),
        ("版本", item.version.as_deref()),
        ("说明", item.description.as_deref()),
        ("不可用原因", item.unavailable_reason.as_deref()),
    ]);
    with_lines(&mut details, "已报告的权限", &item.permissions);
    row(
        &item.id,
        &item.title,
        join(&[Some(category), item.version.as_deref()]),
        state,
        tone,
        details,
    )
}

fn memory(item: &MemoryRow) -> ResultRow {
    let scope = match item.scope {
        MemoryScope::Unknown => "未知范围",
        MemoryScope::Session => "会话",
        MemoryScope::Global => "全局",
    };
    let (state, tone) = match item.state {
        MemoryState::Unknown => ("状态未知", Tone::Neutral),
        MemoryState::Staging => ("待确认", Tone::Notice),
        MemoryState::Active => ("已生效", Tone::Success),
        MemoryState::Archived => ("已归档", Tone::Neutral),
        MemoryState::Superseded => ("已被替换", Tone::Neutral),
    };
    let text = if item.text.trim().is_empty() {
        "未返回正文"
    } else {
        &item.text
    };
    let mut title = text
        .trim()
        .lines()
        .find(|line| !line.trim().is_empty())
        .unwrap_or("未返回正文")
        .chars()
        .take(68)
        .collect::<String>();
    if title.len() < text.trim().len() {
        title.push('…');
    }
    let mut details = facts(&[
        ("记忆原文", Some(text)),
        ("范围", Some(scope)),
        ("状态", Some(state)),
        ("来源", item.namespace.as_deref()),
        ("时间", item.time.as_deref()),
    ]);
    with_lines(&mut details, "标签", &item.tags);
    row(
        &item.id,
        &title,
        join(&[Some(scope), item.namespace.as_deref(), item.time.as_deref()]),
        state,
        tone,
        details,
    )
}

fn module(item: &ModuleRow) -> ResultRow {
    let (state, tone) = match item.state {
        ModuleState::Unknown => ("状态未知", Tone::Neutral),
        ModuleState::Online => ("已连接", Tone::Success),
        ModuleState::Offline => ("未连接", Tone::Neutral),
    };
    let mut details = facts(&[
        ("实例", item.instance.as_deref()),
        ("状态", Some(state)),
        ("版本", item.version.as_deref()),
        ("说明", item.description.as_deref()),
    ]);
    with_lines(&mut details, "登记的页面", &item.readable_page_titles);
    row(
        &item.id,
        &item.title,
        join(&[item.instance.as_deref(), item.version.as_deref()]),
        state,
        tone,
        details,
    )
}

fn skill(item: &SkillRow) -> ResultRow {
    let (state, tone) = match item.state {
        SkillState::Unknown => ("状态未知", Tone::Neutral),
        SkillState::Enabled => ("已启用", Tone::Success),
        SkillState::Disabled => ("已停用", Tone::Neutral),
        SkillState::Pending => ("待审核", Tone::Notice),
        SkillState::Unavailable => ("不可用", Tone::Danger),
    };
    let pending =
        (item.awaiting_review && item.state != SkillState::Pending).then_some("另有待审提案");
    let revision = item.revision.map(|number| format!("修订 {number}"));
    let details = facts(&[
        ("状态", Some(state)),
        ("来源", item.source.as_deref()),
        ("版本", revision.as_deref()),
        ("说明", item.description.as_deref()),
        ("不可用原因", item.unavailable_reason.as_deref()),
        ("提案", pending),
    ]);
    row(
        &item.id,
        &item.title,
        join(&[item.source.as_deref(), revision.as_deref(), pending]),
        state,
        tone,
        details,
    )
}

fn setting(item: &SettingRow) -> ResultRow {
    let group = match item.group {
        SettingGroup::Connection => "连接",
        SettingGroup::Appearance => "外观",
        SettingGroup::Notifications => "通知",
        SettingGroup::Application => "应用",
    };
    let value = if item.value.trim().is_empty() {
        "未报告"
    } else {
        &item.value
    };
    row(
        &item.id,
        &item.title,
        group.into(),
        value,
        Tone::Neutral,
        facts(&[
            ("分类", Some(group)),
            ("当前值", Some(value)),
            ("说明", item.description.as_deref()),
        ]),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn search_can_combine_chinese_and_case_insensitive_catalog_fields() {
        let row = capability(&CapabilityRow {
            id: "example".into(),
            title: "示例 Web".into(),
            kind: CapabilityKind::Integration,
            state: CapabilityState::Unavailable,
            version: None,
            description: None,
            unavailable_reason: None,
            permissions: vec![],
        });
        assert!(matches(&row, "web 不可用"));
        assert!(!matches(&row, "web 活动"));
    }
}
