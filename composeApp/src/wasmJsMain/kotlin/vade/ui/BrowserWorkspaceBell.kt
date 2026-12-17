@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package vade.ui

import kotlin.JsFun
import kotlin.js.JsAny
import vade.ui.app.SystemDelivery
import vade.ui.app.WorkspaceBell

/** A page-owned, transient notice. No background worker, server push subscription or stored identifier. */
internal class BrowserWorkspaceBell : WorkspaceBell {
    private var active: JsAny? = null

    override fun status() = when (permission()) {
        "granted" -> SystemDelivery.Available
        "denied" -> SystemDelivery.Blocked
        "default" -> SystemDelivery.NeedsGesture
        else -> SystemDelivery.Unsupported
    }

    override fun ask(done: (SystemDelivery) -> Unit) {
        if (status() != SystemDelivery.NeedsGesture) return done(status())
        askPermission { done(status()) }
    }

    override fun notify(title: String, body: String, activate: () -> Unit) {
        if (status() != SystemDelivery.Available) return
        dismiss()
        active = showNotice(title, body, activate)
    }

    override fun dismiss() {
        active?.let(::clearNotice)
        active = null
    }
}

@JsFun("""() => {
    try {
        return window.isSecureContext && typeof Notification === 'function' ? Notification.permission : '';
    } catch (_) { return ''; }
}""")
private external fun permission(): String

@JsFun("""(done) => {
    if (!navigator.userActivation || !navigator.userActivation.isActive) { done(); return; }
    try { Notification.requestPermission().then(() => done(), () => done()); }
    catch (_) { done(); }
}""")
private external fun askPermission(done: () -> Unit)

@JsFun("""(title, body, activate) => {
    try {
        const notice = new Notification(title, { body, silent: true });
        notice.onclick = () => {
            notice.onclick = null;
            notice.close();
            window.focus();
            activate();
        };
        return notice;
    } catch (_) { return null; }
}""")
private external fun showNotice(title: String, body: String, activate: () -> Unit): JsAny?

@JsFun("""(n) => { n.onclick = null; try { n.close(); } catch (_) {} }""")
private external fun clearNotice(n: JsAny)
