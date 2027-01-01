use dioxus::prelude::VirtualDom;
use vade_frontend_pages::{
    ActivityRow, ActivityState, DataOrigin, MemoryRow, MemoryScope, MemoryState, PageState,
    Restriction, SecondaryPage, SecondaryPageProps, SecondaryRoute, SecondarySnapshot, SkillRow,
    SkillState,
};

fn render(route: SecondaryRoute, snapshot: SecondarySnapshot, disconnected: bool) -> String {
    render_with_heading(route, snapshot, disconnected, None)
}

fn render_with_heading(route: SecondaryRoute, snapshot: SecondarySnapshot, disconnected: bool, external_heading: Option<&'static str>) -> String {
    let mut dom = VirtualDom::new_with_props(
        SecondaryPage,
        SecondaryPageProps {
            route,
            snapshot,
            disconnected,
            external_heading,
            on_retry: None,
            toolbar: None,
        },
    );
    dom.rebuild_in_place();
    dioxus_ssr::render(&dom)
}

#[test]
fn hosted_page_has_no_second_title_and_keeps_its_accessible_name() {
    let html = render_with_heading(SecondaryRoute::Activity, SecondarySnapshot::default(), false, Some("vade-page-title"));
    assert!(!html.contains("<h1"));
    assert!(html.contains("aria-labelledby=\"vade-page-title\""));
    assert!(html.contains("此页面未接入 Core"));
}

#[test]
fn all_six_routes_show_heading_and_missing_adapter_not_fake_rows() {
    for (route, title) in [
        (SecondaryRoute::Activity, "任务时间线"),
        (SecondaryRoute::Capabilities, "能力目录"),
        (SecondaryRoute::Memory, "记忆库"),
        (SecondaryRoute::Modules, "模块"),
        (SecondaryRoute::Skills, "技能库"),
        (SecondaryRoute::Profile, "工作区设置"),
    ] {
        let html = render(route, SecondarySnapshot::default(), false);
        assert!(html.contains("<h1") && html.contains(title));
        assert!(html.contains("此页面未接入 Core"));
        assert!(!html.contains("<details") && !html.contains("重新读取"));
    }
}

#[test]
fn disconnected_loading_empty_denied_and_fault_never_collapse_into_one_state() {
    let route = SecondaryRoute::Memory;
    assert!(render(route, SecondarySnapshot::default(), true).contains("Core 未连接"));
    for (state, wanted, not_wanted) in [
        (PageState::Loading, "正在读取", "没有记录"),
        (
            PageState::Restricted(Restriction::Forbidden),
            "没有读取权限",
            "重新读取",
        ),
        (
            PageState::Restricted(Restriction::SignIn),
            "需要管理授权",
            "重新读取",
        ),
        (
            PageState::Fault { retryable: false },
            "读取失败",
            "重新读取",
        ),
        (PageState::Fault { retryable: true }, "读取失败", "重新读取"),
        (
            PageState::Ready {
                origin: DataOrigin::Live,
                rows: vec![],
            },
            "没有记录",
            "正在读取",
        ),
    ] {
        let html = render(
            route,
            SecondarySnapshot {
                memory: Some(state),
                ..Default::default()
            },
            false,
        );
        assert!(
            html.contains(wanted) && !html.contains(not_wanted),
            "expected {wanted}"
        );
    }
}

#[test]
fn fixture_marked_and_cancelling_does_not_claim_execution_stopped() {
    let html = render(
        SecondaryRoute::Activity,
        SecondarySnapshot {
            activity: Some(PageState::Ready {
                origin: DataOrigin::Fixture,
                rows: vec![ActivityRow {
                    id: "test-row-only".into(),
                    title: "离线示例任务".into(),
                    state: ActivityState::Cancelling,
                    summary: None,
                    kind: None,
                    elapsed: None,
                    ended: None,
                    time: None,
                    session_title: None,
                    duration: None,
                    failure: None,
                    steps: vec![],
                }],
            }),
            ..Default::default()
        },
        false,
    );
    assert!(html.contains("离线示例 · 未连接 Core") && html.contains("只读"));
    assert!(html.contains("<details") && html.contains("<summary"));
    assert!(html.contains("for=\"vd-secondary-search-activity\""));
    assert!(html.contains("type=\"search\"") && html.contains("vade-field vade-frost-input"));
    assert!(!html.contains("placeholder="));
    assert!(html.contains("正在请求取消") && html.contains("尚未确认执行已停止"));
    assert!(!html.contains("取消任务"));
}

#[test]
fn records_remain_safe_plain_text_and_skill_proposals_are_distinct() {
    let html = render(
        SecondaryRoute::Memory,
        SecondarySnapshot {
            memory: Some(PageState::Ready {
                origin: DataOrigin::Fixture,
                rows: vec![MemoryRow {
                    id: "fixture-memory".into(),
                    text: "第一行\n<img src=x>".into(),
                    scope: MemoryScope::Global,
                    state: MemoryState::Active,
                    namespace: None,
                    time: None,
                    tags: vec![],
                }],
            }),
            ..Default::default()
        },
        false,
    );
    assert!(html.contains("第一行\n&#60;img src=x&#62;") && !html.contains("<img"));
    let html = render(
        SecondaryRoute::Skills,
        SecondarySnapshot {
            skills: Some(PageState::Ready {
                origin: DataOrigin::Fixture,
                rows: vec![SkillRow {
                    id: "fixture-skill".into(),
                    title: "离线示例技能".into(),
                    state: SkillState::Unavailable,
                    description: None,
                    source: None,
                    revision: Some(2),
                    awaiting_review: true,
                    unavailable_reason: None,
                }],
            }),
            ..Default::default()
        },
        false,
    );
    assert!(html.contains("不可用") && html.contains("另有待审提案"));
}


#[test]
fn activity_filtered_empty_and_escaped_details() {
    let s = render(SecondaryRoute::Activity, SecondarySnapshot {
        activity: Some(PageState::Ready {origin: DataOrigin::Live, rows: vec![] }),
        activity_filtered: true, ..Default::default()
    },false);
    assert!(s.contains("没有匹配的任务") && !s.contains("当前没有任务"));
    let s = render(SecondaryRoute::Activity, SecondarySnapshot {
        activity: Some(PageState::Ready {origin: DataOrigin::Live, rows: vec![ActivityRow {
            id: "fixture".into(), title: "Exact detail".into(), state: ActivityState::Failed,
            summary: Some("<img src=x>".into()), kind:Some("子代理"), time: Some("2026-12-19 01:00:00 UTC".into()),
            ended:Some("2026-12-19 01:00:01 UTC".into()), elapsed:None, duration:Some("1 秒".into()),
            session_title: Some("session-1".into()), failure: Some("DECLINED".into()),steps:vec![],
        }] }), ..Default::default()
    },false);
    assert!(s.contains("失败代码") && s.contains("总用时") && s.contains("结束时间"));
    assert!(s.contains("子代理") && s.contains("UTC") && s.contains("&#60;img src=x&#62;") && !s.contains("<img"));
    assert!(!s.contains("读取日志") && !s.contains("取消任务"));
}
