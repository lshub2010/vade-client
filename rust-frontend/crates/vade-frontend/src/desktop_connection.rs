//! Production native UI only; no connection, secrets, or automatic network requests.
use dioxus::prelude::*;

const RELEASE: &str = "https://github.com/lshub2010/vade-client/releases/tag/v0.8.0-beta.1";
const GUIDE: &str = "https://github.com/lshub2010/Vade/blob/d182c0d120a5c829d52c3f368ac568257fce94e7/docs/PAIRING.md";

#[component]
pub(crate) fn DesktopConnectionCard() -> Element {
    rsx! {
        section {
            class: "vade-connection-card vade-native-connection vade-frost-card",
            aria_labelledby: "vade-native-connection-status",
            span { class: "vade-native-connection-status vade-frost-chip", "未连接 Core" }
            h2 { id: "vade-native-connection-status", "此桌面预览还不能连接" }
            p { "Rust 桌面版尚未接入原生设备配对，不会读取或复用浏览器的配对凭据。" }
            div { class: "vade-native-connection-next",
                h3 { "现在怎么连接" }
                p { "使用与你的 Core 配套的已发布客户端。若已把 Web 客户端部署在 Core 的同一 HTTPS 源，也可在浏览器打开该站点。首次登记设备与浏览器配对是两件事。" }
                nav { class: "vade-native-connection-links", aria_label: "连接帮助",
                    a { href: RELEASE, class: "vade-button vade-frost-chip", rel: "noreferrer", "查看配套客户端发行版 ↗" }
                    a { href: GUIDE, class: "vade-button vade-frost-chip", rel: "noreferrer", "查看配对指南 ↗" }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_preview_is_honest_and_has_only_fixed_help_links() {
        let html = dioxus_ssr::render_element(rsx! { DesktopConnectionCard {} });
        assert!(html.contains("未连接 Core"));
        assert!(html.contains("还不能连接"));
        assert_eq!(html.matches("href=\"").count(), 2);
        assert!(html.contains(RELEASE) && html.contains(GUIDE));
        for control in ["<form", "<input", "<button", "pair_code=", "localhost", "127.0.0.1"] {
            assert!(!html.contains(control), "unexpected preview control: {control}");
        }
    }
}
