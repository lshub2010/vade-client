"""Opt-in Linux Chromium acceptance test on a real Wasm bundle and an isolated HTTPS Core.

The two pages share one disposable cookie jar. No real browser profile or server address,
API client, production operator, model provider, credential injection or test UI is used.
"""

import argparse
import base64
import json
from contextlib import contextmanager
from io import BytesIO
from time import monotonic
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from urllib.parse import urlsplit

from PIL import Image
from playwright.sync_api import sync_playwright
from web_blob_trace import BlobTrace


@contextmanager
def fixture(directory: Path, *, models=False, usage=False, draft=False):
    with TemporaryDirectory(prefix="vade-loopback-") as tmp:
        temp = Path(tmp)
        mode = ["--models"] if models else ["--usage"] if usage else ["--draft"] if draft else []
        child = subprocess.Popen(
            [os.environ["VADE_TEST_PYTHON"], "-B", str(Path(__file__).with_name("live-web-core.py")),
             os.environ["VADE_TEST_ROOT"], str(directory), tmp, *mode],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, bufsize=1,
        )
        try:
            def receive(prefix, command=None):
                if command:
                    child.stdin.write(command + "\n")
                    child.stdin.flush()
                for line in child.stdout:
                    if line.startswith(prefix + " "):
                        return line[len(prefix) + 1:].strip()
                raise RuntimeError("loopback server did not respond")

            endpoint = receive("READY")
            assert re.fullmatch(r"127\.0\.0\.1:[0-9]{1,5}", endpoint)
            origin = "https://" + endpoint
            home = temp / "browser"
            env = {**os.environ, "HOME": str(home), "XDG_CONFIG_HOME": str(home / ".config"),
                   "XDG_CACHE_HOME": str(home / ".cache"), "XDG_DATA_HOME": str(home / ".local/share")}
            # Trust only this short-lived CA, only in a throwaway profile. No TLS bypass.
            nss = home / ".pki/nssdb"
            nss.mkdir(parents=True)
            profile = "sql:" + str(nss)
            subprocess.run(["certutil", "-N", "--empty-password", "-d", profile], check=True, env=env)
            subprocess.run(["certutil", "-A", "-d", profile, "-n", "vade-local-fixture", "-t", "C,,",
                            "-i", str(temp / "root.pem")], check=True, env=env)
            with sync_playwright() as pw:
                browser = pw.chromium.launch(executable_path=os.environ.get("VADE_CHROMIUM"), env=env)
                try:
                    ctx = browser.new_context(viewport={"width": 1366, "height": 840}, reduced_motion="reduce",
                                                  color_scheme="light")
                    ctx.route("**/*", lambda r: r.continue_() if r.request.url.startswith(origin + "/") else r.abort())
                    try:
                        yield ctx, origin, receive
                    finally:
                        ctx.close()
                finally:
                    browser.close()
        finally:
            child.stdin.close()
            if code := child.wait(timeout=18):
                raise RuntimeError(f"loopback Core fixture failed with status {code}")


