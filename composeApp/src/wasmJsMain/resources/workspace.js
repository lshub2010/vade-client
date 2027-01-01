/*
 * Browser-only chrome: no RPC calls, pairing material or conversations cross
 * this boundary. Kotlin remains the sole owner of the workspace and routing.
 */
(() => {
    "use strict";
    const root = document.documentElement;
    const get = (id) => document.getElementById(id);
    const app = get("vade-app");
    // Match the Wasm entry's first exact raw query key, not a second decoded route.
    const workspace = location.search.slice(1).split("&")
        .find(part => part === "workspace" || part.startsWith("workspace="));
    if (workspace !== "workspace=legacy") {
        // This classic script runs before the bundle. Restrict browser network
        // fetches/fonts without changing the legacy deployment or opting in
        // plaintext pairing. WSS must match this page's HTTPS host and port.
        const policy = document.createElement("meta");
        policy.httpEquiv = "Content-Security-Policy";
        const socket = location.protocol === "https:" ? ` wss://${location.host}` : "";
        policy.content = `connect-src 'self'${socket}; font-src 'self'`;
        document.head.appendChild(policy);
        root.dataset.miuixRail = "true";
        const tools = get("web-tools");
        const tray = document.createElement("nav");
        tray.id = "miuix-entry-tools";
        tray.setAttribute("aria-label", "浏览器选项");
        while (tools.firstChild) tray.appendChild(tools.firstChild);
        get("web-shell").insertBefore(tray, get("stage"));
        tools.remove();
    }
    // Compose Web 1.13 captures edits on beforeinput and replays them next frame.
    // Let Compose own replacements: the native echo can shorten its backing node
    // before it restores the old selection. Read only selection ownership, not
    // the text. In Chromium the selection lives inside Compose's shadow root.
    app.addEventListener("beforeinput", event => {
        if (root.dataset.screen !== "workspace" || !event.cancelable || event.defaultPrevented ||
            event.isComposing || event.inputType !== "insertText" || event.data == null) return;
        const field = event.composedPath()[0];
        if (!(field instanceof HTMLDivElement) || !field.isContentEditable ||
            field.getAttribute("spellcheck") !== "false" || field.style.pointerEvents !== "none") return;
        const selection = field.getRootNode().getSelection?.() || window.getSelection();
        if (selection && !selection.isCollapsed &&
            field.contains(selection.anchorNode) && field.contains(selection.focusNode)) {
            event.preventDefault(); // The original event still reaches Compose.
        }
    }, true);
    const contrast = get("contrast");
    const key = "vade.web.reduceTransparency.v1";
    const accessibility = matchMedia("(prefers-reduced-transparency: reduce), (forced-colors: active), (prefers-contrast: more), (update: slow)");
    let userSolid = false;
    try { userSolid = localStorage.getItem(key) === "1"; } catch (_) { /* Session-only on restricted origins. */ }
    function glass() {
        const solid = userSolid || accessibility.matches;
        root.dataset.glass = solid ? "solid" : "blur";
        contrast.disabled = accessibility.matches;
        contrast.title = accessibility.matches ? "正在遵循系统的辅助功能设置" : "使用实色背景，提高可读性";
        contrast.setAttribute("aria-pressed", String(solid));
        document.dispatchEvent(new Event("vade-glass-change"));
    }
    contrast.addEventListener("click", () => {
        userSolid = !userSolid;
        try { localStorage.setItem(key, userSolid ? "1" : "0"); } catch (_) { /* no persistent storage */ }
        glass();
    });
    accessibility.addEventListener("change", glass);
    glass();
    function network() {
        root.dataset.offline = String(navigator.onLine === false);
        get("offline").hidden = navigator.onLine !== false;
    }
    window.addEventListener("online", network);
    window.addEventListener("offline", network);
    network();
    // Native modal traps focus and restores it to its trigger; no artificial
    // keypresses or browser shortcut interception are needed.
    for (const [trigger, id] of [["keyboard-help", "shortcuts"], ["pairing-help", "pairing-guide"]]) {
        const dialog = get(id);
        get(trigger).addEventListener("click", () => dialog.showModal());
        dialog.addEventListener("click", (e) => {
            if (e.target !== dialog) return;
            const bounds = dialog.getBoundingClientRect();
            if (e.clientX < bounds.left || e.clientX > bounds.right ||
                e.clientY < bounds.top || e.clientY > bounds.bottom) dialog.close();
        });
    }
    if (/Mac|iPhone|iPad/.test(navigator.platform)) {
        for (const label of document.querySelectorAll("kbd.mod")) label.textContent = "⌘";
    }
    const retry = get("reload");
    retry.addEventListener("click", () => location.reload());
    const slow = window.setTimeout(() => {
        if (root.dataset.ready !== "true") {
            get("boot-message").textContent = "加载仍在进行。若长时间未打开，请检查网络和浏览器的 WebAssembly 支持。";
            retry.hidden = false;
        }
    }, 15000);
    const ready = new MutationObserver(() => {
        if (root.dataset.ready === "true") {
            window.clearTimeout(slow);
            app.setAttribute("aria-busy", "false");
            ready.disconnect();
        }
    });
    ready.observe(root, { attributes: true, attributeFilter: ["data-ready"] });
    window.addEventListener("error", (e) => {
        if (e.target?.id === "client-bundle" && root.dataset.ready !== "true") {
            window.clearTimeout(slow);
            get("boot-message").textContent = "工作区未能加载。请检查连接后重试。";
            retry.hidden = false;
        }
    }, true);
})();
