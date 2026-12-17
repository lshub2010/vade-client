package vade.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vade.skills.SkillZipPanel
import vade.ui.admin.*
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.*
import vade.ui.pages.skills.NativeArchivePage
import vade.ui.pages.skills.SkillEntry

internal fun readSkillZip(path: Path): SkillZipSelection {
    require(!path.toString().startsWith("\\\\") && path.fileName.toString().endsWith(".zip", ignoreCase = true))
    require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
    return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { SkillZipSelection.read(it) }
}

internal suspend fun pickSkillZip(window: Frame): SkillZipSelection? {
    val path = withContext(Dispatchers.Main) {
        val dialog = FileDialog(window, "选择本机技能 ZIP", FileDialog.LOAD)
        try {
            dialog.isMultipleMode = false
            dialog.isVisible = true
            dialog.files.singleOrNull()?.toPath()
        } finally { dialog.dispose() }
    } ?: return null
    return withContext(Dispatchers.IO) { readSkillZip(path) }
}

internal class DesktopZipPage(private val picker: suspend () -> SkillZipSelection?) : NativeArchivePage {
    override fun available(access: SkillInstallAccess) = access.nativeZipEnabled
    override fun eligible(row: SkillEntry) =
        possibleZipReview(row.id, row.revision, row.awaitingReview, row.origin, row.description)

    @Composable
    override fun Content(
        access: SkillInstallAccess, row: SkillEntry?, modifier: Modifier, padding: PaddingValues,
        current: () -> Boolean, back: () -> Unit,
    ) {
        val live by rememberUpdatedState(current)
        val form = remember(access, row) { access.openZip(row?.id, row?.revision) { live() } }
        val scope = rememberCoroutineScope()
        Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PageTextButton("返回列表并刷新", { if (form?.busy != true) { form?.dispose(); back() } },
                enabled = form?.busy != true)
            if (form == null) { PageText("本次管理登录不可复核该项目。"); return@Column }
            DisposableEffect(form) { onDispose { form.dispose() } }
            PageListCard {
                SkillZipPanel(form, VadeDesign.colors.onSurface, note = { PageText(it) },
                    button = { label, enabled, run -> PageTextButton(label, run, enabled = enabled) }) {
                    if (form.startPicking()) scope.launch {
                        try { form.selected(picker()) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { form.selected(null, failed = true) }
                    }
                }
            }
        }
    }
}
