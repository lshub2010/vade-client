"""Smoke-test Vade's browser shell without signing in or contacting an external Core.

Run against an already built distribution:
    python tools/test-web-workspace.py composeApp/build/dist/wasmJs/productionExecutable

Set VADE_CHROMIUM to a local executable if Playwright's Chromium is not installed.
--chrome-only explicitly isolates HTML/CSS/JS from Wasm; it is not an app launch test.
"""
import argparse
import functools
import importlib.util
import os
from pathlib import Path
from threading import Thread
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright


def serve(directory):
    spec = importlib.util.spec_from_file_location("web_server", Path(__file__).with_name("wasm-serve.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    handler = functools.partial(module.Handler, directory=str(directory.resolve()))
    server = module.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server


def exercise(browser, address, chrome_only):
    ctx = browser.new_context(viewport={"width": 1366, "height": 840}, reduced_motion="reduce")
    app = ctx.new_page()
    console_errors = []
    app.on("pageerror", lambda e: console_errors.append(str(e)))
    ctx.route("**/*", lambda r: r.continue_() if urlsplit(r.request.url).hostname == "127.0.0.1" else r.abort())
    if chrome_only:
        # A failed bundle must reveal the genuine retry path; after checking it, drive
        # the static controls using the same screen flags as our Kotlin integration.
        app.route("**/composeApp.js", lambda r: r.abort())
    app.goto(address + "?workspace=legacy", wait_until="domcontentloaded", timeout=90_000)
    if chrome_only:
        app.locator("#reload").wait_for(state="visible")
        app.locator("html").evaluate("(root) => root.dataset.ready = 'true'")
    app.locator('html[data-ready="true"][data-screen="pairing"]').wait_for(timeout=90_000)
    if not chrome_only:
        app.locator("#vade-app canvas").first.wait_for(state="visible", timeout=30_000)
    assert app.locator("#guide").is_visible()
    assert not app.locator("#keyboard-help").is_visible()
    assert app.locator("#vade-app").bounding_box()["width"] > 500
    assert app.locator("#vade-app").get_attribute("aria-busy") == "false"
    for width, height in [(390, 800), (320, 568), (768, 1024), (960, 540), (1240, 700)]:
        app.set_viewport_size({"width": width, "height": height})
        assert app.locator("#guide").is_visible() == (width >= 1000 and height >= 540)
        assert app.locator("#web-shell").evaluate("(el) => el.scrollWidth <= el.clientWidth")
        assert app.locator("#vade-app").bounding_box()["height"] > 0
    app.set_viewport_size({"width": 360, "height": 730})
    app.get_by_role("button", name="如何配对").click()
    app.get_by_role("dialog", name="如何配对").wait_for()
    app.keyboard.press("Escape")
    assert not app.locator("#pairing-guide").is_visible()
    app.locator("#contrast").click()
    assert app.locator("html").get_attribute("data-glass") == "solid"
    assert app.locator("#contrast").get_attribute("aria-pressed") == "true"
    ctx.set_offline(True)
    app.locator("#offline").wait_for(state="visible")
    ctx.set_offline(False)
    app.locator("#offline").wait_for(state="hidden")
    if chrome_only:
        app.locator("html").evaluate("(root) => root.dataset.screen = 'demo'")
    else:
        app.goto(address + "?workspace=legacy&demo=1", wait_until="domcontentloaded", timeout=90_000)
    app.locator('html[data-ready="true"][data-screen="demo"]').wait_for(timeout=90_000)
    assert app.locator("html").get_attribute("data-glass") == "solid"
    assert not app.locator("#guide").is_visible()
    if not chrome_only:
        app.locator("#vade-app canvas").first.wait_for(state="visible", timeout=30_000)
    app.set_viewport_size({"width": 1366, "height": 840})
    app.locator("#keyboard-help").click()
    app.get_by_role("dialog", name="键盘快捷键").wait_for()
    assert app.locator("#shortcuts").evaluate("(el) => getComputedStyle(el).backdropFilter") == "none"
    app.keyboard.press("Escape")
    assert app.locator("#keyboard-help").evaluate("(el) => document.activeElement === el")
    app.locator("#contrast").click()
    app.locator("#keyboard-help").click()
    assert "blur" in app.locator("#shortcuts").evaluate("(el) => getComputedStyle(el).backdropFilter")
    app.get_by_role("button", name="关闭快捷键说明").click()
    app.emulate_media(forced_colors="active")
    app.locator('html[data-glass="solid"]').wait_for()
    assert app.locator("#contrast").is_disabled()
    assert not console_errors, console_errors
    ctx.close()


def exercise_default(browser, address):
    # Real Compose canvas, with no pairing allowed on this HTTP test origin.
    ctx = browser.new_context(viewport={"width": 1280, "height": 800}, reduced_motion="reduce")
    ctx.route("**/*", lambda r: r.continue_() if r.request.url.startswith(address) else r.abort())
    page = ctx.new_page()
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    for query, screen in (("", "blocked"), ("?demo=1", "demo")):
        page.goto(address + query, wait_until="domcontentloaded", timeout=90_000)
        page.locator(f'html[data-ready="true"][data-screen="{screen}"][data-miuix-rail="true"]').wait_for(timeout=90_000)
        page.locator("#vade-app canvas").first.wait_for(timeout=30_000)
        assert page.locator("footer").count() == 0
    assert not page.locator("#miuix-entry-tools").is_visible()
    page.wait_for_timeout(1500)
    # Outside the animated rail the home page and each destination must differ.
    views = set()
    for key in ("1", "2", "3", "4"):
        page.keyboard.press("Control+" + key)
        page.wait_for_timeout(750)
        views.add(page.screenshot(clip={"x": 332, "y": 0, "width": 900, "height": 570}))
    assert len(views) == 4, "a workspace shortcut did not change the page"
    page.set_viewport_size({"width": 390, "height": 780})
    page.keyboard.press("Control+1")
    page.wait_for_timeout(750)
    assert page.locator("#vade-app").bounding_box()["width"] == 390
    assert not errors, errors
    ctx.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--chrome-only", action="store_true")
    args = parser.parse_args()
    assert (args.directory / "index.html").is_file()
    if not args.chrome_only:
        assert (args.directory / "composeApp.js").is_file()
    server = serve(args.directory)
    try:
        with sync_playwright() as playwright:
            browser = playwright.chromium.launch(executable_path=os.getenv("VADE_CHROMIUM"))
            address = f"http://127.0.0.1:{server.server_port}/"
            if not args.chrome_only:
                exercise_default(browser, address)
            exercise(browser, address, args.chrome_only)
            browser.close()
    finally:
        server.shutdown()
        server.server_close()
    print("PASS:", "isolated browser chrome only" if args.chrome_only else "Web entry and browser controls")


if __name__ == "__main__":
    main()
