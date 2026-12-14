package vade.android.features.secondary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.components.VadeAction
import vade.ui.icon.VadeIcons
import vade.android.integration.VadeConnection
import vade.ui.admin.*
import vade.ui.protocol.*

@Composable internal fun CapabilityHome(connection: VadeConnection, inbox: SecondaryInbox, go: (Destination) -> Unit) {
    NavGroup("内核", go,
        Link(Destination.Modules, VadeIcons.Grid, "连接状态与模块页面"),
        Link(Destination.Models, VadeIcons.Model, "发现模型、查看能力与切换会话模型"))
    val proposals = Link(Destination.Proposals, VadeIcons.Pending,
        if (inbox.proposalCount > 0) "新提案待查看" else "核对版本差异并处理提案", count = inbox.proposalCount)
    NavGroup("知识与技能", go, if (inbox.proposalCount > 0) proposals else null,
        skillLink, if (inbox.proposalCount == 0) proposals else null, memoryLink)
    val bound = connection.adminClient?.hasToken == true
    if (!bound || !connection.connected) {
        NavGroup("访问权限", go,
            if (!connection.connected) Link(Destination.Pair, VadeIcons.Activity, "配对后可读取模型与模块。") else null,
            if (!bound) Link(Destination.Bind, VadeIcons.Pending, "技能与记忆使用独立的管理凭据。") else null)
    }
}

private data class Directory(val models: List<ModelEntry>, val defaultId: String?, val source: String)

internal fun ModelEntry.capabilityText(): String = listOfNotNull(
    contextWindow?.let { "上下文 $it" },
    inputModalities?.takeIf { it.isNotEmpty() }?.joinToString(" / "),
    supportsTools?.let { if (it) "支持工具" else "不支持工具" },
    maxImagesPerTurn?.let { "每轮 $it 张图" },
    maxImageBytes?.let { "单图 $it B" },
    maxImagePx?.let { "单图 $it px" },
).joinToString(" · ")

internal enum class ModelFilter(val label: String) {
    All("全部"), Vision("图像"), Tools("支持工具"), Available("可用");
    fun matches(model: ModelEntry) = when (this) {
        All -> true
        Vision -> model.inputModalities?.any { it.equals("image", ignoreCase = true) } == true
        Tools -> model.supportsTools == true
        Available -> model.available == true
    }
}

internal fun modelSourceLabel(source: ModelSource): String = when (source) {
    ModelSource.SESSION -> "会话单独设置"
    ModelSource.GLOBAL -> "跟随全局默认"
    ModelSource.PRIORITY -> "按优先级选择"
    ModelSource.NONE -> "暂无可用模型"
    ModelSource.UNKNOWN -> "内核未说明来源"
}

