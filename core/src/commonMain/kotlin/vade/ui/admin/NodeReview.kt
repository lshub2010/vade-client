package vade.ui.admin

import kotlinx.serialization.json.*

private val nodeTag = Regex("\"node-v1-[0-9a-f]{32}\"")
private val nodeInstance = Regex("[a-z0-9][a-z0-9-]{0,31}")
private val toolName = Regex("[a-z][a-z0-9_]{0,63}")
private val riskLevels = listOf("low", "medium", "high")
private val modes = setOf("exclusive", "pooled", "mirrored")

private fun JsonElement?.string() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonElement?.flag() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
internal fun JsonElement?.nonNegative() =
    (this as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 }

private fun validNode(value: String) =
    validInviteModuleId(value.substringBefore('#')) && nodeInstance.matches(value.substringAfter('#', ""))

private fun JsonElement?.names(limit: Int, valid: (String) -> Boolean): List<String>? {
    val list = this as? JsonArray ?: return null
    if (list.size > limit) return null
    val ids = linkedSetOf<String>()
    for (entry in list) {
        val name = entry.string() ?: return null
        if (!valid(name) || !ids.add(name)) return null
    }
    return ids.toList()
}

internal fun JsonElement?.boundIds() = names(64, ::validNode)
private fun modeLabel(id: String?) = when (id) {
    "exclusive" -> "单实例"
    "pooled" -> "实例池"
    "mirrored" -> "镜像"
    else -> "未登记"
}

private fun riskLabel(id: String) = when (id) {
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    else -> "未知"
}

internal enum class NodeMutation { SWITCH, DISCONNECT, REVOKE, CONCURRENCY, RISK }

/** No public constructor, raw request editor or server-provided endpoint. */
class NodeAction internal constructor(
    internal val kind: NodeMutation,
    val label: String,
    val question: String,
    internal val changes: JsonObject = buildJsonObject {},
) {
    val permanent get() = kind == NodeMutation.REVOKE
    internal val suffix get() = when (kind) {
        NodeMutation.DISCONNECT -> "/disconnect"
        NodeMutation.REVOKE -> "/revoke"
        else -> ""
    }
    internal fun matches(review: NodeReview): Boolean = when (kind) {
        NodeMutation.SWITCH -> changes["enabled"].flag() == review.enabled
        NodeMutation.DISCONNECT -> !review.connected
        NodeMutation.REVOKE -> false
        NodeMutation.CONCURRENCY -> changes["concurrency"].string() == review.effectiveMode
        NodeMutation.RISK -> (changes["risk"] as? JsonObject)?.entries?.singleOrNull()?.let { item ->
            review.tools.singleOrNull { it.name == item.key }?.effective == item.value.string()
        } ?: false
    }
}

class ReviewedTool internal constructor(val name: String, private val declared: String, internal val effective: String) {
    val description get() = "$name · 声明风险 ${riskLabel(declared)} · 当前 ${riskLabel(effective)}"
}

