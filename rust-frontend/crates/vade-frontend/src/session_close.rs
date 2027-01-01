use dioxus::prelude::*;
use vade_frontend_chat::{DraftBook, SendPhase};
use vade_frontend_core::{SessionCloseTarget, SessionId};

pub(crate) fn empty_confirmable_draft(drafts: &DraftBook, session: &SessionId) -> bool {
    drafts.text(session).is_empty()
        && !matches!(drafts.phase(session), SendPhase::Sending | SendPhase::Unconfirmed)
}

#[component]
pub(crate) fn SessionClose(
    #[props(!optional)] offer: Option<SessionCloseTarget>,
    drafts: Signal<DraftBook>,
    busy: bool,
    closed: bool,
    needs_review: bool,
    on_close: EventHandler<SessionCloseTarget>,
    on_review: EventHandler<()>,
) -> Element {
    let mut armed = use_signal(|| None::<SessionCloseTarget>);
    let mut sent = use_signal(|| false);
    let candidate = offer.filter(|target| empty_confirmable_draft(&drafts.read(), target.session_id()));
    let armed_now = armed();
    let visible = candidate.is_some() || armed_now.is_some() || sent() || needs_review;
    if !visible { return rsx! {}; }
    let can_activate = !busy && !closed && !needs_review && candidate.is_some()
        && (armed_now.is_none() || armed_now.as_ref() == candidate.as_ref());
    let button_name = if closed { "会话已结束" } else if busy && sent() { "正在核对会话是否已结束…" }
        else if armed_now.is_some() { "确认结束会话" } else { "结束会话" };
    let clicked = candidate.clone();
    rsx! {
        section { class: "chat-rail", aria_label: "结束会话",
            button { class: "vade-button vade-frost-chip", r#type: "button",
                aria_disabled: (!can_activate).to_string(),
                aria_describedby: if armed_now.is_some() && !closed && !needs_review { "vade-close-session-copy" } else { "" },
                onclick: move |_| {
                    if !can_activate { return; }
                    let Some(target) = clicked.clone() else { return; };
                    if armed.peek().as_ref() == Some(&target) {
                        sent.set(true);
                        on_close.call(target);
                    } else {
                        armed.set(Some(target));
                    }
                },
                "{button_name}"
            }
            if let Some(confirmed) = &armed_now && !closed && !needs_review {
                p { class: "chat-rail-hint", id: "vade-close-session-copy",
                    if candidate.as_ref() == Some(confirmed) {
                        "结束不可撤销。历史仍可查看和搜索，但不能再在这个会话中发消息。"
                    } else if !busy {
                        "会话状态已变化，未发送结束请求。"
                    } else {
                        "正在等待 Core 确认；未收到结果前不会重复发送。"
                    }
                }
                if !busy {
                    button { class: "vade-button vade-frost-chip", r#type: "button",
                        onclick: move |_| { armed.set(None); sent.set(false); }, "取消"
                    }
                }
            }
            if needs_review {
                button { class: "vade-button vade-frost-chip", r#type: "button",
                    aria_disabled: busy.to_string(),
                    onclick: move |_| if !busy { on_review.call(()); }, "刷新会话核对"
                }
            }
        }
    }
}
