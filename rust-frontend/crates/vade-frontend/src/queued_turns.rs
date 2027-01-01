use std::rc::Rc;

use dioxus::{events::MountedData, prelude::*};
use vade_frontend_core::{QueuedCancelTarget, QueuedTurn};

#[derive(Clone, PartialEq, Eq)]
struct FocusedRow {
    turn_id: String,
    position: usize,
}

fn control_id(turn_id: &str) -> String { format!("vade-queue-control-{turn_id}") }

#[cfg(all(feature = "web", target_arch = "wasm32"))]
fn control_focused(turn_id: &str) -> bool {
    web_sys::window().and_then(|w| w.document()).and_then(|d| d.active_element())
        .is_some_and(|element| element.id() == control_id(turn_id))
}

#[cfg(not(all(feature = "web", target_arch = "wasm32")))]
fn control_focused(_turn_id: &str) -> bool { false } // There is no native queue adapter.

#[component]
pub(crate) fn QueuedTurns(
    rows: Vec<QueuedTurn>, busy: bool, can_write: bool,
    on_cancel: EventHandler<QueuedCancelTarget>,
) -> Element {
    let mut focused = use_signal(|| None::<FocusedRow>);
    let mut heading = use_signal(|| None::<Rc<MountedData>>);
    let mut hold_heading = use_signal(|| false);
    let departed = focused().filter(|focused|
        can_write && !rows.iter().any(|row| row.turn_id == focused.turn_id));
    let handoff = departed.as_ref().map(|row| row.turn_id.clone());
    use_effect(use_reactive!(|handoff| {
        if let Some(turn) = handoff {
            spawn(async move {
                if !focused.peek().as_ref().is_some_and(|row| row.turn_id == turn) || !control_focused(&turn) {
                    return;
                }
                let Some(target) = heading.peek().clone() else { return; };
                hold_heading.set(true);
                if target.set_focus(true).await.is_err() {
                    hold_heading.set(false);
                }
            });
        }
    }));

    // Keep the exact outgoing control mounted until focus moves off it. This
    // also lets an empty queue keep its heading for the keyboard handoff.
    if rows.is_empty() && departed.is_none() && !hold_heading() { return rsx! {}; }
    let count = rows.len();
    let mut rendered = rows.into_iter().map(|row| (row, false)).collect::<Vec<_>>();
    if let Some(left) = departed {
        let at = left.position.saturating_sub(1).min(rendered.len());
        rendered.insert(at, (QueuedTurn {
            turn_id: left.turn_id, position: left.position, excerpt: None, cancel: None,
        }, true));
    }

    rsx! {
        section { class: "chat-rail", aria_labelledby: "vade-queued-turns-title", aria_busy: busy.to_string(),
            div { class: "chat-rail-head",
                h2 { id: "vade-queued-turns-title", tabindex: "-1",
                    onmounted: move |event| heading.set(Some(event.data())),
                    onblur: move |_| hold_heading.set(false),
                    "等待生成 · {count}"
                }
            }
            ol { class: "chat-session-scroll chat-session-list",
                for (row, departed) in rendered {
                    {
                        let turn = row.turn_id;
                        let id = control_id(&turn);
                        let tail: String = turn.chars().rev().take(8).collect::<Vec<_>>().into_iter().rev().collect();
                        let position = row.position;
                        let label = if departed { format!("回合尾号 {tail} 已离开队列") }
                            else { format!("取消排队第 {position} 项，回合尾号 {tail}") };
                        let target = row.cancel.filter(|_| !busy && can_write);
                        let tracked = FocusedRow { turn_id: turn.clone(), position };
                        rsx! {
                            li { key: "{turn}", class: "chat-rail-hint", style: "overflow-wrap:anywhere;",
                                span {
                                    if departed { "已离开队列 · {tail}" }
                                    else { "第 {position} 项 · {tail}" }
                                }
                                if let Some(text) = row.excerpt { p { "{text}" } }
                                if can_write {
                                    button { id: "{id}", class: "vade-button vade-frost-chip", r#type: "button",
                                        aria_disabled: target.is_none().to_string(), aria_label: "{label}", title: "{label}",
                                        onfocus: move |_| focused.set(Some(tracked.clone())),
                                        onblur: move |_| {
                                            if focused.peek().as_ref().is_some_and(|value| value.turn_id == turn) {
                                                focused.set(None);
                                            }
                                        },
                                        onclick: move |_| if let Some(target) = &target { on_cancel.call(target.clone()); },
                                        if departed { "已离开队列" } else { "取消排队" }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