def exercise_miuix(ctx, origin, receive, *, upload=False):
    """Drive the default layout on a fresh Core. Verify writes at the real RPC boundary."""
    page = ctx.new_page()
    errors = []
    page.on("pageerror", lambda exc: errors.append(type(exc).__name__))
    trace = BlobTrace(origin)
    trace.pairing(page)
    page.on("response", lambda reply: trace.observe(page, reply)
            if urlsplit(reply.url).path.startswith("/ui/blob") else None)
    response = page.goto(origin + "/", wait_until="domcontentloaded", timeout=90_000)
    assert response.status == 200 and response.security_details() is not None
    page.locator('html[data-ready="true"][data-screen="pairing"][data-miuix-rail="true"]').wait_for(timeout=90_000)
    page.locator("#vade-app canvas").first.wait_for(timeout=30_000)
    page.wait_for_timeout(1500)
    page.mouse.click(870, 500)
    page.wait_for_timeout(350)
    page.keyboard.type(receive("ONCE", "pair"), delay=75)
    page.wait_for_timeout(450)
    page.mouse.click(932, 572)
    page.locator('html[data-screen="workspace"]').wait_for(timeout=25_000)
    page.wait_for_timeout(2100)
    trace.paired()
    page.mouse.click(110, 157)  # New shared session.

    def until(key):
        deadline = monotonic() + 15
        while monotonic() < deadline:
            counters = json.loads(receive("PROGRESS", "progress"))
            if counters.get(key, 0):
                return counters
            page.wait_for_timeout(150)
        raise AssertionError(f"missing Core acknowledgement for {key}")

    until("session/model.get")
    page.wait_for_timeout(800)
    if upload:
        page.mouse.click(845, 406, delay=95)
        page.wait_for_timeout(310)
        with page.expect_file_chooser(timeout=12_000) as chooser:
            page.mouse.click(342, 780, delay=120)
        chooser.value.set_files({"name": "notes.txt", "mimeType": "text/plain", "buffer": b"local synthetic text"})
        deadline = monotonic() + 15
        while len(trace.writes) < 3 and monotonic() < deadline:
            page.wait_for_timeout(150)
        trace.finish(upload=True)
        assert not json.loads(receive("PROGRESS", "progress")).get("ui/submit")
        page.wait_for_timeout(600)
        page.mouse.click(976, 781, delay=110)
        assert receive("TURN", "turn") == "1"
        assert until("ui/submit")["ui/submit"] == 1
        trace.finish(upload=True)
        assert not errors, errors
        print("PASS: Miuix selected, staged and explicitly submitted one attachment")
        return

    page.mouse.click(587, 730)
    page.wait_for_timeout(350)
    page.keyboard.type("hello workspace", delay=65)
    page.wait_for_timeout(450)
    page.mouse.click(974, 781)
    assert receive("TURN", "turn") == "1"
    page.wait_for_timeout(1500)
    page.mouse.click(410, 781)  # Model chip, then the fixture's only selectable model.
    page.wait_for_timeout(1000)
    page.mouse.click(676, 418)
    final = until("pinned")
    trace.finish(upload=False)
    assert final["ui/submit"] == final["session/model.set"] == 1
    assert not errors, errors
    print("PASS: Miuix HTTPS pairing, shared session, one submitted turn and confirmed model override")


def exercise(ctx, origin, receive, *, activity=False, draft=False, ime=False, models=False, usage=False):
    trace = BlobTrace(origin)
    _exercise(ctx, origin, receive, trace, activity=activity, draft=draft, ime=ime, models=models, usage=usage)
    trace.finish(upload=not (activity or usage or ime))
    assert json.loads(receive("PROBES", "blob-probes")) == {"valid": trace.probes, "invalid": 0}
    print(f"PASS: {trace.probes} scoped anonymous discovery response(s), {len(trace.writes)} exact upload writes")


