package vade.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

/** C-08 projection. Do not retain endpoints, routing keys, tool names or transport details. */
data class AdminNode internal constructor(
    val id: String, val label: String?, val kind: String, val roles: List<String>,
    val status: String, val toolCount: Int?, val enabled: Boolean?,
    internal val rejected: Boolean,
) {
    val management get() = if (rejected) "不可管理"
        else if (status == "待配对") "仅可撤销原邀请" else when (enabled) {
        true -> "已启用"
        false -> "已停用"
        null -> "管理状态未知"
    }
}

private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonElement?.count(): Int? = (this as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 }
private fun JsonElement?.displayName(): String? = text()?.takeIf { value ->
    value.length in 1..256 && value.isNotBlank() && value.none {
        it.isISOControl() || it in '\u2028'..'\u202E' || it in '\u2066'..'\u2069'
    }
}

private val instancePattern = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
private fun governable(node: JsonObject, id: String): Boolean {
    val module = node["module_id"].text() ?: return false
    val instance = node["instance_id"].text() ?: return false
    return node["kind"].text() == "module" && node["revoked"] == JsonPrimitive(false) &&
        node["state"].text() in setOf("online", "offline", "degraded") &&
        validInviteModuleId(module) && instancePattern.matches(instance) && id == "$module#$instance"
}

/** Missing or inconsistent disabled_ids means unknown, never enabled by inference. */
fun parseNodeDirectory(response: JsonObject): List<AdminNode>? {
    val items = response["items"] as? JsonArray ?: return null
    val rows = linkedMapOf<String, JsonObject>()
    for (raw in items) {
        val node = raw as? JsonObject ?: return null
        val id = node["id"].displayName() ?: return null
        if (rows.put(id, node) != null) return null
    }
    val disabled = (response["disabled_ids"] as? JsonArray)?.let { ids ->
        val set = mutableSetOf<String>()
        for (entry in ids) {
            val id = entry.displayName() ?: return@let null
            if (id !in rows || !set.add(id)) return@let null
        }
        set
    }
    return rows.map { (id, node) ->
        val kind = when (node["kind"].text()) {
            "module" -> "模块"
            "device" -> "设备"
            else -> "类型未知"
        }
        val roles = (node["capabilities"] as? JsonArray).orEmpty().mapNotNull {
            when (it.text()) {
                "tools" -> "工具"
                "prompts" -> "提示词"
                "events" -> "事件"
                "model" -> "模型"
                "memory" -> "记忆"
                "bridge" -> "桥接"
                else -> null
            }
        }.distinct()
        // Entries can remain in the audit-friendly registry projection after revocation.
        // Rejection alone is not proof that a particular binding was revoked.
        val rejected = node["revoked"] == JsonPrimitive(true) && node["state"].text() == "rejected"
        val status = if (rejected) "已拒绝" else if (node["revoked"] != JsonPrimitive(false)) "状态未知"
        else when (node["state"].text()) {
            "online" -> "在线"
            "offline" -> "离线"
            "pending" -> if (kind == "模块" && node["module_id"].text()?.let(::validInviteModuleId) == true &&
                id == "${node["module_id"].text()}#${node["instance_id"].text()}" &&
                node["tool_count"].count() == 0) "待配对" else "状态未知"
            "degraded" -> if (governable(node, id)) "服务受限" else "状态未知"
            else -> "状态未知"
        }
        val enabled = if (disabled == null || !governable(node, id)) null else id !in disabled
        AdminNode(id, node["label"].displayName()?.takeUnless { it == id }, kind,
            roles, status, node["tool_count"].count(), enabled, rejected)
    }
}

/** Only the signed, pinned client is exposed. Explicit actions never run on another login. */
class NodeAccess internal constructor(internal val client: AdminClient)
class NodeDirectory(private val access: NodeAccess, private val current: () -> Boolean) {
    var rows by mutableStateOf<List<AdminNode>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var hasSnapshot by mutableStateOf(false)
        private set
    var confirmation by mutableStateOf<AdminNode?>(null, referentialEqualityPolicy())
        private set
    var requiresPreview by mutableStateOf(false)
        private set
    var preview by mutableStateOf<NodeReview?>(null)
        private set
    var chosen by mutableStateOf<NodeAction?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var live by mutableStateOf(false)
        private set
    private var revision = 0
    private var disposed = false
    private val active get() = !disposed && current()

    fun dispose() {
        disposed = true
        live = false
        forget()
    }

    private fun forget() {
        revision++
        rows = emptyList()
        hasSnapshot = false
        discardReview()
    }

    private fun discardReview() {
        confirmation = null
        preview = null
        chosen = null
    }

    private fun eligible(node: AdminNode) = active && !busy && hasSnapshot &&
        node.enabled != null && rows.any { it === node }

