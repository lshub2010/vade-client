package vade.android.features.secondary

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.*
import kotlinx.serialization.json.*
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.android.integration.VadeConnection
import vade.ui.admin.AdminClient
import vade.ui.admin.AdminResult

/** The read-only C-08 projection. No endpoint, auth_mode, tool names, transport or clocks. */
internal data class NodeSummary(
    val id: String, val label: String?, val kind: String, val roles: List<String>,
    val status: String, val toolCount: Int?,
)

private fun JsonElement?.stringValue(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement?.displayName(): String? = stringValue()?.takeIf { value ->
    value.length in 1..256 && value.isNotBlank() && value.none {
        it.isISOControl() || it in '\u2028'..'\u202E' || it in '\u2066'..'\u2069'
    }
}

internal fun parseAdminNodes(response: JsonObject): List<NodeSummary> {
    fun invalid(): Nothing = throw UserIssue("无法核验节点列表，请刷新后重试。", retry = true)
    val nodes = response["items"] as? JsonArray ?: invalid()
    val seen = mutableSetOf<String>()
    return nodes.map { raw ->
        val node = raw as? JsonObject ?: invalid()
        val id = node["id"].displayName()?.takeIf { seen.add(it) } ?: invalid()
        val kind = when (node["kind"].stringValue()) {
            "module" -> "模块"
            "device" -> "设备"
            else -> "类型未知"
        }
        val roles = (node["capabilities"] as? JsonArray).orEmpty().mapNotNull {
            when (it.stringValue()) {
                "tools" -> "工具"
                "prompts" -> "提示词"
                "events" -> "事件"
                "model" -> "模型"
                "memory" -> "记忆"
                "bridge" -> "桥接"
                else -> null
            }
        }.distinct()
        // Only an unambiguous registry snapshot can establish availability.
        val status = if (node["revoked"] != JsonPrimitive(false)) "状态未知" else when (node["state"].stringValue()) {
            "online" -> "在线"
            "offline" -> "离线"
            else -> "状态未知"
        }
        val count = (node["tool_count"] as? JsonPrimitive)?.takeUnless { it.isString }
            ?.intOrNull?.takeIf { it >= 0 }
        NodeSummary(id, node["label"].displayName()?.takeUnless { it == id }, kind, roles, status, count)
    }
}

internal suspend fun readAdminNodes(admin: AdminClient, isCurrent: () -> Boolean): List<NodeSummary> {
    fun checkOwner() {
        if (!isCurrent()) throw UserIssue("请核验当前管理登录后再查看节点。", auth = true)
    }
    checkOwner()
    // The pinned resolver can renew on this explicit request. An expired
    // in-memory token alone is not a lost enrollment.
    val result = admin.get("/admin/api/nodes", JsonObject.serializer())
    checkOwner()
    return when (result) {
        is AdminResult.Ok -> parseAdminNodes(result.value)
        AdminResult.Unauthorized -> throw UserIssue("管理登录已失效，请重新验证。", auth = true)
        AdminResult.Forbidden -> throw UserIssue("当前管理身份无权查看节点。")
        AdminResult.NotImplemented -> throw UserIssue("当前内核不支持查看节点。")
        is AdminResult.Failure -> throw UserIssue("无法读取节点，请检查管理面连接后重试。", retry = true)
    }
}

/** CurrentAdmin's exact API owner plus its pinned client. Never query the paired chat route. */
@Composable
internal fun AdminTopology(connection: VadeConnection, go: (Destination) -> Unit) {
    val owner = connection.admin
    val client = connection.adminClient
    val state = connection.adminState
    key(owner, client) {
        var open by remember { mutableStateOf(false) }
        var revision by remember { mutableIntStateOf(0) }
        Panel {
            Section("节点拓扑")
            if (owner == null || client == null) {
                Hint(when {
                    state.busy -> "正在核验管理登录。"
                    state.indexUnreadable || state.canRetry -> state.message
                    else -> "需要有效的管理登录才能查看节点。"
                })
                if (!state.busy) VadeLiquidTextButton("管理登录", onClick = { go(Destination.Bind) })
            } else {
                Hint("管理面返回的只读快照，不会自动刷新。")
                VadeLiquidTextButton(if (open) "收起节点" else "查看节点", selected = open, onClick = { open = !open })
                if (open) Remote(revision, go, fetch = {
                    readAdminNodes(client) {
                        connection.admin === owner && connection.adminClient === client &&
                            connection.adminOwner.state.value.client === client
                    }
                }) { nodes ->
                    TopologyRows(nodes) { revision++ }
                }
            }
        }
    }
}

@Composable
private fun TopologyRows(nodes: List<NodeSummary>, refresh: () -> Unit) {
    val t = VadeDesign.tokens
    var page by remember(nodes) { mutableIntStateOf(0) }
    val size = 8
    val start = page * size
    val end = minOf(nodes.size, start + size)
    if (nodes.isEmpty()) Hint("管理面未返回任何节点。")
    else {
        Hint("第 ${start + 1}–$end 个，共 ${nodes.size} 个节点")
        for (i in start until end) {
            val node = nodes[i]
            HorizontalDivider(thickness = t.metrics.strokeHairline, color = t.colors.border)
            Column(verticalArrangement = Arrangement.spacedBy(t.spacing.space4)) {
                Text(node.label ?: node.id, style = t.typography.subtitle, color = t.colors.textPrimary)
                if (node.label != null) Hint(node.id)
                Text("${node.status} · ${node.kind} · " + (node.toolCount?.let { "$it 个工具" } ?: "工具数未知"),
                    style = t.typography.body, color = t.colors.textPrimary)
                Hint(if (node.roles.isEmpty()) "角色未提供" else "角色：" + node.roles.joinToString("、"))
            }
        }
    }
    Actions {
        if (start > 0) VadeLiquidTextButton("上一页", onClick = { page-- })
        if (end < nodes.size) VadeLiquidTextButton("下一页", onClick = { page++ })
        VadeLiquidTextButton("刷新节点", onClick = refresh)
    }
}
