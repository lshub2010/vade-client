"""Check shell ownership in the real bootstrap HTML/JS/CSS. Does not simulate the Compose UI.
Usage: python tools/test-web-miuix-rail-chrome.py [headless-Chromium-executable]
"""
from pathlib import Path
import sys
from urllib.parse import urlsplit
from playwright.sync_api import sync_playwright


def main():
    root = Path(__file__).resolve().parents[1] / "composeApp/src/wasmJsMain/resources"
    with sync_playwright() as pw:
        browser = pw.chromium.launch(headless=True, executable_path=sys.argv[1] if len(sys.argv) > 1 else None)
        try:
            for width in (390, 1280):
                for query in ("", "?workspace=miuix", "?workspace=legacy"):
                    preview = query != "?workspace=legacy"
                    page = browser.new_page(viewport={"width": width, "height": 800})
                    errors = []
                    page.on("pageerror", lambda exc: errors.append(str(exc)))
                    def serve(route):
                        path = urlsplit(route.request.url).path.strip("/") or "index.html"
                        if path == "composeApp.js":
                            route.fulfill(content_type="text/javascript", body='document.documentElement.dataset.ready="true"')
                            return
                        asset = root / path
                        types = {".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml"}
                        if path in ("index.html", "workspace.css", "workspace.js", "vade-mark.svg"):
                            route.fulfill(content_type=types[asset.suffix], body=asset.read_bytes())
                        else:
                            route.fulfill(status=404, body="")
                    page.route("**/*", serve)
                    page.goto("https://preview.invalid/" + query)
                    if preview:
                        assert page.locator("footer").count() == 0
                        assert page.locator("#miuix-entry-tools").is_visible()
                        assert page.locator("#miuix-entry-tools").bounding_box()["y"] < 20
                    else:
                        assert page.locator("footer#web-tools").is_visible()
                    if width == 390:
                        page.locator("#pairing-help").click()
                        assert page.locator("#pairing-guide").is_visible()
                        page.keyboard.press("Escape")
                    page.locator("#contrast").click()
                    assert page.locator("html").get_attribute("data-glass") == "solid"
                    for screen in ("demo", "workspace"):
                        page.evaluate("(name) => document.documentElement.dataset.screen = name", screen)
                        if preview:
                            assert not page.locator("#miuix-entry-tools").is_visible()
                        else:
                            assert page.locator("#web-tools").is_visible()
                    assert not errors, errors
                    page.close()
                    print(f"{width}px {'miuix' if preview else 'legacy'} HTML chrome: PASS")
        finally:
            browser.close()


if __name__ == "__main__":
    main()
