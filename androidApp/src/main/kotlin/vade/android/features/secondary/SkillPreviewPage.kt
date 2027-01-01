package vade.android.features.secondary

import vade.android.design.components.phoneEditorColors
import android.content.ContentResolver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.tokens.VadeDesign
import vade.ui.admin.AdminApi
import vade.ui.admin.AdminResult
import vade.ui.admin.SkillPreview
import vade.ui.admin.SkillSummary

internal enum class SkillFilter(val label: String) {
    All("全部"), Pending("待审核"), Active("已启用"), Disabled("已停用"), NeedsAttention("需处理");

    fun matches(skill: SkillSummary, search: String): Boolean {
        val q = search.trim()
        val matchesState = when (this) {
            All -> true
            Pending -> skill.status == "pending"
            Active -> skill.status == "active" && skill.available
            Disabled -> skill.status == "disabled"
            NeedsAttention -> !skill.available || skill.status !in setOf("active", "disabled", "pending")
        }
        return matchesState && (skill.name.contains(q, true) || skill.description.contains(q, true))
    }
}

internal fun skillOrigin(value: String) = when (value) {
    "manual" -> "手动添加"
    "install" -> "安装包"
    "evolve" -> "自动提案"
    else -> value
}

internal fun SkillSummary.catalogCaption(): String =
    listOf(skillStatus(status), skillOrigin(origin), unavailable_reason.ifBlank {
        if (!available && status != "unavailable") "当前环境不可用" else ""
    }, description).filter(String::isNotBlank).joinToString(" · ")

/** Provider size and MIME hints are not authoritative. Do not unpack or follow links. */
internal fun InputStream.readSkillText(): String {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (count == 0) throw UserIssue("文件未能完整读取，请重新选择。")
        if (bytes.size() + count > SkillPreview.MAX_BYTES) throw UserIssue("文件超过 1 MB，请缩小后再试。")
        bytes.write(buffer, 0, count)
    }
    val content = try {
        bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw UserIssue("请选择 UTF-8 编码的 SKILL.md 文件。")
    }
    if (content.isBlank() || '\u0000' in content) throw UserIssue("请选择非空的 SKILL.md 文本文件。")
    return content
}

// Keep very large provider documents out of the interactive text layout.
private const val MAX_EDITOR_CHARS = 64_000

