//! The official Admin browser is a separate authority. This module only builds
//! an inert link to a deployment-configured HTTPS origin and a fixed SPA route.
use dioxus::prelude::*;
#[cfg(any(test,all(feature="web",target_arch="wasm32")))]
use url::Url;
use vade_frontend_pages::{SECONDARY_STYLESHEET, SecondaryRoute};

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum AdminDestination { Memory, Skills }

impl AdminDestination {
    pub(crate) fn from_section(route: SecondaryRoute) -> Option<Self> {
        match route {
            SecondaryRoute::Memory => Some(Self::Memory),
            SecondaryRoute::Skills => Some(Self::Skills),
            _ => None,
        }
    }

    fn fragment(self) -> &'static str {
        match self { Self::Memory => "/memory", Self::Skills => "/skills" }
    }

    fn link_label(self) -> &'static str {
        match self {
            Self::Memory => "在官方管理端打开记忆",
            Self::Skills => "在官方管理端打开技能",
        }
    }
}

#[derive(Clone, PartialEq)]
struct AdminLink {
    origin: String,
    href: String,
}

#[cfg(any(test,all(feature="web",target_arch="wasm32")))]
fn pure_https_origin(raw: &str) -> Option<Url> {
    // URL's WHATWG parser deliberately tolerates slash, whitespace, userinfo
    // and dot-segment spellings for browsers. Deployment config is narrower:
    // a literal HTTPS origin, optionally ending in a single slash.
    if raw.len() > 512 || !raw.is_ascii() || raw.bytes().any(|b| {
        b.is_ascii_control() || b==b' ' || matches!(b,b'@'|b'?'|b'#'|b'%'|b'\\')
    }) { return None; }
    let suffix = raw.strip_prefix("https://")?;
    let authority = suffix.strip_suffix('/').unwrap_or(suffix);
    if authority.is_empty() || authority.contains('/') || authority.ends_with(':') { return None; }
    let url = Url::parse(raw).ok()?;
    if url.scheme()!="https" || url.host_str()?.ends_with('.') || !url.username().is_empty()
        || url.password().is_some() || url.path()!="/" || url.query().is_some()
        || url.fragment().is_some() || url.port()==Some(0)
    { return None; }
    Some(url)
}

#[cfg(any(test,all(feature="web",target_arch="wasm32")))]
fn configured_link(admin: Option<&str>, data_origin: &str, destination: AdminDestination) -> Option<AdminLink> {
    let mut url = pure_https_origin(admin?)?;
    // Compare browser-canonical origins. A different port is insufficient
    // because Secure, host-only cookies are still shared across ports.
    let data = pure_https_origin(data_origin)?;
    if url.origin() == data.origin() || url.host() == data.host() { return None; }
    let origin = url.origin().ascii_serialization();
    url.set_fragment(Some(destination.fragment()));
    Some(AdminLink { origin, href:url.into() })
}

#[cfg(all(feature="web", target_arch="wasm32"))]
fn deployment_link(destination: AdminDestination) -> Option<AdminLink> {
    let window = web_sys::window()?;
    let top = window.top().ok()??;
    if !window.is_secure_context() || !js_sys::Object::is(window.as_ref(),top.as_ref()) {
        return None;
    }
    configured_link(option_env!("VADE_ADMIN_HTTPS_ORIGIN"), &window.location().origin().ok()?, destination)
}

#[cfg(not(all(feature="web", target_arch="wasm32")))]
fn deployment_link(_: AdminDestination) -> Option<AdminLink> { None }

#[component]
pub(crate) fn AdminHandoff(destination: AdminDestination) -> Element {
    rsx! { AdminHandoffPanel { destination, link:deployment_link(destination) } }
}