    // Legacy Core supports only the explicit switch. Once the signed listener
    // advertises review support, never silently downgrade if a lookup fails.
    internal fun propose(node: AdminNode) {
        if (!requiresPreview && eligible(node)) confirmation = node
    }

    private suspend fun inspect(node: AdminNode): NodeReview? {
        val reply = access.client.get("/admin/api/nodes/${node.id.encodeURLPathPart()}/governance",
            JsonObject.serializer())
        return (reply as? AdminResult.Ok)?.value?.let { parseNodeReview(it, node) }
    }

    suspend fun review(node: AdminNode) {
        if (!eligible(node)) return
        if (!requiresPreview) return propose(node)
        val started = ++revision
        busy = true
        notice = null
        discardReview()
        try {
            val value = inspect(node)
            if (!active || started != revision) return
            if (value == null) {
                notice = "无法核验该实例的最新影响范围，请刷新节点。未执行变更。"
                return
            }
            confirmation = node
            preview = value
        } finally { busy = false }
    }

    fun choose(action: NodeAction) {
        if (active && !busy && chosen == null && requiresPreview && preview?.offers(action) == true)
            chosen = action
    }

    fun cancel() {
        if (!busy) discardReview()
    }

    suspend fun refresh() {
        if (!active || busy) return
        busy = true
        notice = null
        try {
            read()
        } finally {
            busy = false
        }
    }

    /** Scoped to the visible view. No Web stream, background watcher or write retry. */
    suspend fun watch() {
        var attempts = 0
        suspend fun update() {
            while (active && busy) delay(50)
            if (active) read(passive = true)
        }
        try {
            while (active) {
                val end = try {
                    access.client.observeNodes({ active }, connected = {
                        update()
                        live = active && hasSnapshot
                    }, invalidate = { update() })
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    NodeStreamEnd.DISCONNECTED
                }
                if (live && end == NodeStreamEnd.STALE) attempts = 0
                live = false
                if (!active) return
                when (end) {
                    NodeStreamEnd.STALE -> {
                        // The same native owner can renew. Never move work to another login.
                        if (++attempts > 3) return
                        delay(300)
                    }
                    NodeStreamEnd.DISCONNECTED -> {
                        if (++attempts > 3) return
                        delay(1_000L * attempts)
                    }
                    NodeStreamEnd.UNAVAILABLE -> return
                    NodeStreamEnd.REJECTED -> {
                        forget()
                        notice = "管理登录无法订阅节点，请重新验证。"
                        return
                    }
                }
            }
        } finally {
            live = false
        }
    }

    private suspend fun read(passive: Boolean = false) {
        if (!passive) forget()
        val started = ++revision
        val result = access.client.get("/admin/api/nodes", JsonObject.serializer(),
            listOf("governance_v1" to "1", "governance_v2" to "1"))
        if (!active || revision != started) return
        val data = (result as? AdminResult.Ok)?.value
        val wasVersioned = requiresPreview
        if (data?.containsKey("governance_v2") == true) requiresPreview = true
        val items = data?.takeIf { !requiresPreview || it["governance_v2"] == JsonPrimitive(true) }
            ?.let(::parseNodeDirectory)
        if (items != null) {
            if (confirmation != null && (rows != items || wasVersioned != requiresPreview)) {
                discardReview()
                notice = "节点状态已变更，请重新核对。"
            }
            rows = items
            hasSnapshot = true
            return
        }
        forget()
        live = false
        notice = when (result) {
            AdminResult.Unauthorized -> "管理登录已失效，请重新验证。"
            AdminResult.Forbidden -> "当前管理身份无权查看节点。"
            AdminResult.NotImplemented -> "此管理面不支持节点查询。"
            else -> "无法核验最新节点状态，请刷新。"
        }
    }

    val question: String? get() = if (requiresPreview) chosen?.question else confirmation?.let { node ->
        val tools = node.toolCount?.let { "该节点的 $it 个工具" } ?: "该节点的全部工具"
        if (node.enabled == true) "停用 ${node.id}？下一轮将无法调用$tools。"
        else "允许 ${node.id} 重新连接？这不会启动模块；它必须重新注册才能恢复服务。"
    }

