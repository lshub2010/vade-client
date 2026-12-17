@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package vade.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlin.JsFun
import kotlin.js.JsAny

/**
 * FR-8.36: a candidate-confirming Enter can arrive after compositionend, in a
 * later frame with isComposing already false. Compose converts it by physical
 * code and its public KeyEvent no longer exposes the browser's IME marker.
 * Guard only the focused chat editor, before Compose queues the DOM keydown.
 * Leave default IME behavior, beforeinput, composition and other keys alone.
 */
@Composable
internal fun BrowserComposerImeGuard() {
    DisposableEffect(Unit) {
        val cleanup = guardFocusedEditor()
        onDispose { disposeGuard(cleanup) }
    }
}

@JsFun("""() => {
    const host = document.getElementById('vade-app');
    if (!host) return () => {};
    let editor = null;
    const guard = event => {
        if (!event.isComposing && event.keyCode !== 229) return;
        if (event.code === 'Enter' || event.code === 'NumpadEnter' ||
            (!event.code && event.key === 'Enter')) {
            event.stopPropagation();
        }
    };
    // Compose may create the DOM input after the field has gained logical focus.
    const followFocus = () => {
        if (editor) editor.removeEventListener('keydown', guard, true);
        editor = null;
        let field = document.activeElement;
        if (!host.contains(field)) return;
        while (field?.shadowRoot?.activeElement) field = field.shadowRoot.activeElement;
        if (field instanceof HTMLDivElement && field.isContentEditable) {
            editor = field;
            editor.addEventListener('keydown', guard, true);
        }
    };
    host.addEventListener('focusin', followFocus, true);
    followFocus();
    return () => {
        host.removeEventListener('focusin', followFocus, true);
        if (editor) editor.removeEventListener('keydown', guard, true);
    };
}""")
private external fun guardFocusedEditor(): JsAny

@JsFun("(cleanup) => cleanup()")
private external fun disposeGuard(cleanup: JsAny)
