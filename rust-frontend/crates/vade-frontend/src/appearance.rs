//! Device-local, non-sensitive appearance preference. Never use this store for Core credentials.
use dioxus::prelude::*;

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
enum Theme { #[default] System, Light, Dark }

impl Theme {
    const ALL: [Self; 3] = [Self::System, Self::Light, Self::Dark];
    const fn id(self) -> &'static str { match self { Self::System => "system", Self::Light => "light", Self::Dark => "dark" } }
    const fn label(self) -> &'static str { match self { Self::System => "跟随系统", Self::Light => "浅色", Self::Dark => "深色" } }
    fn parse(raw: &str) -> Self { Self::ALL.into_iter().find(|item| item.id() == raw).unwrap_or_default() }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Appearance { mode: Theme, not_saved: bool }

pub fn use_appearance() -> Signal<Appearance> {
    use_signal(|| Appearance { mode: store::read(), not_saved: false })
}

#[component]
pub fn AppearanceHost(appearance: Signal<Appearance>) -> Element {
    let mode = appearance().mode.id();
    rsx! { span { hidden: true, aria_hidden: "true", "data-vade-appearance": mode } }
}

#[component]
pub fn AppearanceCard(mut appearance: Signal<Appearance>) -> Element {
    let current = appearance();
    rsx! {
        section { class: "vade-connection-card vade-settings-card vade-frost-card", aria_label: "本机设置",
            fieldset { class: "vade-theme-picker",
                legend { "外观" }
                div { class: "vade-theme-choices",
                    for mode in Theme::ALL {
                        label { class: "vade-theme-choice vade-frost-chip", key: "{mode.id()}",
                            input { r#type: "radio", name: "vade-appearance", value: mode.id(), checked: current.mode == mode,
                                onchange: move |_| appearance.set(Appearance { mode, not_saved: store::write(mode).is_err() }),
                            }
                            span { "{mode.label()}" }
                        }
                    }
                }
            }
            if current.not_saved { p { class: "vade-inline-notice", role: "status", "无法保存到本机，此设置仅在本次生效。" } }
            details { class: "vade-about",
                summary { "关于 Vade" }
                dl {
                    div { dt { "Rust 客户端版本" } dd { {env!("CARGO_PKG_VERSION")} } }
                    div { dt { "客户端许可" } dd { {env!("CARGO_PKG_LICENSE")} } }
                }
            }
        }
    }
}

#[cfg(all(feature = "web", target_arch = "wasm32"))]
mod store {
    use super::Theme;
    const KEY: &str = "vade.rust.appearance.theme";
    fn storage() -> Option<web_sys::Storage> { web_sys::window()?.local_storage().ok().flatten() }
    pub fn read() -> Theme {
        storage().and_then(|s| s.get_item(KEY).ok().flatten()).as_deref().map(Theme::parse).unwrap_or_default()
    }
    pub fn write(theme: Theme) -> Result<(), ()> {
        let storage = storage().ok_or(())?;
        storage.set_item(KEY, theme.id()).map_err(|_| ())?;
        (storage.get_item(KEY).ok().flatten().as_deref() == Some(theme.id())).then_some(()).ok_or(())
    }
}

#[cfg(all(feature = "desktop", not(target_arch = "wasm32")))]
mod store {
    use super::Theme;
    use std::fs;
    use std::io::{self, Read, Write};
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};
    static NEXT: AtomicU64 = AtomicU64::new(0);
    fn path() -> Option<PathBuf> { Some(crate::webview_profile()?.parent()?.join("appearance-theme")) }
    pub fn read() -> Theme {
        let Some(mut file) = path().and_then(|p| fs::File::open(p).ok()).map(|f| f.take(16)) else { return Theme::System };
        let mut text = String::new();
        if file.read_to_string(&mut text).is_err() { return Theme::System; }
        Theme::parse(&text)
    }
    pub fn write(mode: Theme) -> Result<(), ()> {
        let path = path().ok_or(())?;
        fs::create_dir_all(path.parent().ok_or(())?).map_err(|_| ())?;
        let tmp = path.with_extension(format!("{}.{}.tmp", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
        let mut file = fs::OpenOptions::new().write(true).create_new(true).open(&tmp).map_err(|_| ())?;
        let done = (|| -> io::Result<()> {
            file.write_all(mode.id().as_bytes())?;
            file.sync_all()?;
            drop(file);
            fs::rename(&tmp, &path)
        })();
        if done.is_err() { let _ = fs::remove_file(tmp); }
        done.map_err(|_| ())
    }
}

#[cfg(not(any(all(feature = "web", target_arch = "wasm32"), all(feature = "desktop", not(target_arch = "wasm32")))))]
mod store {
    use super::Theme;
    pub fn read() -> Theme { Theme::System }
    pub fn write(_: Theme) -> Result<(), ()> { Err(()) }
}

#[cfg(test)]
mod tests {
    use super::Theme;
    #[test]
    fn only_fixed_identifiers_roundtrip() {
        for t in Theme::ALL { assert_eq!(Theme::parse(t.id()), t); }
        for invalid in ["", "DARK", " light", "dark\n", "0", "inherit", "dark; color:red"] {
            assert_eq!(Theme::parse(invalid), Theme::System);
        }
    }
}