    suspend fun confirm() {
        val node = confirmation ?: return
        if (!eligible(node)) return
        if (requiresPreview) {
            val reviewed = preview ?: return
            val action = chosen ?: return
            if (reviewed.id != node.id || !reviewed.offers(action)) return
            return applyReviewed(node, reviewed, action)
        }
        val target = !(node.enabled ?: return)
        busy = true
        forget() // a lost reply cannot be mistaken for a still-actionable stale snapshot
        val uncertain = "未能确认变更结果，请先刷新节点状态。"
        notice = null
        try {
            val reply = access.client.send(HttpMethod.Patch, "/admin/api/nodes/${node.id.encodeURLPathPart()}",
                JsonObject.serializer(), buildJsonObject { put("enabled", target) })
            if (!active) return
            if (reply !is AdminResult.Ok) {
                notice = when (reply) {
                    AdminResult.Forbidden -> "没有修改节点的权限。"
                    AdminResult.Unauthorized -> "管理登录已失效，请重新验证。"
                    AdminResult.NotImplemented -> "管理面暂不支持修改节点。"
                    else -> uncertain
                }
                return
            }
            val response = reply.value
            val impact = response["impact"] as? JsonObject
            val tools = impact?.get("tool_count").count()
            val sessions = impact?.get("sessions_affected").count()
            if (response["ok"] != JsonPrimitive(true) || response["id"].text() != node.id ||
                tools == null || sessions == null ||
                (impact?.get("changes") as? JsonObject)?.get("enabled") != JsonPrimitive(target)
            ) {
                notice = uncertain
                return
            }
            val audit = if (response["audit_unavailable"] == JsonPrimitive(true)) " 审计记录不可用。" else ""
            val action = if (target) "已允许重连，须等待模块重新注册。" else "已停用，下一轮不再提供工具。"
            val detail = "$action 影响：$tools 个工具，$sessions 个会话。$audit"
            // One read-back after a confirmed write. No automatic reconnect or retries.
            read()
            if (active) {
                val verified = rows.singleOrNull { it.id == node.id }?.enabled == target
                notice = detail + if (verified) "" else " 未核验到对应的新状态，请刷新。"
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (active) notice = uncertain
        } finally {
            busy = false
        }
    }

    private suspend fun applyReviewed(node: AdminNode, reviewed: NodeReview, action: NodeAction) {
        busy = true
        forget()
        notice = null
        val uncertain = "未能确认变更结果，请刷新节点核对，不要重复提交。"
        try {
            val method = if (action.suffix.isEmpty()) HttpMethod.Patch else HttpMethod.Post
            val path = "/admin/api/nodes/${node.id.encodeURLPathPart()}${action.suffix}"
            val reply = access.client.send(method, path, JsonObject.serializer(), action.changes,
                ifMatch = reviewed.tag)
            if (!active) return
            if (reply is AdminResult.Failure && reply.code == "TOOL_CONFLICT") {
                read()
                if (active) notice = "绑定、工具或运行状态已变更，请重新核对影响范围。未重试。"
                return
            }
            if (reply !is AdminResult.Ok) {
                notice = when (reply) {
                    AdminResult.Unauthorized -> "管理登录已失效，请重新验证。"
                    AdminResult.Forbidden -> "当前管理身份无权执行该操作。"
                    else -> uncertain
                }
                return
            }
            val receipt = reply.value
            val impact = receipt["impact"] as? JsonObject
            val complete = when (action.kind) {
                NodeMutation.REVOKE -> receipt["connections_closed"].nonNegative() != null &&
                    receipt["unbound"].boundIds()?.toSet() == reviewed.keyIds.toSet()
                NodeMutation.DISCONNECT -> true
                else -> receipt["id"].text() == node.id && impact?.get("changes") == action.changes &&
                    impact["tool_count"].nonNegative() != null
            }
            if (receipt["ok"] != JsonPrimitive(true) || !complete) {
                notice = uncertain
                return
            }
            val audit = if (receipt["audit_unavailable"] == JsonPrimitive(true) ||
                receipt["audit_id"].text().isNullOrBlank()) " 未确认审计记录。" else ""
            read()
            if (!active) return
            val updated = rows.singleOrNull { it.id == node.id && it.enabled != null }
            val checked = when (action.kind) {
                NodeMutation.REVOKE -> hasSnapshot && rows.none { it.id in reviewed.keyIds && !it.rejected }
                NodeMutation.SWITCH -> updated?.enabled == !reviewed.enabled
                else -> updated?.let { inspect(it) }?.let(action::matches) == true
            }
            if (!active) return
            val result = when (action.kind) {
                NodeMutation.SWITCH -> if (reviewed.enabled) "已停用，下一轮不再提供工具。"
                    else "已允许重连，须等待模块重新注册。"
                NodeMutation.DISCONNECT -> "已请求断开，模块可以立即重连。"
                NodeMutation.REVOKE -> "已吊销此密钥并移除 ${reviewed.keyIds.size} 个绑定。"
                NodeMutation.CONCURRENCY -> "已调整并发准入，重启后须重新核对。"
                NodeMutation.RISK -> "已上调风险，重启后须重新核对。"
            }
            notice = if (checked) result + audit
                else "管理面已回应，但当前状态未核实或已再次改变，请刷新核对。$audit"
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (active) notice = uncertain
        } finally { busy = false }
    }
}
