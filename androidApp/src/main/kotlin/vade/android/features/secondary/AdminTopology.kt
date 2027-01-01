package vade.android.features.secondary

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.*
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.android.integration.VadeConnection
import vade.ui.admin.AdminNode
import vade.ui.admin.NodeReview
import vade.ui.admin.NodeDirectory
import vade.ui.admin.parseNodeDirectory

internal fun parseAdminNodes(response: JsonObject): List<AdminNode> =
    parseNodeDirectory(response) ?: throw UserIssue("无法核验节点列表，请刷新后重试。", retry = true)

/** CurrentAdmin's exact API owner plus its pinned client. Never query the paired chat route. */
@Composable
internal fun AdminTopology(connection: VadeConnection, go: (Destination) -> Unit) {
    val owner = connection.admin
    val client = connection.adminClient
    val state = connection.adminState
    val access = owner?.nodeAccess
    key(owner, client) {
        var open by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        Panel {
            Section("节点拓扑")
            if (owner == null || client == null || access == null) {
                Hint(when {
                    state.busy -> "正在核验管理登录。"
                    state.indexUnreadable || state.canRetry -> state.message
                    else -> "需要有效的管理登录才能查看节点。"
                })
                if (!state.busy) VadeLiquidTextButton("管理登录", onClick = { go(Destination.Bind) })
            } else {
                val model = remember(access) {
                    NodeDirectory(access) {
                        connection.admin === owner && connection.adminClient === client &&
                            connection.adminOwner.state.value.client === client
                    }
                }
                DisposableEffect(model) { onDispose { model.dispose() } }
                Hint("在线状态与管理开关相互独立。")
                if (open) {
                    LaunchedEffect(model) { model.watch() }
                    Hint(if (model.live) "正在实时同步节点状态。" else "可手动刷新节点状态。")
                }
                VadeLiquidTextButton(if (open) "收起节点" else "查看节点",
                    enabled = !model.busy, selected = open, onClick = {
                        open = !open
                        model.cancel()
                        if (open) scope.launch { model.refresh() }
                    })
                if (open) {
                    model.notice?.let { Hint(it) }
                    if (model.busy) Hint("正在核验节点状态…")
                    else if (model.question != null) {
                        model.preview?.let { Hint(it.summary) }
                        model.question.orEmpty().lines().chunked(8).forEach { Hint(it.joinToString("\n")) }
                        val label = if (model.chosen?.permanent == true) "确认吊销全部已列绑定" else "确认变更"
                        Actions {
                            VadeLiquidTextButton(label, onClick = { scope.launch { model.confirm() } })
                            VadeLiquidTextButton("取消", onClick = { model.cancel() })
                        }
                    } else if (model.preview != null) {
                        model.preview?.let { TopologyReview(model, it) }
                    } else if (model.hasSnapshot) {
                        TopologyRows(model.rows, model.requiresPreview, { node ->
                            scope.launch { model.review(node) }
                        }) { scope.launch { model.refresh() } }
                    } else VadeLiquidTextButton("刷新节点", onClick = { scope.launch { model.refresh() } })
                }
            }
        }
    }
}

@Composable
private fun TopologyReview(model: NodeDirectory, preview: NodeReview) {
    var page by remember(preview) { mutableIntStateOf(0) }
    Hint(preview.id)
    Hint(preview.summary)
    Hint(preview.mode)
    VadeLiquidTextButton("返回节点列表", onClick = { model.cancel() })
    for (control in preview.controls)
        VadeLiquidTextButton(control.label, onClick = { model.choose(control) })
    val first = page * 4
    if (preview.tools.isNotEmpty()) Hint("工具风险 · 第 ${first + 1}–${minOf(first + 4, preview.tools.size)} 个")
    for (tool in preview.tools.drop(first).take(4)) {
        Hint(tool.description)
        Actions {
            for (action in preview.actionsFor(tool))
                VadeLiquidTextButton(action.label, onClick = { model.choose(action) })
        }
    }
    Actions {
        if (page > 0) VadeLiquidTextButton("上一组工具", onClick = { page-- })
        if (first + 4 < preview.tools.size) VadeLiquidTextButton("下一组工具", onClick = { page++ })
    }
}

@Composable
private fun TopologyRows(nodes: List<AdminNode>, review: Boolean, propose: (AdminNode) -> Unit, refresh: () -> Unit) {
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
                Hint(node.management)
                node.enabled?.let { enabled ->
                    val label = if (review) "查看影响与管理操作"
                        else if (enabled) "停用此节点…" else "允许此节点重连…"
                    VadeLiquidTextButton(label, onClick = { propose(node) })
                }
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
