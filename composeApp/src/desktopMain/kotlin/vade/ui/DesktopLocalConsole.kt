package vade.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.onFocusChanged
import vade.ui.app.TrackTextInputFocus
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.tokens.VadeDesign
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicReference

internal data class ConsoleView(val active: Boolean = false, val text: String = "", val status: String = "")

/** Direct keyboard input only. Never receives a chat message, tool event, remote path, or model action. */
internal class DesktopLocalConsole(private val scope: CoroutineScope) {
    private var generation = 0
    private var process: Process? = null
    private var reader: Job? = null
    private var lastWrite: Job? = null
    private var charset: Charset = Charsets.UTF_8
    private var starting = false

    var view by mutableStateOf(ConsoleView())
        private set

    fun start() {
        if (process != null || starting) return
        val epoch = ++generation
        starting = true
        view = ConsoleView(status = "正在启动本机 Shell…")
        scope.launch {
            val pending = AtomicReference<Process?>(null)
            val launched = try {
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching {
                    val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
                    val argv = if (windows) {
                        val root = System.getenv("SystemRoot") ?: "C:\\Windows"
                        listOf(File(root, "System32/cmd.exe").path, "/Q", "/D")
                    } else if (File("/bin/bash").canExecute()) listOf("/bin/bash", "--noprofile", "--norc")
                    else listOf("/bin/sh")
                    val builder = ProcessBuilder(argv).redirectErrorStream(true)
                    File(System.getProperty("user.home")).takeIf { it.isDirectory }?.let { builder.directory(it) }
                    val keep = setOf("PATH", "HOME", "USER", "LOGNAME", "TMPDIR", "TEMP", "TMP", "SYSTEMROOT",
                        "WINDIR", "USERPROFILE", "HOMEDRIVE", "HOMEPATH", "LANG", "LC_ALL", "COMSPEC", "PATHEXT")
                    builder.environment().keys.retainAll { it.uppercase() in keep }
                    builder.environment()["TERM"] = "dumb"
                    builder.start().also { pending.set(it) } to if (windows) Charset.defaultCharset() else Charsets.UTF_8
                } }.also { pending.set(null) }
            } finally {
                pending.getAndSet(null)?.let(::terminate)
            }
            if (generation != epoch) {
                launched.getOrNull()?.first?.let(::terminate)
                return@launch
            }
            starting = false
            val live = launched.getOrNull()
            if (live == null) {
                view = ConsoleView(status = "无法启动系统 Shell。")
                return@launch
            }
            process = live.first
            charset = live.second
            view = ConsoleView(active = true, status = "本机 Shell · 输入不会发送到 Core")
            reader = scope.launch(Dispatchers.IO) {
                val code = runCatching {
                    val buffer = CharArray(2048)
                    val guard = ConsoleOutputFilter()
                    live.first.inputStream.bufferedReader(live.second).use { stream ->
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            val chunk = guard.filter(String(buffer, 0, n))
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                if (generation == epoch) append(chunk)
                            }
                        }
                    }
                    live.first.waitFor()
                }.getOrNull()
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    if (generation == epoch) {
                        process = null
                        view = view.copy(active = false, status = code?.let { "Shell 已结束 · 退出码 $it" } ?: "Shell 已结束")
                    }
                }
            }
        }
    }

    /** Write only a single visible, manually submitted command. Never accept bracketed paste/newlines. */
    fun submit(command: String): Boolean {
        val live = process ?: return false
        if (command.isBlank() || command.length > 2048 || command.any { it.isISOControl() }) return false
        val epoch = generation
        val encoding = charset
        append("> $command\n")
        val prior = lastWrite
        lastWrite = scope.launch(Dispatchers.IO) {
            prior?.join()
            val result = runCatching {
                synchronized(live) {
                    live.outputStream.write((command + System.lineSeparator()).toByteArray(encoding))
                    live.outputStream.flush()
                }
            }
            if (result.isFailure) kotlinx.coroutines.withContext(Dispatchers.Main) {
                if (generation == epoch) append("无法写入 Shell。\n")
            }
        }
        return true
    }

    fun stop(clear: Boolean = false) {
        generation++
        starting = false
        reader?.cancel()
        reader = null
        lastWrite?.cancel()
        lastWrite = null
        process?.let(::terminate)
        process = null
        view = if (clear) ConsoleView() else view.copy(active = false, status = "已停止本机 Shell")
    }

    private fun append(s: String) { view = view.copy(text = (view.text + s).takeLast(65_536)) }

    private fun terminate(live: Process) {
        runCatching { live.descendants().use { children -> children.forEach { it.destroyForcibly() } } }
        runCatching { live.destroyForcibly() }
    }
}

