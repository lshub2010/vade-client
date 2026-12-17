package vade.android.features.secondary

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.tokens.VadeDesign
import vade.skills.SkillZipPanel
import vade.ui.admin.*

private object LocalZipPicker : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun readLocalZip(resolver: ContentResolver, uri: Uri): SkillZipSelection {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank())
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
    }
    require(name?.endsWith(".zip", ignoreCase = true) == true)
    return checkNotNull(resolver.openInputStream(uri)).use { SkillZipSelection.read(it) }
}

@Composable
internal fun AndroidZipPage(
    access: SkillInstallAccess, row: SkillSummary?, current: () -> Boolean, back: (Boolean) -> Unit,
) {
    val live by rememberUpdatedState(current)
    val form = remember(access, row) { access.openZip(row?.name, row?.revision) { live() } }
    if (form == null) {
        Hint("本次管理登录不可复核该项目。")
        VadeLiquidButton(onClick = { back(false) }) { Text("返回技能列表") }
        return
    }
    DisposableEffect(form) { onDispose { form.dispose() } }
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    // Not saveable: ignore a late picker result after account switch, rotation or recreation.
    var outstanding by remember(form) { mutableStateOf<SkillZipForm?>(null) }
    val picker = rememberLauncherForActivityResult(LocalZipPicker) { uri ->
        val target = outstanding
        outstanding = null
        if (target === form && form.picking && live()) {
            if (uri == null) form.selected(null)
            else scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { readLocalZip(resolver, uri) }
                    form.selected(result)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { form.selected(null, failed = true) }
            }
        }
    }
    fun leave() {
        if (!form.busy) {
            form.dispose()
            back(form.success)
        }
    }
    BackHandler { leave() }
    VadeLiquidButton(enabled = !form.busy, onClick = ::leave) { Text("返回列表并刷新") }
    Panel {
        SkillZipPanel(form, VadeDesign.colors.textPrimary, note = { Text(it) },
            button = { label, enabled, run ->
                VadeLiquidButton(enabled = enabled, onClick = run) { Text(label) }
            }) {
            if (form.startPicking()) {
                outstanding = form
                try { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
                catch (_: Exception) { outstanding = null; form.selected(null, failed = true) }
            }
        }
    }
}