def _exercise(ctx, origin, receive, trace, *, activity, draft, ime, models, usage):
    history, transfers, errors = [], trace.writes, []

    def observe(tab, reply):
        path = urlsplit(reply.url).path
        if path == "/ui/session":
            request = reply.request
            # Only retain the presence of these two headers, never a proof or a cookie.
            token_opt_in = request.header_value("x-vade-session-token") is not None
            has_proof = request.header_value("x-vade-csrf") is not None
            history.append((request.method, reply.status, token_opt_in, has_proof))
        elif path.startswith("/ui/blob"):
            trace.observe(tab, reply)

    def page():
        tab = ctx.new_page()
        tab.on("pageerror", lambda e: errors.append(type(e).__name__))
        tab.on("response", lambda reply: observe(tab, reply))
        response = tab.goto(origin + "/?workspace=legacy", wait_until="domcontentloaded", timeout=90_000)
        assert response.status == 200 and response.security_details() is not None
        tab.locator('html[data-ready="true"][data-screen="pairing"]').wait_for(timeout=90_000)
        tab.locator("#vade-app canvas").first.wait_for(timeout=30_000)
        tab.wait_for_timeout(1000)
        return tab

    # Compose renders into a canvas. Keep this fixed-viewport interaction test
    # independent from composable internals and exercise the visible controls.
    def pair(tab):
        before = len(history)
        trace.pairing(tab)
        tab.mouse.click(889, 470)
        tab.wait_for_timeout(500)
        tab.keyboard.type(receive("ONCE", "pair"), delay=75)
        tab.wait_for_timeout(400)
        tab.mouse.click(952, 545)
        tab.locator('html[data-screen="workspace"]').wait_for(timeout=25_000)
        assert history[before:] == [("POST", 200, False, False)], history
        tab.wait_for_timeout(1500)
        # The probe is asynchronous. Wait for its scoped response; never repeat a pairing or upload.
        deadline = monotonic() + 8
        while trace.probes < trace.expected and not trace.invalid and monotonic() < deadline:
            tab.wait_for_timeout(100)
        trace.paired()

    def manage(tab):
        tab.mouse.click(36, 746)
        tab.wait_for_timeout(1100)
        tab.mouse.click(405, 250)
        tab.locator('html[data-screen="pairing"]').wait_for(timeout=20_000)
        tab.wait_for_timeout(900)

    def disconnect(tab, *, stale):
        before = len(history)
        # Compare only the action-button strip, never a field or a credential.
        strip = {"x": 823, "y": 549, "width": 300, "height": 40}
        initial = tab.screenshot(clip=strip)
        tab.mouse.click(966, 571)
        tab.wait_for_timeout(500)
        confirmed = tab.screenshot(clip=strip)
        assert confirmed != initial, "the confirmation step was not displayed"
        assert len(history) == before  # first click only requests confirmation
        tab.mouse.click(966, 571)
        tab.wait_for_timeout(1500)
        assert tab.screenshot(clip=strip) not in (initial, confirmed), "the page did not retire its pairing"
        expected = [] if stale else [("DELETE", 204, False, True)]
        assert history[before:] == expected, history

    def pixel_count(tab, area, color):
        x, y, w, h = area
        image = tab.screenshot(clip={"x": x, "y": y, "width": w, "height": h})
        with Image.open(BytesIO(image)) as crop:
            colors = crop.convert("RGB").getcolors(maxcolors=w * h)
            return sum(n for n, rgb in colors if color(*rgb))

    def wait_control(tab, name, area, color, minimum):
        # Canvas semantics aren't DOM controls. During a background-tab resume
        # the first frame may come *after* the screen attribute. Wait for the
        # visible pixels of each button before clicking it, never retry a write.
        deadline = monotonic() + 25
        while monotonic() < deadline:
            if pixel_count(tab, area, color) >= minimum:
                tab.wait_for_timeout(250)
                return
            tab.wait_for_timeout(180)
        raise AssertionError(f"expected visible {name} at fixed viewport")

    def blue(r, g, b):
        return r < 130 and b > 140 and b - r > 80

    def red(r, g, b):
        return r > 150 and r - max(g, b) > 65

    def dark(r, g, b):
        return max(r, g, b) < 175

    def choose_file(tab, *, png=False):
        # Move focus out of the auto-focused IME editor before picking a file.
        tab.mouse.click(880, 480, delay=90)
        tab.wait_for_timeout(450)
        tab.mouse.move(520, 752, steps=8)
        tab.wait_for_timeout(250)
        with tab.expect_file_chooser(timeout=12_000) as chooser:
            tab.mouse.click(520, 752, delay=130)
        if png:
            # Core's 1×1 synthetic validation fixture. No profile files or clipboard.
            data = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgYGAAAAAEAAH2FzhVAAAAAElFTkSuQmCC")
            chooser.value.set_files({"name": "one.png", "mimeType": "image/png", "buffer": data})
        else:
            chooser.value.set_files({"name": "notes.txt", "mimeType": "text/plain", "buffer": b"local synthetic text"})
        tab.wait_for_timeout(1200)

    def progress(condition, reason):
        deadline = monotonic() + 16
        while monotonic() < deadline:
            totals = json.loads(receive("PROGRESS", "progress"))
            assert not totals.get("over_limit") and not totals.get("wrong_task"), totals
            assert totals.get("task/cancel", 0) <= 1, totals
            assert not errors, errors
            if condition(totals):
                tab.wait_for_timeout(360)
                return totals
            tab.wait_for_timeout(150)
        raise AssertionError(f"{reason}: {totals}")

    if usage:
        tab = page()
        pair(tab)
        wait_control(tab, "new session", (726, 507, 90, 32), blue, 500)
        tab.mouse.click(766, 523)
        wait_control(tab, "file picker", (509, 742, 22, 22), dark, 15)
        for step in (1, 2):
            tab.mouse.click(678, 752)
            tab.wait_for_timeout(350)
            tab.keyboard.type("usage " + str(step), delay=60)
            wait_control(tab, "send", (1208, 740, 32, 32), blue, 220)
            tab.mouse.click(1226, 755)
            progress(lambda n: n.get("model_turn") == step, "usage turn")
            tab.wait_for_timeout(1000)

        def amber(r, g, b):
            return r > 140 and r - g > 50 and g - b > 40

        def report(expected, *, closed=False):
            totals = progress(lambda n: n.get("matched") == expected, "session accounting")
            assert totals.get("session/usage.get") == expected, totals
            assert totals.get("ui/submit") == totals.get("model_turn") == 2, totals
            assert not totals.get("foreign") and not totals.get("model/discover"), totals
            # Inspect the 84% fill in the report, not a single amber glyph.
            y = 635 if closed else 588
            wait_control(tab, "budget progress", (525, y - 2, 515, 9), amber, 1500)
            assert pixel_count(tab, (1120, y - 2, 44, 9), amber) < 30
            wait_control(tab, "latest turn", (510, y + 24, 220, 60), dark, 120)

        wait_control(tab, "live budget warning", (495, 681, 175, 27), amber, 50)
        assert not progress(lambda n: True, "on-demand only").get("session/usage.get")
        tab.mouse.click(1124, 694)
        report(1)
        tab.mouse.click(1152, 483)  # Refresh.
        report(2)
        tab.mouse.click(526, 482)
        wait_control(tab, "dismissible warning", (495, 493, 175, 26), amber, 50)
        tab.mouse.click(1200, 507)
        tab.wait_for_timeout(600)
        assert pixel_count(tab, (495, 493, 175, 26), amber) < 10
        wait_control(tab, "usage shortcut", (998, 644, 43, 26), blue, 15)
        tab.mouse.click(1017, 659)
        report(3)
        tab.mouse.click(526, 482)
        wait_control(tab, "close session", (502, 690, 130, 22), red, 35)
        tab.mouse.click(568, 697)
        wait_control(tab, "confirm closure", (680, 681, 250, 31), red, 3000)
        assert not progress(lambda n: True, "confirm before close").get("session/close")
        tab.mouse.click(811, 699)
        totals = progress(lambda n: n.get("closed") == 1, "confirmed session closure")
        assert totals.get("session/close") == 1, totals
        wait_control(tab, "closed transcript usage", (1153, 743, 84, 30), blue, 30)
        tab.mouse.click(1191, 757)
        report(4, closed=True)
        assert not transfers and not errors, (transfers, errors)
        manage(tab)
        disconnect(tab, stale=False)
        assert not errors, errors
        print("PASS: live 84/100 warning, ledger, refresh, dismiss and confirmed read-only history")
        return

    if models:
        tab = page()
        pair(tab)
        wait_control(tab, "new session", (726, 507, 90, 32), blue, 500)
        tab.mouse.click(766, 523)
        wait_control(tab, "editor", (509, 742, 22, 22), dark, 15)
        progress(lambda n: n.get("model/list", 0) >= 1, "initial catalogue")
        tab.mouse.click(1160, 755)
        wait_control(tab, "inherited model", (507, 650, 182, 20), blue, 24)
        tab.mouse.click(594, 659)
        progress(lambda n: n.get("conditional", 0) >= 1, "revision check")
        wait_control(tab, "plain model", (508, 636, 40, 25), blue, 10)
        tab.mouse.click(573, 611)  # image-capable models only
        wait_control(tab, "empty image filter", (507, 648, 145, 22), dark, 15)
        assert pixel_count(tab, (508, 636, 40, 25), blue) < 10, "text-only model shown as visual"
        tab.mouse.click(523, 614)  # all models
        wait_control(tab, "plain model", (508, 636, 40, 25), blue, 10)
        tab.mouse.click(530, 649)  # pin the same model that was inherited
        progress(lambda n: n.get("pinned") == 1, "explicit pin")
        wait_control(tab, "session pin", (507, 632, 182, 19), blue, 24)
        tab.mouse.click(567, 640)
        wait_control(tab, "clear pin", (506, 548, 126, 22), blue, 18)
        tab.mouse.click(561, 560)
        progress(lambda n: n.get("cleared") == 1, "restore global default")
        wait_control(tab, "global model", (507, 632, 182, 19), blue, 24)
        tab.mouse.click(1160, 546)
        wait_control(tab, "image picker", (509, 742, 22, 22), dark, 15)
        print("PASS: inherited model can be pinned, filtered and restored without discovery", flush=True)
        choose_file(tab, png=True)
        wait_control(tab, "image choice before transfer", (582, 657, 93, 21), blue, 24)
        tab.mouse.click(1226, 755)
        tab.wait_for_timeout(500)
        assert not transfers, transfers
        assert not json.loads(receive("PROGRESS", "progress")).get("ui/submit")
        tab.mouse.click(623, 667)  # Explicitly upload as a file; do not auto-submit.
        wait_control(tab, "send file", (1208, 740, 32, 32), blue, 220)
        assert transfers == [("POST", 201), ("PUT", 200), ("POST", 201)], transfers
        assert not json.loads(receive("PROGRESS", "progress")).get("ui/submit")
        tab.mouse.click(1226, 755)
        assert receive("TURN", "turn") == "1"
        totals = json.loads(receive("PROGRESS", "progress"))
        assert totals.get("session/model.set") == 2 and not totals.get("model/discover"), totals
        assert totals.get("ui/submit") == totals.get("png_file") == 1, totals
        assert len(transfers) == 3 and not errors, (transfers, errors)
        tab.wait_for_timeout(1200)
        manage(tab)
        disconnect(tab, stale=False)
        assert not errors, errors
        print("PASS: no image transfer before consent; one confirmed file and one explicit submit")
        return

    if ime:
        # FR-8.36 synthetic browser regression, not a substitute for OS Pinyin.
        # Real composition events via CDP, then an IME-marked confirmation in a
        # later frame. Do not directly assign DOM text or simulate a user send.
        tab = page()
        pair(tab)
        assert receive("DRAFT", "draft") == "ready"
        wait_control(tab, "new session", (726, 507, 90, 32), blue, 500)
        tab.mouse.click(766, 523)
        wait_control(tab, "composer", (509, 742, 22, 22), dark, 15)
        tab.mouse.click(678, 752)
        tab.wait_for_timeout(500)
        cdp = ctx.new_cdp_session(tab)
        # The existing fixture counts only exact, single-part "short" submits.
        for index, letter in enumerate("short"):
            code = "NumpadEnter" if index in (1, 3) else "Enter"
            key = "Process" if index == 2 else "Enter"
            composing = index == 3
            key_code = 13 if composing else 229
            tab.evaluate("""() => {
                let el = document.activeElement;
                while (el?.shadowRoot?.activeElement) el = el.shadowRoot.activeElement;
                if (!el?.isContentEditable) throw Error("composer not focused");
                window.imeProbe = { start: 0, end: 0 };
                el.addEventListener("compositionstart", () => window.imeProbe.start++, {once: true});
                el.addEventListener("compositionend", () => window.imeProbe.end++, {once: true});
            }""")
            cdp.send("Input.imeSetComposition", {"text": letter, "selectionStart": 1, "selectionEnd": 1})
            tab.wait_for_function("window.imeProbe.start === 1")
            tab.wait_for_timeout(200)
            cdp.send("Input.insertText", {"text": letter})
            tab.wait_for_function("window.imeProbe.end === 1")
            observed = tab.evaluate("""async opts => {
                // Cross Compose's animation-frame checkpoint on purpose.
                const frame = () => new Promise(resolve => requestAnimationFrame(resolve));
                await frame(); await frame();
                let el = document.activeElement;
                while (el?.shadowRoot?.activeElement) el = el.shadowRoot.activeElement;
                if (!el?.isContentEditable) throw Error("lost editor after composition");
                const init = {bubbles: true, composed: true, cancelable: true, ...opts};
                const down = new KeyboardEvent("keydown", init);
                el.dispatchEvent(down);
                await frame();
                el.dispatchEvent(new KeyboardEvent("keyup", init));
                await frame();
                return [down.code, down.keyCode, down.isComposing, down.defaultPrevented];
            }""", {"code": code, "key": key, "keyCode": key_code, "which": key_code,
                   "isComposing": composing, "location": 3 if code == "NumpadEnter" else 0})
            assert observed == [code, key_code, composing, False], observed
            tab.wait_for_timeout(350)
            assert not json.loads(receive("PROGRESS", "progress")).get("ui/submit"), index
        tab.keyboard.press("Enter")
        assert receive("TURN", "turn") == "1"
        tab.wait_for_timeout(600)
        totals = json.loads(receive("PROGRESS", "progress"))
        assert totals.get("ui/submit") == totals.get("corrected") == 1, totals
        assert not transfers and not errors, (transfers, errors)
        print("PASS: five synthetic IME confirmations stayed local; ordinary Enter sent the whole draft once")
        return

    if draft:
        tab = page()

        def expect_editor(text):
            # Check the focused user-facing editor, not just the canvas pixels:
            # placeholder text can also satisfy the dark-pixel check.
            tab.wait_for_function("""expected => {
                let el = document.activeElement;
                while (el?.shadowRoot?.activeElement) el = el.shadowRoot.activeElement;
                return el?.isContentEditable && el.innerText === expected;
            }""", arg=text, timeout=5_000)

        pair(tab)
        assert receive("DRAFT", "draft") == "ready"
        wait_control(tab, "new session", (726, 507, 90, 32), blue, 500)
        tab.mouse.click(766, 523)
        wait_control(tab, "file picker", (509, 742, 22, 22), dark, 15)
        choose_file(tab)
        tab.mouse.click(676, 751)
        tab.wait_for_timeout(500)
        tab.keyboard.type("local draft", delay=65)
        wait_control(tab, "send", (1208, 740, 32, 32), blue, 220)
        expect_editor("local draft")
        assert [m for m, _ in transfers] == ["POST", "PUT", "POST"], transfers
        assert all(200 <= code < 300 for _, code in transfers), transfers
        tab.mouse.click(1273, 40)  # create B
        progress(lambda n: n.get("ui/detach", 0) >= 1, "leave A")
        wait_control(tab, "second editor", (509, 742, 22, 22), dark, 15)
        tab.wait_for_timeout(650)
        expect_editor("")
        assert pixel_count(tab, (1208, 740, 32, 32), blue) < 220, "B inherited a sendable draft"
        assert pixel_count(tab, (519, 660, 75, 21), red) < 10, "B inherited an attachment receipt"
        # The date header puts the current session B at y=160..227. Wait
        # for A's title and click the body of the second row, not B again.
        wait_control(tab, "previous session row", (117, 249, 76, 26), dark, 40)
        tab.mouse.click(136, 262)
        progress(lambda n: n.get("ui/detach", 0) >= 2, "leave B")
        wait_control(tab, "file requiring reselection", (519, 660, 75, 21), red, 10)
        wait_control(tab, "restored draft", (548, 745, 70, 16), dark, 24)
        expect_editor("local draft")
        tab.mouse.click(1226, 755)
        tab.wait_for_timeout(400)
        assert not json.loads(receive("PROGRESS", "progress")).get("ui/submit")
        assert len(transfers) == 3, transfers
        tab.mouse.click(690, 657)  # remove receipt without re-uploading or submitting
        wait_control(tab, "send", (1208, 740, 32, 32), blue, 220)
        print("PASS: session switch restores text and a non-sendable file receipt", flush=True)

        tab.mouse.click(673, 751)
        tab.wait_for_timeout(400)
        tab.keyboard.press("Control+a")
        tab.wait_for_timeout(300)
        for _ in range(4):
            tab.keyboard.insert_text("p" * 40_000)
            wait_control(tab, "text budget warning", (488, 500, 253, 21), red, 25)
            tab.keyboard.press("Control+Enter")
            tab.wait_for_timeout(350)
            assert not json.loads(receive("PROGRESS", "progress")).get("ui/submit")
            tab.keyboard.press("Control+a")
            tab.keyboard.type("short", delay=40)
            tab.wait_for_timeout(900)
            assert not errors, errors
            wait_control(tab, "corrected send", (1208, 740, 32, 32), blue, 220)
        tab.mouse.click(1226, 755)
        assert receive("TURN", "turn") == "1"
        totals = json.loads(receive("PROGRESS", "progress"))
        assert totals.get("ui/submit") == totals.get("corrected") == 1, totals
        assert len(transfers) == 3, transfers
        tab.wait_for_timeout(1200)
        manage(tab)
        disconnect(tab, stale=False)
        assert not errors, errors
        print("PASS: oversized drafts stay local; replacing the selection sends only the correction")
        return

    if activity:
        tab = page()
        pair(tab)
        assert receive("ACTIVE", "activity") == "ready"
        wait_control(tab, "new session", (726, 507, 90, 32), blue, 500)
        tab.mouse.click(766, 523)
        wait_control(tab, "editor", (509, 742, 22, 22), dark, 15)
        tab.mouse.click(678, 752)
        tab.wait_for_timeout(500)
        tab.keyboard.type("local fixture", delay=60)
        wait_control(tab, "send", (1208, 740, 32, 32), blue, 220)
        tab.mouse.click(1226, 755)
        assert receive("TURN", "turn") == "1"
        tab.wait_for_timeout(1200)

        def click(x, y):
            tab.mouse.click(x, y, delay=95)
            tab.wait_for_timeout(550)

        def log_content():
            return tab.screenshot(clip={"x": 302, "y": 459, "width": 265, "height": 180})

        # Enter through the composer, not the global list: a scope mistake can
        # otherwise present runs belonging to a different parent conversation.
        wait_control(tab, "parent message", (1150, 106, 92, 21), dark, 25)
        click(1160, 755)
        wait_control(tab, "session run control", (1075, 646, 88, 26), blue, 14)
        click(1114, 659)
        scoped = progress(lambda p: p.get("scoped") == 1, "parent-scoped list")
        assert scoped["subagent/list"] == 1 and not scoped.get("subagent/get")
        wait_control(tab, "scoped run", (511, 657, 106, 26), dark, 35)
        click(562, 670)
        preview = progress(lambda p: p.get("subagent/get") == 1, "scoped run preview")
        assert not preview.get("child")
        wait_control(tab, "scoped open child", (529, 690, 77, 23), dark, 15)
        click(558, 702)
        progress(lambda p: p.get("child") == 1, "open scoped child")
        wait_control(tab, "scoped child transcript", (489, 155, 180, 22), dark, 35)
        click(116, 38)
        progress(lambda p: p.get("returned_to_parent") == 1, "Back to parent")
        wait_control(tab, "restored parent message", (1150, 106, 92, 21), dark, 25)
        print("PASS: scoped run list, explicit preview, child transcript and back to parent", flush=True)

        click(36, 174)  # Activity
        initial = progress(lambda p: p.get("task/list"), "task list")
        assert initial["state"] == "running" and not initial.get("task/log_tail")
        wait_control(tab, "running row", (299, 205, 103, 23), dark, 25)
        click(352, 220)
        wait_control(tab, "cancel action", (310, 308, 72, 22), red, 10)
        assert not progress(lambda p: True, "row").get("task/log_tail")
        click(342, 362)
        progress(lambda p: p.get("following"), "bounded initial log and follow")
        wait_control(tab, "log lines", (303, 459, 145, 175), dark, 120)
        click(342, 401)
        paused = log_content()
        assert receive("LOG", "append") == "added"
        wait_control(tab, "unseen lines", (398, 388, 127, 25), dark, 20)
        assert log_content() == paused, "pausing must preserve the read position"
        before = progress(lambda p: True, "paused")["task/log_tail"]
        click(446, 401)
        progress(lambda p: p.get("task/log_tail", 0) > before, "jump to latest")
        assert log_content() != paused, "new log line absent after resume"
        click(340, 360)  # Explicitly collapse the log.
        click(340, 318)
        wait_control(tab, "confirm cancellation", (397, 326, 94, 26), red, 15)
        reviewed = progress(lambda p: True, "review")
        assert reviewed["state"] == "running" and not reviewed.get("task/cancel")
        click(430, 340)
        cancelled = progress(lambda p: p.get("state") == "cancelled", "terminal cancellation")
        assert cancelled["task/cancel"] == 1
        print("PASS: bounded 5,000-line job, paused read, resume and one confirmed cancellation", flush=True)
        click(539, 108)  # Independent subagent runs.
        listed = progress(lambda p: p.get("subagent/list", 0) > scoped["subagent/list"], "run list")
        assert listed["scoped"] == 1 and listed["subagent/get"] == 1
        wait_control(tab, "agent row", (269, 205, 113, 24), dark, 15)
        click(325, 218)
        progress(lambda p: p.get("subagent/get") == 2, "explicit preview")
        wait_control(tab, "open child", (393, 355, 81, 26), dark, 10)
        click(430, 367)
        progress(lambda p: p.get("child") == 2, "open child")
        wait_control(tab, "child transcript", (489, 155, 180, 22), dark, 35)
        click(116, 38)
        back = progress(lambda p: p.get("subagent/list", 0) > listed["subagent/list"], "Back to runs")
        assert back["task/cancel"] == 1 and back["subagent/get"] == 2 and back["scoped"] == 1
        print("PASS: separate subagent list, explicit preview, child transcript and back to runs", flush=True)
        manage(tab)
        disconnect(tab, stale=False)
        assert not errors, errors
        return

    one = page()
    pair(one)
    manage(one)
    disconnect(one, stale=False)
    pair(one)
    print("PASS: paired, explicitly disconnected and paired again; no body-token opt-in", flush=True)

    # Opening a second page does not restore another page's credentials into JS.
    two = page()
    pair(two)
    one.bring_to_front()
    manage(one)
    disconnect(one, stale=True)
    print("PASS: retiring the older page issued no DELETE against the new cookie", flush=True)

    one.close()
    two.bring_to_front()
    two.wait_for_timeout(1200)
    # An inactive page may need its first canvas frame after returning to the foreground.
    two.locator('html[data-screen="workspace"]').wait_for()
    wait_control(two, "new session", (726, 507, 90, 32), blue, 500)
    two.mouse.click(766, 523)
    wait_control(two, "file picker", (509, 742, 22, 22), dark, 15)
    choose_file(two)
    two.mouse.click(676, 751)
    two.wait_for_timeout(500)
    two.keyboard.type("local tab two", delay=65)
    wait_control(two, "send", (1208, 740, 32, 32), blue, 220)
    two.mouse.click(1226, 755)
    two.wait_for_timeout(2200)
    assert receive("TURN", "turn") == "1", "the offline model did not receive the message"
    two.wait_for_timeout(1200)
    assert [method for method, _ in transfers] == ["POST", "PUT", "POST"], transfers
    assert all(200 <= status < 300 for _, status in transfers), transfers
    # At this fixed viewport click the normal composer menu, then the red close
    # action and its separate confirmation. Compare only the button strip.
    composer = {"x": 799, "y": 684, "width": 100, "height": 20}
    two.mouse.click(1160, 755)
    wait_control(two, "close option", (506, 693, 122, 20), red, 15)
    menu = two.screenshot(clip=composer)
    two.mouse.click(566, 700)
    wait_control(two, "close confirmation", (660, 683, 100, 25), red, 500)
    confirmed = two.screenshot(clip=composer)
    assert confirmed != menu, "session close confirmation missing"
    before_close = receive("STATE", "closed")
    assert before_close == "open", f"the first click must not close or archive: {before_close}"
    two.mouse.click(840, 700)
    wait_control(two, "read-only transcript", (501, 748, 161, 24), dark, 40)
    after_close = receive("STATE", "closed")
    assert after_close == "closed", f"session history not preserved as closed: {after_close}"
    assert two.screenshot(clip=composer) != confirmed, "confirmation did not retire"
    print("PASS: confirmed permanent close retains the unarchived transcript", flush=True)
    manage(two)
    disconnect(two, stale=False)
    assert not errors, errors
    print("PASS: remaining page chose a file, uploaded it, submitted a turn and revoked its own session")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--usage", action="store_true", help="Exercise live budget warnings and session accounting")
    mode.add_argument("--models", action="store_true", help="Exercise session selection and text-only image consent")
    mode.add_argument("--draft", action="store_true", help="Exercise file receipts and large text replacement")
    mode.add_argument("--ime", action="store_true", help="Exercise browser IME confirmation vs Enter-to-send")
    mode.add_argument("--activity", action="store_true", help="Exercise paired task and subagent controls")
    args = parser.parse_args()
    assert (args.directory / "composeApp.js").is_file()
    if args.models:
        with fixture(args.directory.resolve(), models=True) as clients:
            exercise_miuix(*clients)
        with fixture(args.directory.resolve(), models=True) as clients:
            exercise_miuix(*clients, upload=True)
    # Keep the fixed coordinates for the previous layout as a separate regression suite.
    with fixture(args.directory.resolve(), models=args.models, usage=args.usage, draft=args.draft or args.ime) as clients:
        exercise(*clients, activity=args.activity, draft=args.draft, ime=args.ime, models=args.models, usage=args.usage)
