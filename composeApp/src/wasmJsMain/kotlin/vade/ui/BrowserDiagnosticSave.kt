@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package vade.ui

import kotlin.JsFun
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toInt8Array
import vade.ui.app.DIAGNOSTIC_NAME
import vade.ui.app.DiagnosticArchive
import vade.ui.app.DiagnosticSave
import vade.ui.app.SaveOutcome

internal object BrowserDiagnosticSave : DiagnosticSave {
    override suspend fun save(archive: DiagnosticArchive): SaveOutcome =
        if (downloadLocalArchive(archive.copyBytes().toInt8Array(), DIAGNOSTIC_NAME)) {
            SaveOutcome.Requested // The browser, not the app, can confirm writing the file.
        } else SaveOutcome.Failed
}

@JsFun("""(data, name) => {
    if (navigator.userActivation && !navigator.userActivation.isActive) return false;
    const link = document.createElement('a');
    if (!('download' in link)) return false;
    let url;
    try {
        url = URL.createObjectURL(new Blob([data], { type: 'application/zip' }));
        link.href = url;
        link.download = name;
        link.hidden = true;
        link.rel = 'noopener noreferrer';
        document.body.appendChild(link);
        link.click();
        return true;
    } catch (_) {
        return false;
    } finally {
        link.remove();
        if (url) setTimeout(() => URL.revokeObjectURL(url), 15000);
    }
}""")
private external fun downloadLocalArchive(data: Int8Array, name: String): Boolean
