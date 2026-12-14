package vade.android.features.secondary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.util.UUID
import kotlinx.coroutines.delay
import vade.android.design.glass.VadeSwitchRow
import vade.android.design.tokens.VadeDesign
import vade.android.design.glass.VadeLiquidButton
import vade.ui.module.*
import vade.ui.protocol.*

private data class Route(val moduleId: String, val instanceId: String, val pageId: String)
private data class Request(val description: String, val invoke: suspend () -> String)
private data class Offered(val params: ToolCallParams, val approval: ApprovalOffer)

internal fun approvalMatches(params: ToolCallParams, offer: ApprovalOffer, now: Long): Boolean =
    params.callId?.isNotBlank() == true && params.approvalId == offer.requestId && offer.requestId.isNotBlank() &&
        params.tool == offer.tool && params.args == offer.args && (offer.expiresAt?.let { it > now } == true)

internal fun UiModulePage.supported() = version in 1..ModulePageParser.SUPPORTED_PAGE_VERSION

@Composable internal fun Modules(client: VadeClient, sessionId: String?, inbox: SecondaryInbox,
                                onOpenSession: ((String) -> Unit)?, go: (Destination) -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    val routes = remember { mutableStateListOf<Route>() }
    val route = routes.lastOrNull()
    val back: () -> Unit = { if (routes.isNotEmpty()) routes.removeAt(routes.lastIndex) }
    BackHandler(routes.isNotEmpty(), back)
    Actions {
        if (route != null) VadeLiquidButton(onClick = back) { Text(if (routes.size > 1) "上一页" else "模块列表", color = VadeDesign.colors.textPrimary) }
        VadeLiquidButton(onClick = { refresh++ }) { Text("刷新", color = VadeDesign.colors.textPrimary) }
    }
    Remote(inbox.moduleRevision to refresh, fetch = { client.uiModules() }) { manifest ->
        val modules = manifest.modules
        if (route == null) {
            Hint("在线 ${modules.count { it.online }} / ${modules.size} · 清单版本 ${manifest.revision}")
            if (modules.isEmpty()) EmptyState("没有已注册的模块")
            modules.forEach { module ->
                Panel {
                    Section(module.displayName ?: module.moduleId)
                    Hint(listOfNotNull(if (module.online) "在线" else "离线", module.version, module.instanceId).joinToString(" · "))
                    if (!module.online) Hint("模块离线，页面暂不可用。")
                    module.pages.filterNot { it.supported() }.forEach { page ->
                        Hint("「${page.title.ifBlank { page.id }}」需要页面版本 ${page.version}，当前客户端不支持。")
                    }
                    module.pages.filter { it.supported() }.forEach { page ->
                        VadeLiquidButton(enabled = module.online, onClick = {
                            routes.add(Route(module.moduleId, module.instanceId, page.id))
                        }) { Text(page.title.ifBlank { page.id }) }
                    }
                }
            }
        } else {
            val module = modules.find { it.moduleId == route.moduleId && it.instanceId == route.instanceId }
            val page = module?.pages?.find { it.id == route.pageId }
            if (module == null || !module.online || page == null) Hint("模块离线或已撤回此页面。")
            else if (!page.supported()) Hint("此页面已更新到不支持的版本。")
            else key(route, page.version) {
                Hint((listOf(module.displayName ?: module.moduleId) + routes.dropLast(1).map { crumb ->
                    module.pages.find { it.id == crumb.pageId }?.title ?: crumb.pageId
                }).joinToString(" / "))
                Section(page.title)
                if (page.requires.isNotEmpty()) Hint("所需能力：" + page.requires.joinToString())
                if (sessionId == null) Hint("请先打开会话，才能提交消息。")
                val source = remember(client) { RealModulePageSource(client) }
                val ids = module.pages.map { it.id }.toSet()
                Remote(route, fetch = { source.fetchPage(module.moduleId, module.instanceId, page.id, ids).root }) { root ->
                    ModuleBody(client, sessionId, module, page, source, root) { target ->
                        when (target) {
                            is NavigateTarget.ModulePage -> when {
                                target.pageId !in ids -> "未声明此页面。"
                                module.pages.none { it.id == target.pageId && it.supported() } -> "此页面版本不受支持。"
                                routes.size >= 3 -> "已到页面嵌套上限，请先返回。"
                                else -> { routes.add(route.copy(pageId = target.pageId)); null }
                            }
                            is NavigateTarget.Session -> {
                                val id = target.sessionId ?: sessionId
                                if (id == null || onOpenSession == null) "没有可打开的会话。"
                                else { onOpenSession(id); null }
                            }
                            is NavigateTarget.Settings -> {
                                go(when (target.tab) {
                                    "models" -> Destination.Models
                                    "devices" -> Destination.Devices
                                    "about" -> Destination.About
                                    else -> Destination.Settings
                                })
                                null
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun toolResult(result: ToolCallResult): String = when (result.statusEnum) {
    ToolCallStatus.OK -> result.result?.toString() ?: "调用已完成"
    ToolCallStatus.DENIED -> throw UserIssue("调用被拒绝。")
    ToolCallStatus.FAILED -> throw UserIssue("工具调用失败。")
    else -> throw UserIssue("未收到可确认的结果，请核对模块状态。")
}

@Composable private fun ModuleBody(client: VadeClient, sessionId: String?, module: UiModuleEntry,
                                   page: UiModulePage, source: RealModulePageSource,
                                   root: PageNode, navigate: (NavigateTarget) -> String?) {
    val op = rememberMutation()
    val inputs = remember { mutableStateMapOf<String, String>() }
    var confirmation by remember { mutableStateOf<Request?>(null) }
    var offered by remember { mutableStateOf<Offered?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf<kotlinx.serialization.json.JsonObject?>(null) }
    var error by remember { mutableStateOf<UserIssue?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val dynamic = remember(root) { referencesPageState(root) }
    LaunchedEffect(dynamic, attempt, op.revision) {
        if (dynamic) while (true) {
            try {
                state = source.fetchState(module.moduleId, module.instanceId, page.id)
                error = null
            } catch (e: Exception) {
                error = issue(e)
                break
            }
            if (page.refreshS <= 0) break
            delay(page.refreshS.coerceAtLeast(5) * 1000L)
        }
    }
    Feedback(op)
    note?.let { Hint(it) }
    error?.let { problem ->
        FailureMessage(problem) { attempt++ }
        if (state == null) return
        Hint("未能刷新，以下为上次读取的内容。更新成功前无法操作。")
    }
    if (dynamic && state == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val env = PageEnv(state, module.online, module.version, inputs.toMap(), sessionId != null)
    val report = PageResolveReport()
    val resolved = ModulePageResolver.resolve(root, env, report)
    report.notices.forEach { Hint(it) }
    if (resolved == null) Hint("当前没有可显示的内容。")
    else Render(resolved, env, op.working || error != null, { id, text -> inputs[id] = text }) { action ->
        note = null
        when (action) {
            is PageAction.Navigate -> note = navigate(action.target)
            is PageAction.UiSubmit -> {
                val parts = ModulePageResolver.resolveSubmitTexts(action.parts, env, report)
                if (sessionId == null || parts.size !in 1..20 || parts.any { it.isBlank() } || report.notices.isNotEmpty())
                    note = "需要有效会话和完整内容。"
                else {
                    val params = SubmitParams(sessionId, UUID.randomUUID().toString(), parts.map { ContentPart.TextPart(it) })
                    confirmation = Request("发送至会话 $sessionId\n" + parts.joinToString("\n")) {
                        val result = client.uiSubmit(params)
                        "已提交 · ${result.turnId}"
                    }
                }
            }
            is PageAction.ToolCall -> {
                val args = ModulePageResolver.resolveArgs(action.args, env, report)
                if (args == null || report.notices.isNotEmpty()) note = "无法解析调用参数。"
                else {
                    val params = ToolCallParams(module.moduleId, module.instanceId, page.id, action.tool,
                        args, UUID.randomUUID().toString(), sessionId)
                    confirmation = Request(listOfNotNull("工具：${action.tool}", args.toString(), action.confirmText).joinToString("\n")) {
                        val result = client.uiToolCall(params)
                        if (result.statusEnum == ToolCallStatus.APPROVAL_REQUIRED) {
                            val offer = result.approval ?: throw UserIssue("审批信息不完整。")
                            val next = params.copy(callId = result.callId, approvalId = offer.requestId)
                            if (!approvalMatches(next, offer, System.currentTimeMillis())) throw UserIssue("审批已过期或参数不匹配。")
                            offered = Offered(next, offer)
                            "内核要求单独授权。"
                        } else toolResult(result)
                    }
                }
            }
        }
    }
    if (error != null) {
        LaunchedEffect(error) { confirmation = null; offered = null }
        return
    }
    confirmation?.let { request ->
        Confirm("确认模块请求", request.description, "提交", { confirmation = null }) {
            confirmation = null
            op.run(request.invoke)
        }
    }
    offered?.let { (params, offer) ->
        Confirm("批准本次工具调用？", listOfNotNull(params.tool, params.args.toString(), offer.risk).joinToString("\n"),
            "仅批准这一次", { offered = null; note = "未授权，已取消本次调用。" }) {
            offered = null
            op.run {
                if (!approvalMatches(params, offer, System.currentTimeMillis())) throw UserIssue("审批已过期。")
                toolResult(client.uiToolCall(params))
            }
        }
    }
}

@Composable private fun Render(node: ResolvedNode, env: PageEnv, busy: Boolean,
                               input: (String, String) -> Unit, perform: (PageAction) -> Unit) {
    fun enabled(action: PageAction?) = action != null && !busy && ModulePageResolver.actionEnabled(action, env)
    @Composable fun Link(action: PageAction?, title: String = "打开") {
        if (action != null) VadeLiquidButton(enabled = enabled(action), onClick = { perform(action) }) { Text(title, color = VadeDesign.colors.textPrimary) }
    }
    when (node) {
        is ResolvedNode.Column -> Column(verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
            node.children.forEach { Render(it, env, busy, input, perform) }
        }
        is ResolvedNode.Row -> Row(horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
            node.children.forEach { child -> Column(Modifier.weight(1f)) { Render(child, env, busy, input, perform) } }
        }
        is ResolvedNode.Tabs -> {
            var selected by remember(node.tabs.map { it.title }) { mutableIntStateOf(node.selectedIndex) }
            Segments(node.tabs.mapIndexed { i, tab -> i to tab.title }, selected) { selected = it }
            node.tabs.getOrNull(selected)?.let { key(selected) { Render(it.child, env, busy, input, perform) } }
        }
        is ResolvedNode.ListBlock -> {
            if (node.rows.isEmpty()) Hint(node.emptyText)
            node.rows.forEach { Render(it, env, busy, input, perform) }
            if (node.shown < node.total) Hint("已显示 ${node.shown} / ${node.total}")
        }
        is ResolvedNode.TextLeaf -> Text(node.text, maxLines = node.maxLines.takeIf { it > 0 } ?: Int.MAX_VALUE)
        is ResolvedNode.Component -> when (val part = node.payload) {
            is ResolvedComponent.Button -> VadeLiquidButton(primary = true, enabled = part.enabled && enabled(part.action),
                onClick = { part.action?.let(perform) }) { Text(part.text, color = VadeDesign.colors.onAccent) }
            is ResolvedComponent.TextField -> Column(verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4)) {
                TextField(
                    part.value, { value -> part.inputId?.let { input(it, value.take(part.maxLength)) } },
                    label = part.label?.takeIf { it.isNotBlank() } ?: part.placeholder.orEmpty(),
                    useLabelAsPlaceholder = part.label.isNullOrBlank(),
                    singleLine = !part.multiline, enabled = !busy && part.enabled && part.inputId != null,
                    modifier = Modifier.fillMaxWidth().editorSurface(), colors = editorColors(),
                    cursorBrush = SolidColor(VadeDesign.colors.accent),
                )
                if (!part.label.isNullOrBlank() && part.value.isBlank()) part.placeholder?.let { Hint(it) }
            }
            is ResolvedComponent.Card -> Panel {
                part.title?.let { Section(it) }
                part.subtitle?.let { Hint(it) }
                part.children.forEach { Render(it, env, busy, input, perform) }
                Link(part.action)
            }
            is ResolvedComponent.ListItem -> Panel {
                Text(part.title)
                part.subtitle?.let { Hint(it) }
                part.trailingText?.let { Hint(it) }
                Link(part.action)
            }
            is ResolvedComponent.Switch -> VadeSwitchRow(
                checked = part.checked, enabled = part.enabled && enabled(part.action),
                onCheckedChange = { part.action?.let(perform) },
            ) { Text(part.label.orEmpty()) }
            is ResolvedComponent.ToolCallCard -> Panel {
                Section(part.tool)
                Hint(part.state.toString())
                Text(part.argsPreview)
                part.resultSummary?.let { Text(it) }
                Link(part.action, "查看调用")
            }
            is ResolvedComponent.AttachmentChip -> Panel {
                Text(part.name)
                Hint("${part.mime} · ${part.state}")
                Link(part.action)
            }
        }
    }
}