/** No network on selection or edit. The user explicitly sends one document for each check. */
@Composable
internal fun SkillPreviewPage(admin: AdminApi, go: (Destination) -> Unit, onDenied: () -> Unit, onBack: () -> Unit) {
    val target = admin.skillPreviewTarget
    if (target == null) {
        VadeLiquidButton(onClick = onBack) { Text("返回技能列表") }
        Hint("请先绑定使用 HTTPS 的管理面；明文连接仅限本机回环。")
        return
    }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val focus = LocalFocusManager.current
    var content by remember { mutableStateOf("") }
    var file by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<UserIssue?>(null) }
    var result by remember { mutableStateOf<SkillPreview?>(null) }
    var blocked by remember { mutableStateOf(false) }
    var rejectedPaste by remember { mutableStateOf(false) }
    fun change(next: String, fromFile: Boolean) {
        if (!fromFile && next.length > MAX_EDITOR_CHARS) {
            // Preserve the existing draft but never send it instead of a rejected paste.
            rejectedPaste = true
            result = null
            failure = UserIssue("粘贴内容过长，未替换原文。可编辑原文，或清空后选择不超过 1 MB 的文件。")
            return
        }
        rejectedPaste = false
        content = next
        file = fromFile
        result = null
        failure = null
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !loading && !blocked) {
            change("", false)
            loading = true
            scope.launch {
                try {
                    val source = withContext(Dispatchers.IO) {
                        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw UserIssue("请选择文档中的文本文件。")
                        resolver.openInputStream(uri)?.use { it.readSkillText() } ?: throw UserIssue("没有读取到文件。")
                    }
                    change(source, true)
                } catch (e: Exception) {
                    failure = if (e is UserIssue) e else if (e is kotlinx.coroutines.CancellationException) throw e
                        else UserIssue("未能读取文件，请重新选择或粘贴正文。")
                } finally { loading = false }
            }
        }
    }
    fun checkDocument() {
        if (loading || blocked || rejectedPaste || !admin.writable || content.isBlank() || admin.skillPreviewTarget != target) return
        focus.clearFocus()
        loading = true
        result = null
        failure = null
        val source = content
        scope.launch {
            try {
                val response = withTimeout(30_000L) { withContext(Dispatchers.IO) { admin.previewSkill(source) } }
                if (response == AdminResult.Forbidden || response == AdminResult.Unauthorized) onDenied()
                blocked = response == AdminResult.NotImplemented || response == AdminResult.Forbidden ||
                    response == AdminResult.Unauthorized
                if (response is AdminResult.Failure) when (response.code) {
                    "PAYLOAD_TOO_LARGE" -> throw UserIssue("文件或编码后的请求过大，请缩小后再试。")
                    "INVALID_ARGUMENT" -> throw UserIssue("内核未接受这份文档，请检查格式。")
                    "PROTOCOL_MISMATCH", "UNSUPPORTED", "NOT_FOUND", "-32601" -> {
                        blocked = true
                        throw UserIssue("当前管理面不支持此预检格式。")
                    }
                }
                result = response.valueOrThrow()
            } catch (e: Exception) {
                failure = issue(e)
            } finally { loading = false }
        }
    }
    VadeLiquidButton(onClick = onBack) { Text("返回技能列表") }
    if (!blocked && !admin.writable) NeedsAdmin(go)
    if (!blocked && admin.writable) Panel {
        Section("预检技能")
        Text(target)
        Hint("选取或粘贴 SKILL.md。点击发送后，全文交给上方管理面预检，不会安装或执行。请勿包含密钥。")
        if (file) {
            val size = remember(content) { content.encodeToByteArray().size }
            Hint("已选文本 · ${size} 字节")
            SelectionContainer { Text(content.take(400) + if (content.length > 400) "…" else "") }
        } else TextField(
            content, { change(it, false) }, label = "粘贴 SKILL.md 正文", minLines = 3, maxLines = 8,
            enabled = !loading, modifier = Modifier.fillMaxWidth(), colors = phoneEditorColors(),
            cursorBrush = SolidColor(VadeDesign.colors.accent),
        )
        Actions {
            VadeLiquidButton(enabled = !loading && !rejectedPaste && content.isNotBlank(), primary = true, onClick = ::checkDocument) {
                Text("发送预检", color = VadeDesign.colors.onAccent)
            }
            if (content.isEmpty()) VadeLiquidButton(enabled = !loading, onClick = {
                try { picker.launch(arrayOf("text/*", "application/octet-stream")) }
                catch (_: android.content.ActivityNotFoundException) { failure = UserIssue("没有可用的文件选择器，请粘贴正文。") }
            }) { Text("选择文件") }
            else VadeLiquidButton(enabled = !loading, onClick = { change("", false) }) { Text("清空") }
        }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    failure?.let { FailureMessage(it, go, if (it.retry && !blocked) ::checkDocument else null) }
    result?.let { preview ->
        Panel {
            Section(preview.name.ifBlank { "预检结果" })
            Text(when (preview.valid) {
                true -> "格式通过，不代表内容可信。"
                false -> "格式未通过，请检查文档头和必填章节。"
                null -> "内核没有返回格式结论。"
            }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (preview.conflict) Text(when (preview.conflictWith) {
                "active" -> "已有同名技能"
                "pending" -> "已有同名待审提案"
                else -> "发现名称冲突"
            }, color = VadeDesign.colors.danger)
            Hint(preview.description)
            if (preview.missingSections.isNotEmpty()) Text("缺少章节：" + preview.missingSections.joinToString())
            if (preview.requiredTools.isNotEmpty()) Hint("所需工具：" + preview.requiredTools.joinToString())
            if (preview.missingTools.isNotEmpty()) Text("当前缺少工具：" + preview.missingTools.joinToString())
            if (preview.excerpt.isNotBlank()) {
                Section("正文摘录")
                SelectionContainer { Text(preview.excerpt) }
            }
            Hint("这里只做预检，未提交安装，也未创建待审提案。")
        }
    }
}