#[component]
fn AdminHandoffPanel(destination: AdminDestination, link: Option<AdminLink>) -> Element {
    let label = destination.link_label();
    rsx! {
        section { class:"vd-secondary", aria_labelledby:"vade-page-title",
            document::Stylesheet { href:SECONDARY_STYLESHEET }
            div { class:"vd-secondary-panel vd-secondary-state vade-frost-card",
                h2 { "需要管理授权" }
                p { "记忆和技能在独立的 Core 管理端。客户端配对不会授予管理权限。" }
                if let Some(link)=link {
                    p { "管理端：{link.origin}" }
                    a { class:"vd-secondary-button vade-frost-chip",
                        href: "{link.href}", target:"_blank", rel:"noopener noreferrer", "referrerpolicy":"no-referrer",
                        "{label} ↗"
                    }
                } else {
                    p { "此客户端未提供管理端地址。请向 Core 管理员确认独立 HTTPS 管理地址，再用系统浏览器打开。" }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    const DATA: &str="https://data.example.invalid";
    const ADMIN: &str="https://admin.example.invalid:8444";
    #[test]
    fn accepts_only_canonical_separate_https_authority_with_fixed_spa_fragment() {
        let link=configured_link(Some(ADMIN),DATA,AdminDestination::Memory).unwrap();
        assert_eq!(link.origin,ADMIN);
        assert_eq!(link.href,format!("{ADMIN}/#/memory"));
        let canonical=configured_link(Some("https://ADMIN.example.invalid:443/"),DATA,AdminDestination::Skills).unwrap();
        assert_eq!(canonical.href,"https://admin.example.invalid/#/skills");
        let ipv6=configured_link(Some("https://[::1]:9444"),DATA,AdminDestination::Skills).unwrap();
        assert_eq!(ipv6.href,"https://[::1]:9444/#/skills");
        for raw in [DATA,"https://DATA.example.invalid:443/","https://data.example.invalid:8444","http://127.0.0.1:8444",
            "https://", "https:///admin.example.invalid", "https://admin.example.invalid:",
            "https://admin.example.invalid:0", "https://admin.example.invalid.",
            "https://admin.example.invalid/a/..", "https://admin.example.invalid//",
            "https://admin.example.invalid/.", "https://admin.example.invalid/%2e",
            "https://admin.example.invalid/#/skills", "https://admin.example.invalid/?",
            "https://admin.example.invalid/?secret=redacted","https://user@admin.example.invalid",
            "https://@admin.example.invalid", "https://a:pw@admin.example.invalid",
            "https://a\\b.example.invalid"," https://admin.example.invalid","https://a.example.invalid\n",
            "javascript:alert(1)", "//admin.example.invalid",
        ] {
            assert!(configured_link(Some(raw),DATA,AdminDestination::Memory).is_none(),"{raw}");
        }
        assert!(configured_link(None,DATA,AdminDestination::Skills).is_none());
        assert!(configured_link(Some(ADMIN),"http://127.0.0.1:8765",AdminDestination::Skills).is_none());
    }

    #[test]
    fn no_network_element_or_login_form_fallback_and_explicit_link_safe_attributes() {
        let disconnected=dioxus_ssr::render_element(rsx! { AdminHandoffPanel { destination:AdminDestination::Memory, link:None } });
        assert!(disconnected.contains("需要管理授权") && disconnected.contains("未提供管理端地址"));
        let link=configured_link(Some(ADMIN),DATA,AdminDestination::Skills);
        let configured=dioxus_ssr::render_element(rsx!{ AdminHandoffPanel { destination:AdminDestination::Skills, link } });
        assert_eq!(configured.matches("<a ").count(),1);
        for needle in ["https://admin.example.invalid:8444/#/skills","target=\"_blank\"","rel=\"noopener noreferrer\"","referrerpolicy=\"no-referrer\""] {
            assert!(configured.contains(needle),"{needle}: {configured}");
        }
        assert!(!disconnected.contains("<a "));
        for snippet in ["/admin/api/","<form", "<input","<iframe", "csrf", "access_token"] {
            assert!(!configured.contains(snippet) && !disconnected.contains(snippet));
        }
    }
}
