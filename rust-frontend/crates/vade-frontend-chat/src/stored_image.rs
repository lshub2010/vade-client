use std::rc::Rc;

use dioxus::prelude::*;
use vade_frontend_core::{ClientError, FrontendClient, StoredImageTarget};

/// UI calls only typed stored-image actions, without access to bytes, locators or credentials.
#[derive(Clone)]
pub struct StoredImageReader(Rc<dyn FrontendClient>);
impl StoredImageReader {
    pub fn new(client: Rc<dyn FrontendClient>) -> Self { Self(client) }
}
impl PartialEq for StoredImageReader {
    fn eq(&self, other: &Self) -> bool { Rc::ptr_eq(&self.0, &other.0) }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Phase { Idle, Preparing, Ready, Notice(&'static str) }

#[component]
pub(super) fn StoredImageControls(target: StoredImageTarget, reader: StoredImageReader) -> Element {
    let mut phase = use_signal(|| (target.clone(), Phase::Idle));
    // A same-room remount/new snapshot can reuse the element, not its previous read grant.
    let shown = if phase.read().0 == target { phase.read().1 } else { Phase::Idle };
    let mut prepare = {
        let target = target.clone();
        let reader = reader.clone();
        move || {
            if phase.peek().0 == target && phase.peek().1 == Phase::Preparing { return; }
            phase.set((target.clone(), Phase::Preparing));
            let target = target.clone();
            let reader = reader.clone();
            spawn(async move {
                let result = reader.0.prepare_stored_image(target.clone()).await;
                if phase.peek().0 != target { return; }
                phase.set((target, match result {
                    Ok(()) => Phase::Ready,
                    Err(err) => Phase::Notice(error_copy(err)),
                }));
            });
        }
    };
    let mut save = move || {
        if phase.peek().0 != target || phase.peek().1 != Phase::Ready { return; }
        let result = reader.0.save_stored_image(&target);
        phase.set((target.clone(), Phase::Notice(match result {
            Ok(()) => "已请求浏览器保存。",
            Err(err) => error_copy(err),
        })));
    };
    rsx! {
        button { class: "chat-button vade-frost-chip", r#type: "button",
            aria_disabled: (shown == Phase::Preparing).to_string(),
            aria_busy: (shown == Phase::Preparing).to_string(),
            onclick: move |_| {
                match shown { Phase::Ready => save(), Phase::Preparing => {}, _ => prepare() }
            },
            match shown {
                Phase::Ready => "保存图片",
                Phase::Preparing => "正在准备…",
                _ => "准备下载图片",
            }
        }
        if let Phase::Notice(notice) = shown { span { class: "chat-attachment-meta", role: "status", "{notice}" } }
    }
}

fn error_copy(error: ClientError) -> &'static str {
    match error {
        ClientError::Unsupported => "当前 Core 不支持已上传图片的安全下载。",
        ClientError::PairingChanged => "会话或登录已更换，请重新选择该图片。",
        ClientError::Busy => "正在准备另一张图片。",
        ClientError::PermissionDenied | ClientError::NotFound => "图片不可用，或当前登录没有读取权限。",
        _ => "未能校验图片。没有保存任何文件。",
    }
}