@Composable internal fun Models(client: VadeClient, sessionId: String?, go: (Destination) -> Unit) {
    val op = rememberMutation()
    var discover by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<ModelEntry?>(null) }
    var reset by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    Feedback(op)
    var filter by remember { mutableStateOf(ModelFilter.All) }
    var sessionReady by remember(sessionId, revision, op.revision) { mutableStateOf(false) }
    NavGroup(null, go, Link(Destination.GlobalModel, VadeIcons.Model, "使用独立的管理权限修改"))
    if (sessionId == null) Hint("打开一个会话后可以为它选择模型。")
    else Remote(op.revision to revision, fetch = { client.sessionModelGet(SessionModelGetParams(sessionId)) }) { model ->
        Panel {
            SideEffect { sessionReady = true }
            Hint("当前会话 · " + modelSourceLabel(model.sourceEnum))
            Section(model.effective?.id ?: model.modelId ?: model.globalDefault ?: "未解析")
            if (model.resolved == false) Hint("内核无法解析当前模型。")
            if (model.modelId != null && !op.readOnly) VadeLiquidTextButton(text = "恢复默认",
                enabled = !op.working, onClick = { reset = true })
        }
    }
    Segments(listOf(false to "已配置", true to "发现模型"), discover) { discover = it; search = "" }
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
        TextField(search, { search = it }, label = "搜索模型或提供方",
            modifier = Modifier.weight(1f).editorSurface(),
            colors = editorColors(),
            cursorBrush = SolidColor(VadeDesign.colors.accent), singleLine = true)
        VadeAction(VadeIcons.Refresh, "刷新模型", enabled = !op.working) { revision++ }
    }
    FilterStrip {
        ModelFilter.entries.forEach { option -> Choice(option.label, filter == option) { filter = option } }
    }
    Remote(discover to revision, fetch = {
        if (discover) try {
            client.modelDiscover()
        } catch (e: VadeException) {
            if (e.code == "UNAVAILABLE") throw UserIssue("当前无法发现上游模型。可返回已配置列表，或稍后刷新。", true)
            throw e
        }.let {
            Directory(it.models, null, listOfNotNull(if (it.cached) "上游缓存" else "上游发现", it.discoveredAt, "仅供查看").joinToString(" · "))
        } else try {
            client.modelList(ModelListParams())
        } catch (e: VadeException) {
            if (e.isMethodMissing() || e.code == "UNSUPPORTED")
                throw UserIssue("此内核未开放模型列表，当前只读。请由管理员在内核配置。")
            throw e
        }.let {
            if (it.notModified) throw UserIssue("内核未返回完整的模型列表。", true)
            Directory(it.models ?: throw UserIssue("模型列表格式无效。", true), it.default?.modelId,
                it.default?.let { d -> "内核默认 · " + modelSourceLabel(d.sourceEnum) + (d.modelId?.let { name -> " · $name" } ?: "") } ?: "内核未提供默认模型")
        }
    }) { directory ->
        val query = search.trim()
        val matches = directory.models.filter {
            filter.matches(it) && (it.id.contains(query, true) || it.displayName.orEmpty().contains(query, true) || it.provider.orEmpty().contains(query, true))
        }
        val pageSize = 20
        var shown by remember(query, directory, filter) { mutableIntStateOf(pageSize) }
        Hint(directory.source)
        if (matches.isEmpty()) EmptyState(if (query.isBlank()) "没有可显示的模型" else "找不到匹配的模型")
        matches.take(shown).forEach { model ->
            Panel {
                Section((model.displayName?.takeIf(String::isNotBlank) ?: model.id) + if (model.id == directory.defaultId) " · 默认" else "")
                Hint(listOfNotNull(model.provider, model.id.takeIf { model.displayName?.isNotBlank() == true && model.displayName != it }).joinToString(" · "))
                Hint(model.capabilityText())
                if (model.available == false) Hint("当前不可用")
                else if (sessionId != null && sessionReady && !op.readOnly && !discover && validModelId(model.id))
                    VadeLiquidButton(enabled = !op.working, onClick = { selected = model }) { Text("用于本会话") }
            }
        }
        if (shown < matches.size) VadeLiquidButton(onClick = { shown += pageSize }) { Text("显示更多 · 还剩 ${matches.size - shown} 个", color = VadeDesign.colors.textPrimary) }
    }
    if (sessionId != null && reset) Confirm("恢复默认模型？", "仅清除此会话的模型设置，之后跟随内核默认值。", "恢复", { reset = false }) {
        reset = false
        op.run {
            val result = client.sessionModelSet(SessionModelSetParams(sessionId, Optional.Null))
            if (result.modelId != null) throw UserIssue("内核未确认恢复默认值，请刷新后核对。")
            "已恢复跟随默认值"
        }
    }
    if (sessionId != null) selected?.let { model ->
        Confirm("更改会话模型？", model.id, "使用", { selected = null }) {
            selected = null
            op.run {
                val result = client.sessionModelSet(SessionModelSetParams(sessionId, Optional.of(model.id)))
                if (result.modelId != model.id) throw UserIssue("返回的模型与选择不一致，请刷新后核对。")
                if (result.effectiveAt == "next_turn") "下一轮将使用 ${model.id}" else "内核已接受模型设置"
            }
        }
    }
}

private data class Change(val label: String, val detail: String, val submit: suspend () -> String)

@Composable private fun ConfirmChange(change: Change?, op: Mutation, clear: () -> Unit) {
    if (change != null) Confirm(change.label + "？", change.detail, change.label, clear) {
        clear()
        op.run(change.submit)
    }
}

private fun AdminAck.checked() {
    if (!ok) throw UserIssue("管理面未确认变更，请刷新核对。")
}

internal fun skillStatus(status: String) = when (status) {
    "active" -> "已启用"
    "pending" -> "待审核"
    "disabled" -> "已停用"
    "stale" -> "待更新"
    "unavailable" -> "不可用"
    else -> "状态未知"
}

