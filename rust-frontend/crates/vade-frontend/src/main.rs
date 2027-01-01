#![forbid(unsafe_code)]

mod shell;
mod runtime;
mod queued_turns;
mod session_close;
mod read_pages;
mod admin_handoff;
mod appearance;
mod model_views;
#[cfg(not(target_arch = "wasm32"))]
mod desktop_connection;
#[cfg(all(feature = "desktop", target_os = "windows"))]
mod native_backdrop;

#[cfg(all(feature = "desktop", feature = "web"))]
compile_error!("Build separately with --features web or --features desktop.");

#[cfg(all(feature = "web", target_arch = "wasm32"))]
fn main() {
    dioxus::launch(runtime::RuntimeApp);
}

#[cfg(all(feature = "desktop", not(target_arch = "wasm32")))]
fn main() {
    use dioxus_desktop::{Config, WindowBuilder, tao::dpi::LogicalSize};

    let window = WindowBuilder::new()
        .with_title("Vade")
        .with_inner_size(LogicalSize::new(1220.0, 820.0))
        .with_min_inner_size(LogicalSize::new(540.0, 480.0));
    #[cfg(target_os = "windows")]
    let window = native_backdrop::prepare_window(window);
    let mut config = Config::new()
        .with_window(window)
        .with_disable_context_menu(true)
        // Keep unrecognized schemes out of the embedded app. Dioxus owns its single initial local document.
        .with_navigation_handler(|_| false);
    if let Some(path) = webview_profile() {
        config = config.with_data_directory(path);
    }
    #[cfg(target_os = "windows")]
    let app = native_backdrop::NativeApp;
    #[cfg(not(target_os = "windows"))]
    let app = runtime::RuntimeApp;
    dioxus::LaunchBuilder::desktop()
        .with_cfg(config)
        .launch(app);
}

#[cfg(any(
    not(any(feature = "web", feature = "desktop")),
    all(feature = "web", not(target_arch = "wasm32")),
    all(feature = "desktop", target_arch = "wasm32")
))]
fn main() {
    eprintln!("Build for the browser using wasm32 and --features web, or use --features desktop on a supported native toolchain.");
}


#[cfg(all(feature = "desktop", not(target_arch = "wasm32")))]
fn webview_profile() -> Option<std::path::PathBuf> {
    use std::{env, path::PathBuf};
    let base = if cfg!(target_os = "windows") {
        env::var_os("LOCALAPPDATA").map(PathBuf::from)
    } else if cfg!(target_os = "macos") {
        env::var_os("HOME").map(PathBuf::from)
            .map(|home| home.join("Library").join("Application Support"))
    } else {
        env::var_os("XDG_DATA_HOME").map(PathBuf::from)
            .filter(|dir| dir.is_absolute())
            .or_else(|| env::var_os("HOME").map(PathBuf::from).map(|home| home.join(".local").join("share")))
    };
    base.filter(|dir| dir.is_absolute()).map(|dir| dir.join("Vade Rust").join("webview"))
}
