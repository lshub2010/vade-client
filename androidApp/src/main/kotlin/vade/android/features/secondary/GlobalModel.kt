package vade.android.features.secondary

import vade.android.design.components.phoneEditorColors
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.*
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.tokens.VadeDesign
import vade.ui.admin.AdminClient
import vade.ui.admin.AdminResult

private const val CONFIG = "/admin/api/config"
private const val DEFAULT_MODEL = "llm.default_model"

internal data class DefaultSelection(
    val current: String,
    val choices: List<String>,
    val tag: String?,
    val source: String?,
    val writable: Boolean,
) {
    fun canSet(id: String): Boolean = writable && id != current && id in choices && tag != null
}

private fun JsonElement?.wireString(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonElement?.wireFlag(): Boolean? = (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

/** Only consume the administrator's own allow-list. The paired chat Core may be another host. */
internal fun parseDefaultSelection(config: JsonObject): DefaultSelection {
    val items = (config["items"] as? JsonArray) ?: throw UserIssue("无法读取管理配置。")
    val row = items.filterIsInstance<JsonObject>().singleOrNull { it["key"].wireString() == DEFAULT_MODEL }
        ?: throw UserIssue("此管理面未开放全局模型设置。请由管理员在内核配置中修改。")
    val value = row["value"].wireString() ?: throw UserIssue("管理面未返回当前默认模型。")
    val choices = (row["values"] as? JsonArray).orEmpty().mapNotNull { it.wireString() }
        .filter { it.isEmpty() || validModelId(it) }.distinct()
    val tag = row["etag"].wireString()?.takeIf {
        it.length in 3..258 && it.first() == '"' && it.last() == '"' &&
            it.drop(1).dropLast(1).all { ch -> ch.code in 33..126 && ch != '"' }
    }
    val source = row["source"].wireString()
    return DefaultSelection(value, choices, tag, source,
        row["writable"].wireFlag() == true && source !in setOf("env", "cli") && row["mode"].wireString() == "hot" &&
            tag != null && choices.isNotEmpty())
}

internal fun validModelId(id: String) = id == id.trim() && id.none { it.isISOControl() } &&
    id.substringBefore('/').isNotBlank() && id.substringAfter('/', "").isNotBlank() && !id.endsWith('/')

private suspend fun readDefault(admin: AdminClient): DefaultSelection =
    parseDefaultSelection(admin.get(CONFIG, JsonObject.serializer()).valueOrThrow())

private suspend fun updateDefault(admin: AdminClient, before: DefaultSelection, id: String): String {
    if (!before.canSet(id) || !admin.hasToken) throw UserIssue("管理权限或可用模型已变化，请刷新。")
    val response = admin.send(HttpMethod.Put, CONFIG, JsonObject.serializer(),
        buildJsonObject { put("key", DEFAULT_MODEL); put("value", id) }, ifMatch = requireNotNull(before.tag))
    if (response is AdminResult.Failure && response.code == "TOOL_CONFLICT")
        throw UserIssue("其他管理员已修改配置。请核对最新值后再决定。")
    val result = response.valueOrThrow()
    val applied = result["applied"].wireFlag()
    val restart = result["needs_restart"].wireFlag()
    val after = readDefault(admin)
    if (after.current != id) throw UserIssue("重新读取的默认模型与提交值不同，请核对当前配置。")
    return when {
        applied == true && restart == false -> "已核对全局设置，使用默认值的会话将在下一轮生效。"
        restart == true -> "已保存，需要管理员重启内核才会生效。"
        else -> "已保存，但内核未确认运行时是否生效。"
    }
}

private fun defaultTitle(id: String) = id.ifEmpty { "按优先级自动选择" }

@Composable
internal fun GlobalModel(admin: AdminClient, go: (Destination) -> Unit) {
    val op = rememberMutation()
    var refresh by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    Panel {
        Section("管理目标")
        Text(admin.baseUrl)
        Hint("只修改此管理面对应的内核。已单独设置模型的会话不受影响。")
        VadeLiquidButton(enabled = !op.working, onClick = { refresh++ }) { Text("刷新配置") }
        Feedback(op, go)
    }
    Remote(refresh, go, fetch = { readDefault(admin) }) { config ->
        Panel {
            Hint("当前全局设置")
            Section(defaultTitle(config.current))
            if (!config.writable || op.readOnly) Hint(
                when (config.source) {
                    "env" -> "环境变量覆盖此设置，不能从这里修改。"
                    "cli" -> "启动参数覆盖此设置，不能从这里修改。"
                    else -> "管理面未授予修改权限或缺少安全的更新条件，当前只读。"
                }
            )
        }
        if (config.writable && !op.readOnly) {
            var selection by remember(config) { mutableStateOf<String?>(null) }
            val matches = config.choices.filter { defaultTitle(it).contains(search.trim(), ignoreCase = true) }
            var shown by remember(config, search) { mutableIntStateOf(20) }
            if (config.choices.size > 8) {
                TextField(search, { search = it }, label = "筛选可用模型", singleLine = true,
                    modifier = Modifier.fillMaxWidth(), colors = phoneEditorColors(),
                    cursorBrush = SolidColor(VadeDesign.colors.accent))
            }
            if (matches.isEmpty()) EmptyState("未找到匹配的模型")
            matches.take(shown).forEach { id ->
                if (id == config.current) Hint("正在使用 · ${defaultTitle(id)}")
                else if (!op.working) Entry(defaultTitle(id), "设为全局默认") { selection = id }
            }
            if (matches.size > shown) VadeLiquidButton(onClick = { shown += 20 }) { Text("显示更多") }
            selection?.let { id ->
                Confirm("更改全局默认模型？",
                    "${admin.baseUrl}\n从「${defaultTitle(config.current)}」改为「${defaultTitle(id)}」。\n此更改影响该内核上所有跟随默认设置的会话。",
                    "确认更改", { selection = null }) {
                    selection = null
                    op.run {
                        // Never auto-replay a failed or ambiguous write. Always fetch a fresh tag.
                        try { updateDefault(admin, config, id) } finally { refresh++ }
                    }
                }
            }
        }
    }
}
