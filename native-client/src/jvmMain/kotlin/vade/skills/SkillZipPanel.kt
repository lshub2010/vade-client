package vade.skills

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.TextField
import vade.ui.admin.SkillZipForm
import vade.ui.admin.ZipChoice

// Keep line breaks, but make backslashes, non-printing characters and bidi controls unambiguous.
// The result is passed only to BasicText(String), never Markdown, clickable text or the chat layer.
internal fun zipPlainText(value: String): String = buildString {
    var offset = 0
    while (offset < value.length) {
        val cp = value.codePointAt(offset)
        val width = Character.charCount(cp)
        when {
            cp == 10 -> append('\n')
            cp == 92 -> append("\\\\")
            Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt() ||
                cp in 0xD800..0xDFFF || cp == 0x2028 || cp == 0x2029 ->
                append(if (width == 1) "\\u" + cp.toString(16).padStart(4, '0')
                       else "\\U" + cp.toString(16).padStart(8, '0'))
            else -> append(value, offset, offset + width)
        }
        offset += width
    }
}

internal fun zipBlocks(value: String): List<String> = buildList {
    var start = 0
    while (start < value.length) {
        var end = minOf(value.length, start + 256)
        if (value[end - 1].isHighSurrogate()) end--
        if (end <= start) break
        add(zipPlainText(value.substring(start, end)))
        start = end
    }
}

/** JVM native controls only. The outer screen owns disposal, picker lifetime and back navigation. */
@Composable
internal fun SkillZipPanel(
    form: SkillZipForm,
    foreground: Color,
    note: @Composable (String) -> Unit,
    button: @Composable (String, Boolean, () -> Unit) -> Unit,
    choose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(form) {
        form.tick()
        while (!form.finished) { delay(250); form.tick() }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        note(if (form.name == null) "导入本地 ZIP" else "本地 ZIP 复核 · ${form.name} · r${form.revision}")
        note("接收方 · ${form.target}\n设备 · ${form.device}\nCore 指纹 · ${form.identity}")
        form.notice?.let { note(it) }
        if (form.finished) return@Column
        if (form.busy || form.picking) {
            note(if (form.picking) "正在选择文件…" else "正在核对管理面，请勿重复操作。")
            return@Column
        }
        val item = form.view
        if (item == null) {
            if (form.revision == null) {
                note("仅限新装。ZIP ≤ 1 MiB，含 SKILL.md，可附 references/ 下的 .md、.txt。选取不会上传。")
                button("选择本地 ZIP", true, choose)
                form.selection?.let { file ->
                    note("本地文件 · ${file.size} 字节\nSHA-256 · ${file.sha256}")
                    note("预检将整包发送至上方 Core，切勿包含密钥。不会在本机解压或执行。")
                    button("发送 ZIP 预检", true) { scope.launch { form.preview(file) } }
                }
            } else {
                note("列表不公开此项描述。仅当这是待审的本地 ZIP 时，才在本机重新输入当前管理员密码核对原文。验证不会自动批准。")
                CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                    var password by remember(form) { mutableStateOf("") }
                    DisposableEffect(form) { onDispose { password = "" } }
                    TextField(password, { password = it }, label = "当前管理员密码",
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    button("验证并查看 ZIP 原文", form.validPassword(password)) {
                        val fresh = password
                        password = ""
                        scope.launch { form.review(fresh) }
                    }
                }
            }
            return@Column
        }
        note("${item.name} · ${item.files.size} 份文件\n整包 SHA-256 · ${item.sha256}")
        if (item.conflict) note("已有同名技能、历史或待审项。ZIP 不可覆盖，无法提交。")
        if (item.missingTools.isNotEmpty()) note("缺少工具：${zipPlainText(item.missingTools.joinToString())}")
        note("下方均为不受信文本。不会打开链接或执行内容。反斜线与不可见控制符已转义。")
        var index by remember(item) { mutableIntStateOf(0) }
        val file = item.files[index]
        LaunchedEffect(form, item, file) {
            // A rapid double click may coalesce selections. Count only a page that
            // stays in this composition through a frame, and track every file separately.
            withFrameNanos { }
            form.fileShown(item, file)
        }
        note("文件 ${index + 1}/${item.files.size} · ${file.path} · ${file.size} 字节\nSHA-256 · ${file.sha256}")
        key(file) {
            val blocks = remember(file) { zipBlocks(file.text) }
            if (blocks.isEmpty()) note("（空文件）")
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                items(blocks.size) { i ->
                    BasicText(blocks[i], style = TextStyle(color = foreground, fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp, lineHeight = 20.sp))
                }
            }
        }
        if (item.files.size > 1) {
            button("上一个文件", index > 0) { if (index > 0) index-- }
            button("下一个文件", index < item.files.lastIndex) { if (index < item.files.lastIndex) index++ }
        }
        if (item.conflict) return@Column
        note("本次确认剩余 ${form.seconds} 秒，过期须重新核对。")
        val action = form.decision
        if (action != null) {
            note(action.label)
            button("取消本次操作", true, form::cancel)
            button("确认操作", true) { scope.launch { form.confirm(action) } }
            return@Column
        }
        val allOpened = form.viewedAll(item)
        if (!allOpened) note("请逐个查看其余引用文件。")
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(form.checked, enabled = allOpened, role = Role.Checkbox) {
            form.acknowledge(item, it)
        }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(if (form.checked) ToggleableState.On else ToggleableState.Off, null, enabled = allOpened)
            Spacer(Modifier.width(10.dp))
            note("已预览全部文件并核对摘要")
        }
        if (item.revision == null) {
            button("提交 ZIP 待审…", form.checked) { form.propose(item, ZipChoice.Install) }
        } else {
            button("批准 ZIP…", form.checked) { form.propose(item, ZipChoice.Approve) }
            var reason by remember(item) { mutableStateOf("") }
            TextField(reason, { if (it.length <= 300) reason = it }, label = "驳回原因（最多 300 字）",
                maxLines = 4, modifier = Modifier.fillMaxWidth())
            button("驳回 ZIP…", form.checked && reason.isNotBlank()) { form.propose(item, ZipChoice.Reject, reason) }
        }
    }
}
