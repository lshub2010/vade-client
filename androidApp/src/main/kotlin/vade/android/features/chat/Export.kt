package vade.android.features.chat

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import vade.android.design.components.VadeAction
import vade.ui.chat.*
import vade.ui.icon.VadeIcons

@Composable
internal fun ExportMenu(chat: ChatState, actions: ConversationActions, speech: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var show by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    fun save(uri: Uri?, json: Boolean) {
        if (uri == null || uri.scheme != "content") return
        val rows = chat.items.toList()
        if (rows.isEmpty()) {
            Toast.makeText(context, "请等会话加载完成后再导出", Toast.LENGTH_LONG).show()
            return
        }
        writing = true
        scope.launch {
            try {
                val ok = attempt {
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                            it.write(exportTranscript(rows, json))
                        }
                    }
                    true
                }
                Toast.makeText(context, if (ok == true) "已导出当前记录" else "保存失败，请检查目标位置", Toast.LENGTH_LONG).show()
            } finally { writing = false }
        }
    }
    val markdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { save(it, false) }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { save(it, true) }
    val canExport = !writing && chat.items.isNotEmpty()
    Box {
        val label = "更多会话操作"
        VadeAction(VadeIcons.More, label, selected = show, enabled = canExport || speech != null || actions.onOpenAgents != null) { show = true }
        ChatMenu(show, { show = false }) {
            fun launch(action: () -> Unit) {
                show = false
                runCatching(action).onFailure { Toast.makeText(context, "文件选择器不可用", Toast.LENGTH_SHORT).show() }
            }
            ChatMenuAction("在会话中查找", enabled = chat.items.isNotEmpty()) {
                show = false
                actions.find()
            }
            actions.onOpenAgents?.let { open ->
                ChatMenuAction("本会话的子代理") { show = false; open() }
            }
            if (speech != null) ChatMenuAction("本机语音输入", onClick = {
                show = false
                speech()
            })
            ChatMenuAction("导出已加载记录 · Markdown", enabled = canExport, onClick = {
                launch { markdown.launch("Vade.md") }
            })
            ChatMenuAction("导出已加载记录 · JSON", enabled = canExport, onClick = {
                launch { json.launch("Vade.json") }
            })
        }
    }
}

/** Explicit projection: never serialize credentials, arguments, raw results, drafts or blob IDs. */
internal fun exportTranscript(items: List<ChatItem>, json: Boolean): String {
    if (json) return buildJsonArray {
        for (item in items) add(buildJsonObject {
            when (item) {
                is ChatItem.Message -> {
                    val message = item.message
                    put("role", message.role.name.lowercase())
                    put("text", message.projection)
                    put("state", message.state.name.lowercase())
                    put("edited", message.edited)
                    put("superseded", message.superseded)
                }
                is ChatItem.Tool -> {
                    put("role", "tool")
                    put("name", item.call.name)
                    put("state", item.call.state.name)
                }
            }
        })
    }.toString()
    return buildString {
        appendLine("# Vade")
        for (item in items) {
            appendLine()
            when (item) {
                is ChatItem.Message -> {
                    val message = item.message
                    appendLine("## ${message.role.name} · ${message.state.name}")
                    val badges = message.toView().badges
                    if (badges.isNotEmpty()) appendLine(badges.joinToString(" · "))
                    appendLine()
                    appendLine(message.projection)
                }
                is ChatItem.Tool -> appendLine("**工具** · ${item.call.name} · ${item.call.state.name}")
            }
        }
    }
}
