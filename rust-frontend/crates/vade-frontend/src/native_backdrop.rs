//! Windows host only. No screenshot capture, external process, or IPC/API for page code.
//! DWM draws the pixels below the HWND; the WebView never receives them.
use std::{rc::Rc, sync::Arc};

use dioxus::prelude::*;
use dioxus::core::schedule_update;
use dioxus_desktop::{
    DesktopContext, WindowBuilder,
    tao::{event::Event as TaoEvent, event::WindowEvent, platform::windows::WindowBuilderExtWindows, window::Theme},
    use_window, use_wry_event_handler,
};
use windows::{
    Foundation::TypedEventHandler,
    UI::ViewManagement::{AccessibilitySettings, UISettings},
};
use windows_version::OsVersion;

const ON: &str = "document.documentElement.setAttribute('data-vade-native-backdrop','acrylic')";
const OFF: &str = "document.documentElement.removeAttribute('data-vade-native-backdrop')";

fn supported() -> bool {
    // Do not enter window-vibrancy's legacy undocumented composition path on older builds.
    // 22621 is Microsoft's first supported, non-Insider system backdrop API.
    let os = OsVersion::current();
    os.major >= 10 && os.build >= 22621
}

pub fn prepare_window(window: WindowBuilder) -> WindowBuilder {
    // No opaque Win32 redirection bitmap above DWM; leave the WebView's own paint opaque
    // until the material succeeds. Do not change hit testing, decorations or drag behavior.
    window.with_no_redirection_bitmap(supported())
}

struct SystemPreferences {
    ui: UISettings,
    accessibility: AccessibilitySettings,
    effects_token: Option<i64>,
    contrast_token: Option<i64>,
}

impl SystemPreferences {
    fn watch(wake: Arc<dyn Fn() + Send + Sync>) -> Option<Self> {
        if !supported() { return None; }
        let ui = UISettings::new().ok()?;
        let accessibility = AccessibilitySettings::new().ok()?;
        let effects_wake = wake.clone();
        let effects_token = ui.AdvancedEffectsEnabledChanged(&TypedEventHandler::new(move |_, _| {
            effects_wake();
            Ok(())
        })).ok();
        let contrast_token = accessibility.HighContrastChanged(&TypedEventHandler::new(move |_, _| {
            wake();
            Ok(())
        })).ok();
        Some(Self { ui, accessibility, effects_token, contrast_token })
    }

    fn allow(&self) -> bool {
        self.ui.AdvancedEffectsEnabled().ok() == Some(true)
            && self.accessibility.HighContrast().ok() == Some(false)
    }
}

impl Drop for SystemPreferences {
    fn drop(&mut self) {
        if let Some(t) = self.effects_token { let _ = self.ui.RemoveAdvancedEffectsEnabledChanged(t); }
        if let Some(t) = self.contrast_token { let _ = self.accessibility.RemoveHighContrastChanged(t); }
    }
}

fn synchronize(host: &DesktopContext, allow: bool, dark: bool) {
    let window = host.window.as_ref();
    if allow && supported()
        && window_vibrancy::apply_acrylic(window, None).is_ok()
        && host.webview.set_background_color((0, 0, 0, 0)).is_ok()
        && host.webview.evaluate_script(ON).is_ok()
    {
        return;
    }
    // Fail closed, including partial activation. Clear only the documented API on supported OS.
    let _ = host.webview.evaluate_script(OFF);
    let opaque = if dark { (26, 27, 29, 255) } else { (247, 247, 246, 255) };
    let _ = host.webview.set_background_color(opaque);
    if supported() { let _ = window_vibrancy::clear_acrylic(window); }
}

#[component]
pub fn NativeApp() -> Element {
    let window = use_window();
    let prefs = use_hook(|| Rc::new(SystemPreferences::watch(schedule_update())));
    let allow = prefs.as_ref().as_ref().is_some_and(SystemPreferences::allow);
    let dark = window.theme() == Theme::Dark;

    // WinRT delivers effect/contrast settings changes even without focus changes.
    // Refocus and theme change additionally re-query those settings without polling.
    let id = window.id();
    let wake = schedule_update();
    use_wry_event_handler(move |event, _| {
        if let TaoEvent::WindowEvent { window_id, event: WindowEvent::Focused(true) | WindowEvent::ThemeChanged(_), .. } = event
            && *window_id == id
        { wake(); }
    });
    use_effect(use_reactive!(|allow, dark| synchronize(&window, allow, dark)));

    rsx! { crate::runtime::RuntimeApp {} }
}