@Composable internal fun Skills(admin: AdminApi, pendingOnly: Boolean, inbox: SecondaryInbox, go: (Destination) -> Unit) {
    val op = rememberMutation()
    var selected by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf(false) }
    var previewDenied by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(SkillFilter.All) }
    var refresh by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<Change?>(null) }
    val revision = Triple(refresh, op.revision, inbox.proposalRevision)
    val writable = admin.writable && !op.readOnly && !previewDenied
    if (preview) {
        BackHandler { preview = false }
        SkillPreviewPage(admin, go, onDenied = { previewDenied = true }, onBack = { preview = false })
        return
    }
    BackHandler(selected != null) { selected = null }
    Feedback(op, go)
    if (!writable) Hint("当前会话仅可查看。")
    val name = selected
    Actions {
        if (name != null) VadeLiquidButton(onClick = { selected = null }) { Text("返回技能列表", color = VadeDesign.colors.textPrimary) }
        VadeLiquidButton(onClick = { refresh++ }) { Text("刷新", color = VadeDesign.colors.textPrimary) }
    }
    if (name == null) {
        if (!pendingOnly) FilterStrip {
            for (choice in SkillFilter.entries) Choice(choice.label, filter == choice) { filter = choice }
        }
        TextField(search, { search = it }, label = "搜索技能", singleLine = true, modifier = Modifier.fillMaxWidth().editorSurface(),
            colors = editorColors(),
            cursorBrush = SolidColor(VadeDesign.colors.accent))
        Remote(revision, go, { admin.listSkills().valueOrThrow().items }) { skills ->
            if (pendingOnly) LaunchedEffect(revision) { inbox.readProposals() }
            if (!pendingOnly && writable) {
                VadeLiquidButton(enabled = !op.working, onClick = { preview = true }) { Text("预检技能") }
            }
            val matches = remember(skills, pendingOnly, filter, search) {
                val activeFilter = if (pendingOnly) SkillFilter.Pending else filter
                skills.filter { activeFilter.matches(it, search) }.sortedByDescending { it.status == "pending" }
            }
            if (matches.isEmpty()) EmptyState(when {
                search.isNotBlank() -> "没有匹配的技能"
                pendingOnly -> "暂无待审提案"
                filter != SkillFilter.All -> "该状态下暂无技能"
                else -> "暂无技能"
            })
            var visible by remember(search, pendingOnly, filter) { mutableIntStateOf(20) }
            matches.take(visible).forEach { skill ->
                Entry(skill.name + " · r" + skill.revision,
                    skill.catalogCaption()) { selected = skill.name }
            }
            if (visible < matches.size) VadeLiquidButton(onClick = { visible += 20 }) { Text("显示更多技能", color = VadeDesign.colors.textPrimary) }
        }
    } else Remote(name to revision, go, { admin.getSkill(name).valueOrThrow() }) { skill ->
        Panel {
            Section(skill.name)
            Hint("r${skill.revision} · ${skillStatus(skill.status)} · ${skillOrigin(skill.origin)} · 失败 ${skill.fail_count} 次")
            if (!skill.available) Hint(skill.unavailable_reason.ifBlank { "当前环境不可用" })
            if (skill.description.isNotBlank()) Text(skill.description)
            skill.derived_from?.let { Hint("派生自：$it") }
            skill.hardware?.let { Hint("硬件要求：$it") }
            if (skill.when_to_use.isNotBlank()) { Section("适用场景"); Text(skill.when_to_use) }
            if (skill.triggers.isNotEmpty()) Hint("触发词：" + skill.triggers.joinToString())
            if (skill.requires_tools.isNotEmpty()) Hint("所需工具：" + skill.requires_tools.joinToString())
            if (skill.body.isNotBlank()) {
                var expanded by remember(skill.name, skill.revision) { mutableStateOf(!pendingOnly) }
                VadeLiquidTextButton(selected = expanded, text = if (expanded) "收起技能正文" else "展开技能正文",
                    onClick = { expanded = !expanded })
                if (expanded) SelectionContainer { Text(skill.body) }
            }
            if (writable && skill.status in setOf("active", "disabled")) {
                val enable = skill.status == "disabled"
                val label = if (enable) "启用" else "停用"
                VadeLiquidButton(enabled = !op.working, onClick = {
                    pending = Change(label, name) {
                        val next = admin.setSkillStatus(name, if (enable) "active" else "disabled").valueOrThrow()
                        "$name · ${skillStatus(next.status)}"
                    }
                }) { Text(label) }
            }
        }
        skill.pending_revision?.let { rev ->
            Panel {
                Section("提案 · r$rev")
                val diff = skill.pending_diff.orEmpty()
                if (diff.isBlank()) Hint("管理面未返回变更，无法批准。") else SelectionContainer { Text(diff) }
                if (writable) {
                    var reason by remember(name, rev) { mutableStateOf("") }
                    TextField(reason, { reason = it.take(300) }, label = "驳回原因", modifier = Modifier.fillMaxWidth().editorSurface(),
                        colors = editorColors(),
                        cursorBrush = SolidColor(VadeDesign.colors.accent))
                    Actions {
                        VadeLiquidButton(primary = true, enabled = !op.working && diff.isNotBlank(), onClick = {
                            pending = Change("批准提案", "$name · r$rev\n$diff") {
                                admin.approveSkill(name, rev).valueOrThrow()
                                inbox.resolveProposal(name)
                                selected = null
                                "已批准 $name · r$rev"
                            }
                        }) { Text("批准", color = VadeDesign.colors.onAccent) }
                        VadeLiquidButton(enabled = !op.working && reason.isNotBlank(), onClick = {
                            val note = reason.trim()
                            pending = Change("驳回提案", "$name · r$rev\n$note") {
                                admin.rejectSkill(name, rev, note).valueOrThrow().checked()
                                inbox.resolveProposal(name)
                                selected = null
                                "已驳回 $name · r$rev"
                            }
                        }) { Text("驳回") }
                    }
                }
            }
        }
        Section("版本历史")
        if (skill.history.isEmpty()) Hint("暂无历史版本，无法回滚。")
        skill.history.forEach { entry ->
            Panel {
                Text("r${entry.revision} · ${entry.bytes} B")
                if (writable && entry.revision != skill.revision) VadeLiquidTextButton(text = "回滚至此版本",
                    enabled = !op.working, onClick = {
                    pending = Change("回滚版本", "$name · r${skill.revision} → r${entry.revision}") {
                        val next = admin.rollbackSkill(name, entry.revision).valueOrThrow()
                        "当前版本 r${next.revision}"
                    }
                })
            }
        }
    }
    ConfirmChange(pending, op) { pending = null }
}