/** A bounded projection held only between the native review and an explicit confirmation. */
class NodeReview internal constructor(
    val id: String,
    internal val tag: String,
    internal val enabled: Boolean,
    internal val connected: Boolean,
    private val sessions: Int?,
    private val declaredMode: String?,
    internal val effectiveMode: String?,
    options: List<String>,
    val tools: List<ReviewedTool>,
    private val moduleIds: List<String>,
    internal val keyIds: List<String>,
    private val keyTools: List<String>,
) {
    val summary = "${if (connected) "已连接" else "未连接"} · ${if (enabled) "已启用" else "已停用"} · " +
        "${tools.size} 个登记工具 · " + (sessions?.let { "可能影响 $it 个会话" } ?: "受影响会话数未知")
    val mode = "并发准入 · 声明 ${modeLabel(declaredMode)} · 当前 ${modeLabel(effectiveMode)}"
    private val moduleScope = "本次 Core 运行期间生效，不改变在途调用；重启后须重新核对。\n" +
        "影响同模块的 ${moduleIds.size} 个实例：\n" + moduleIds.joinToString("\n")
    private val riskActions = tools.associateWith { tool ->
        riskLevels.drop(riskLevels.indexOf(tool.effective) + 1).map { level ->
            NodeAction(NodeMutation.RISK, "上调至${riskLabel(level)}风险…",
                "将 ${tool.name} 的风险从${riskLabel(tool.effective)}上调至${riskLabel(level)}？" +
                    "本次运行内不可调低。$moduleScope",
                buildJsonObject { put("risk", buildJsonObject { put(tool.name, level) }) })
        }
    }
    fun actionsFor(tool: ReviewedTool) = riskActions[tool].orEmpty()
    val controls = buildList {
        add(NodeAction(NodeMutation.SWITCH,
            if (enabled) "停用此实例…" else "允许此实例重连…",
            if (enabled) "停用 $id？停用跨重启保留，下一轮无法再调用此实例的工具。"
            else "允许 $id 重新连接？不会自动启动模块，须重新注册后才会提供服务。",
            buildJsonObject { put("enabled", !enabled) }))
        if (connected) add(NodeAction(NodeMutation.DISCONNECT, "断开这次连接…",
            "断开 $id 的当前连接？保留配对和启用状态，模块可以立即重连。"))
        for (choice in options.filter { it != effectiveMode }) {
            val action = if (choice == "exclusive") "限制为单实例" else "恢复声明的${modeLabel(choice)}准入"
            add(NodeAction(NodeMutation.CONCURRENCY, "$action…", "为 $id $action？$moduleScope",
                buildJsonObject { put("concurrency", choice) }))
        }
        add(NodeAction(NodeMutation.REVOKE, "吊销同一密钥的全部绑定…",
            "永久吊销 $id 使用的密钥？以下 ${keyIds.size} 个绑定都会移除，必须重新配对。\n" +
                keyIds.joinToString("\n") + "\n涉及 ${keyTools.size} 个工具。" +
                if (keyTools.isEmpty()) "" else "\n" + keyTools.joinToString("\n")))
    }
    internal fun offers(action: NodeAction) =
        action in controls || riskActions.values.any { action in it }
}

internal fun parseNodeReview(data: JsonObject, node: AdminNode): NodeReview? {
    val id = data["id"].string()?.takeIf { it == node.id && validNode(it) } ?: return null
    val etag = data["etag"].string()?.takeIf(nodeTag::matches) ?: return null
    val enabled = data["enabled"].flag()?.takeIf { it == node.enabled } ?: return null
    val connected = data["connected"].flag() ?: return null
    val module = id.substringBefore('#')
    val peers = data["module_node_ids"].boundIds()?.takeIf { nodes ->
        id in nodes && nodes.all { it.substringBefore('#') == module }
    } ?: return null
    val impact = data["impact"] as? JsonObject ?: return null
    val names = impact["tool_names"].names(64, toolName::matches) ?: return null
    if (names.size != impact["tool_count"].nonNegative()) return null
    val sessions = if (impact["sessions_affected"] == JsonNull) null
        else impact["sessions_affected"].nonNegative() ?: return null
    val revocation = data["revocation"] as? JsonObject ?: return null
    val bindings = revocation["node_ids"].boundIds()?.takeIf { id in it } ?: return null
    val modules = bindings.map { it.substringBefore('#') }.toSet()
    val affected = revocation["tool_names"].names(256) {
        it.substringBefore('/') in modules && toolName.matches(it.substringAfter('/', ""))
    } ?: return null
    if (affected.size != revocation["tool_count"].nonNegative() ||
        names.any { "$module/$it" !in affected }) return null
    val admission = data["concurrency"] as? JsonObject ?: return null
    val options = admission["options"].names(2) { it in modes } ?: return null
    val declared = admission["declared"].string()
    val effective = admission["effective"].string()
    if (declared == null) {
        if (admission["declared"] != JsonNull || admission["effective"] != JsonNull ||
            options.isNotEmpty() || names.isNotEmpty()) return null
    } else if (declared !in modes || declared !in options || effective !in options ||
        options.any { it != declared && it != "exclusive" }) return null
    val risks = data["risks"] as? JsonArray ?: return null
    if (risks.size != names.size) return null
    val tools = risks.map { item ->
        val entry = item as? JsonObject ?: return null
        val name = entry["name"].string()?.takeIf { it in names } ?: return null
        val from = entry["declared"].string()?.takeIf { it in riskLevels } ?: return null
        val level = entry["effective"].string()?.takeIf { it in riskLevels } ?: return null
        if (riskLevels.indexOf(from) > riskLevels.indexOf(level)) return null
        ReviewedTool(name, from, level)
    }
    if (tools.map { it.name }.distinct().size != names.size) return null
    return NodeReview(id, etag, enabled, connected, sessions, declared, effective, options, tools,
        peers, bindings, affected)
}