/** Strip ANSI CSI and string controls across reads. These are displayed bytes, never terminal actions. */
internal class ConsoleOutputFilter {
    private var state = 0

    fun filter(raw: String): String = buildString {
        raw.forEach { c ->
            when (state) {
                1 -> state = when (c) { '[' -> 2; ']', 'P', '_', '^', 'X' -> 3; else -> 0 }
                2 -> if (c in '@'..'~') state = 0
                3 -> if (c == '\u0007') state = 0 else if (c == '\u001b') state = 4
                4 -> state = if (c == '\\' || c == '\u0007') 0 else 3
                else -> when {
                    c == '\u001b' -> state = 1
                    c == '\u009b' -> state = 2
                    c == '\u009d' -> state = 3
                    c == '\n' || c == '\t' || (!c.isISOControl() &&
                        c !in '\u202a'..'\u202e' && c !in '\u2066'..'\u2069') -> append(c)
                }
            }
        }
    }
}

@Composable
internal fun DesktopLocalConsolePane(console: DesktopLocalConsole) {
    val colors = VadeDesign.colors
    val snapshot = console.view
    val scroll = rememberScrollState()
    var command by remember { mutableStateOf(TextFieldValue()) }
    var focused by remember { mutableStateOf(false) }
    TrackTextInputFocus(snapshot.active && focused)
    fun send() {
        if (command.composition == null && console.submit(command.text)) command = TextFieldValue()
    }
    LaunchedEffect(snapshot.text) { scroll.scrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(if (snapshot.status.isBlank()) "本机 Shell · 默认未启动" else snapshot.status,
                Modifier.weight(1f), color = colors.textSecondary, style = VadeDesign.typography.caption, maxLines = 2)
            ConsoleAction(if (snapshot.active) "停止" else "启动本机 Shell") {
                if (snapshot.active) { console.stop(); command = TextFieldValue() } else console.start()
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(colors.surface, RoundedCornerShape(7.dp))
            .verticalScroll(scroll).padding(8.dp)) {
            SelectionContainer {
                Text(snapshot.text.ifBlank { "只执行你在这里输入的命令。不支持密码输入或全屏程序。" },
                    color = colors.onSurface,
                    style = VadeDesign.typography.caption.copy(fontFamily = FontFamily.Monospace))
            }
        }
        if (snapshot.active) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            BasicTextField(
                value = command,
                onValueChange = { new ->
                    if (new.text.length <= 2048 && new.text.none { it.isISOControl() }) command = new
                },
                singleLine = true,
                textStyle = VadeDesign.typography.caption.copy(color = colors.onSurface, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.weight(1f).background(colors.surface, RoundedCornerShape(6.dp)).padding(7.dp)
                    .semantics { contentDescription = "本机 Shell 命令" }
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent {
                        if (it.type != KeyEventType.KeyDown || it.key != Key.Enter ||
                            it.isCtrlPressed || it.isMetaPressed || it.isShiftPressed || it.isAltPressed ||
                            command.composition != null) false else { send(); true }
                    },
                decorationBox = { input ->
                    Box {
                        if (command.text.isEmpty()) Text("输入命令，按 Enter 执行", color = colors.textSecondary,
                            style = VadeDesign.typography.caption)
                        input()
                    }
                },
            )
            ConsoleAction("执行") { send() }
        }
    }
}

@Composable
private fun ConsoleAction(label: String, onClick: () -> Unit) {
    val colors = VadeDesign.colors
    Box(Modifier.clip(RoundedCornerShape(6.dp)).background(colors.primary.copy(alpha = .14f))
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 7.dp, vertical = 6.dp)) {
        Text(label, style = VadeDesign.typography.caption, color = colors.primary)
    }
}