// Memory module's staging_promote reads only the staging table, not active session rows.
internal fun mayPromote(status: String): Boolean = status == "staging"

private val memoryLayers = listOf(null to "全部", "global" to "全局", "session" to "会话")
private val memoryStates = listOf(null to "所有状态", "staging" to "暂存", "active" to "生效",
    "archived" to "归档", "superseded" to "已替代")

@Composable internal fun Memories(admin: AdminApi, go: (Destination) -> Unit) {
    var query by remember { mutableStateOf(MemoryQuery(limit = 25)) }
    var search by remember { mutableStateOf("") }
    var namespace by remember { mutableStateOf("") }
    var filters by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Change?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val op = rememberMutation()
    val cursors = remember { mutableStateListOf<String>() }
    fun reset(next: MemoryQuery) {
        cursors.clear()
        query = next.copy(cursor = null)
        selected = null
        refresh++
    }
    Feedback(op, go)
    if (!admin.writable || op.readOnly) Hint("当前会话仅可查看。")
    fun applyFilters(next: MemoryQuery) = reset(next.copy(
        q = search.trim().ifBlank { null }, namespace = namespace.trim().ifBlank { null }))
    BackHandler(selected != null && !op.working) { selected = null }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(search, { search = it }, label = "搜索记忆", singleLine = true,
                enabled = !op.working, modifier = Modifier.weight(1f).editorSurface(),
                colors = editorColors(),
                cursorBrush = SolidColor(VadeDesign.colors.accent),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { applyFilters(query) }))
            VadeAction(VadeIcons.Search, "查询记忆", enabled = !op.working) { applyFilters(query) }
        }
        Segments(memoryLayers, query.layer) { if (!op.working) applyFilters(query.copy(layer = it)) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            VadeLiquidTextButton(selected = filters, text = if (filters) "收起筛选" else "更多筛选",
                enabled = !op.working, onClick = { filters = !filters })
            Spacer(Modifier.weight(1f))
            VadeLiquidButton(enabled = !op.working, onClick = {
                search = ""; namespace = ""; filters = false; reset(MemoryQuery(limit = 25))
            }) { Text("重置", color = VadeDesign.colors.textPrimary) }
        }
        if (filters) {
            TextField(namespace, { namespace = it }, label = "命名空间（可选）",
                singleLine = true, enabled = !op.working, modifier = Modifier.fillMaxWidth().editorSurface(),
                colors = editorColors(),
                cursorBrush = SolidColor(VadeDesign.colors.accent))
            FilterStrip {
                for ((value, label) in memoryStates)
                    Choice(label, query.status == value) { if (!op.working) applyFilters(query.copy(status = value)) }
            }
            VadeLiquidButton(primary = true, enabled = !op.working, onClick = { applyFilters(query); filters = false }) { Text("应用筛选", color = VadeDesign.colors.onAccent) }
        }
    }
    Hint(listOfNotNull("第 ${cursors.size + 1} 页", query.q?.let { "关键词：$it" }, query.namespace,
        memoryStates.find { it.first == query.status }?.second).joinToString(" · "))
    Remote(Triple(query, op.revision, refresh), go, { admin.listMemory(query).valueOrThrow() }) { page ->
        if (page.items.isEmpty()) EmptyState("没有匹配的记忆", "可更改搜索词或重置筛选条件。")
        page.items.forEach { item ->
            val id = item.id
            key(id) {
                Panel {
                    val layer = memoryLayers.find { it.first == item.layer }?.second ?: item.layer
                    val status = memoryStates.find { it.first == item.status }?.second ?: item.status
                    Hint(listOf(layer, item.namespace, status).filter { it.isNotBlank() }.joinToString(" · "))
                    Text(item.text, maxLines = if (selected == id) Int.MAX_VALUE else 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    if (item.tags.isNotEmpty()) Hint(item.tags.joinToString(" · "))
                    VadeLiquidTextButton(selected = selected == id, text = if (selected == id) "收起" else "详情",
                        onClick = { selected = if (selected == id) null else id })
                    if (selected == id) {
                        Hint("$id · 已命中 ${item.hit_count} 次")
                        item.session_id?.let { Hint("会话 $it") }
                        item.turn_id?.let { Hint("回合 $it") }
                        if (item.supersedes.isNotEmpty()) Hint("替代：" + item.supersedes.joinToString())
                        if (admin.writable && !op.readOnly) {
                            var reason by remember { mutableStateOf("") }
                            val archive = item.status == "active"
                            if (archive) TextField(reason, { reason = it.take(300) }, label = "归档原因（必填）",
                                enabled = !op.working, modifier = Modifier.fillMaxWidth().editorSurface(),
                                colors = editorColors(),
                                cursorBrush = SolidColor(VadeDesign.colors.accent))
                            Actions {
                                if (mayPromote(item.status)) VadeLiquidTextButton(text = "提升",
                                    enabled = !op.working, onClick = {
                                    pending = Change("提升记忆", item.text) {
                                        admin.promoteMemory(id).valueOrThrow().checked()
                                        "已提升记忆"
                                    }
                                })
                                if (archive) VadeLiquidTextButton(text = "归档",
                                    enabled = !op.working && reason.isNotBlank(), onClick = {
                                    val note = reason.trim()
                                    pending = Change("归档记忆", item.text + "\n" + note) {
                                        admin.archiveMemory(id, note).valueOrThrow().checked()
                                        "已归档记忆"
                                    }
                                })
                                if (item.status == "archived") VadeLiquidTextButton(text = "恢复",
                                    enabled = !op.working, onClick = {
                                    pending = Change("恢复记忆", item.text) {
                                        admin.restoreMemory(id).valueOrThrow().checked()
                                        "已恢复记忆"
                                    }
                                })
                            }
                        }
                    }
                }
            }
        }
        Actions {
            if (cursors.isNotEmpty()) VadeLiquidButton(onClick = {
                cursors.removeAt(cursors.lastIndex)
                query = query.copy(cursor = cursors.lastOrNull())
                selected = null
            }) { Text("上一页", color = VadeDesign.colors.textPrimary) }
            page.next_cursor?.takeIf { it.isNotBlank() && it !in cursors }?.let { cursor ->
                VadeLiquidButton(onClick = { cursors.add(cursor); query = query.copy(cursor = cursor); selected = null }) { Text("下一页", color = VadeDesign.colors.textPrimary) }
            }
        }
    }
    ConfirmChange(pending, op) { pending = null }
}

