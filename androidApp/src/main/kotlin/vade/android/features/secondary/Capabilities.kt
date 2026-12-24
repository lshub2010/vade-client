package vade.android.features.secondary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.components.VadeSegments
import vade.android.design.tokens.VadeDesign
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.components.VadeAction
import vade.ui.icon.VadeIcons
import vade.android.integration.VadeConnection
import vade.ui.admin.*
import vade.ui.protocol.*

@Composable internal fun CapabilityHome(connection: VadeConnection, inbox: SecondaryInbox, go: (Destination) -> Unit) {
    val status = connectionTitle(connection.connected, connection.busy, connection.connectionState,
        connection.canRetryStored || connection.endpoint != null)
    NavGroup("内核", go,
        Link(Destination.Modules, VadeIcons.Grid, "$status · 模块页面"),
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
    val closedIds by client.closedSessions.collectAsState()
    val closed = sessionId != null && sessionId in closedIds
    if (closed) Hint("会话已结束，可查看模型，但不能再更改。")
    NavGroup(null, go, Link(Destination.GlobalModel, VadeIcons.Model, "使用独立的管理权限修改"))
    if (sessionId == null) Hint("打开一个会话后可以为它选择模型。")
    else Remote(op.revision to revision, fetch = { client.sessionModelGet(SessionModelGetParams(sessionId)) }) { model ->
        Panel {
            SideEffect { sessionReady = true }
            Hint("当前会话 · " + modelSourceLabel(model.sourceEnum))
            Section(model.effective?.id ?: model.modelId ?: model.globalDefault ?: "未解析")
            if (model.resolved == false) Hint("内核无法解析当前模型。")
            if (!closed && model.modelId != null && !op.readOnly) VadeLiquidTextButton(text = "恢复默认",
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
    VadeSegments(ModelFilter.entries.map { it.label }, filter.ordinal) {
        filter = ModelFilter.entries[it]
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
                else if (sessionId != null && sessionReady && !closed && !op.readOnly && !discover && validModelId(model.id))
                    VadeLiquidButton(enabled = !op.working, onClick = { selected = model }) { Text("用于本会话") }
            }
        }
        if (shown < matches.size) VadeLiquidButton(onClick = { shown += pageSize }) { Text("显示更多 · 还剩 ${matches.size - shown} 个", color = VadeDesign.colors.textPrimary) }
    }
    if (!closed && sessionId != null && reset) Confirm("恢复默认模型？", "仅清除此会话的模型设置，之后跟随内核默认值。", "恢复", { reset = false }) {
        reset = false
        op.run {
            val result = client.sessionModelSet(SessionModelSetParams(sessionId, Optional.Null))
            if (result.modelId != null) throw UserIssue("内核未确认恢复默认值，请刷新后核对。")
            "已恢复跟随默认值"
        }
    }
    if (!closed && sessionId != null) selected?.let { model ->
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

@Composable
private fun SkillDifference(diff: String) {
    val colors = VadeDesign.colors
    val content = remember(diff, colors) {
        buildAnnotatedString {
            diff.lineSequence().forEachIndexed { index, line ->
                if (index > 0) append('\n')
                val ink = when (skillLineKind(line)) {
                    SkillLineKind.Added -> colors.success
                    SkillLineKind.Removed -> colors.danger
                    SkillLineKind.Heading -> colors.accent
                    SkillLineKind.Context -> colors.textSecondary
                }
                withStyle(SpanStyle(color = ink)) { append(line) }
            }
        }
    }
    SelectionContainer { Text(content) }
}

@Composable internal fun Skills(
    admin: AdminApi, pendingOnly: Boolean, inbox: SecondaryInbox, go: (Destination) -> Unit, current: () -> Boolean,
) {
    val op = rememberMutation()
    fun requireOwner() {
        if (!current()) throw UserIssue("管理绑定已变化，请重新打开技能页。")
    }
    var selected by remember { mutableStateOf<String?>(null) }
    var selectedPending by remember { mutableStateOf<Int?>(null) }
    val install = admin.skillInstall
    var search by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf(false) }
    var previewDenied by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(SkillFilter.All) }
    var refresh by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<Change?>(null) }
    val revision = Triple(refresh, op.revision, inbox.proposalRevision)
    val writable = admin.writable && !op.readOnly && !previewDenied
    var zip by remember(install) { mutableStateOf(false) }
    var zipRow by remember(install) { mutableStateOf<SkillSummary?>(null) }
    val canZip = install?.nativeZipEnabled == true && writable
    if (zip && install != null && canZip) {
        val row = zipRow
        AndroidZipPage(install, row, current) { verified ->
            if (verified && row != null) inbox.resolveProposal(row.name)
            zip = false
            zipRow = null
            refresh++
        }
        return
    }
    if (preview) {
        fun returnToList() { preview = false; refresh++ }
        BackHandler { returnToList() }
        if (install == null) SkillPreviewPage(admin, go,
            onDenied = { previewDenied = true }, onBack = ::returnToList)
        else SignedSkillImport(install, current, onDenied = { previewDenied = true }, back = ::returnToList) { row ->
            selected = row.name
            selectedPending = row.revision
            returnToList()
        }
        return
    }
    BackHandler(selected != null && !op.working) { selected = null }
    Feedback(op, go)
    if (!writable) Hint("当前会话仅可查看。")
    val name = selected
    Actions {
        if (name != null) VadeLiquidButton(enabled = !op.working, onClick = { selected = null }) { Text("返回技能列表", color = VadeDesign.colors.textPrimary) }
        VadeLiquidButton(enabled = !op.working, onClick = { refresh++ }) { Text("刷新", color = VadeDesign.colors.textPrimary) }
    }
    if (name == null) {
        if (!pendingOnly) VadeSegments(SkillFilter.entries.map { it.label }, filter.ordinal) {
            filter = SkillFilter.entries[it]
        }
        TextField(search, { search = it }, label = "搜索技能", singleLine = true, modifier = Modifier.fillMaxWidth().editorSurface(),
            colors = editorColors(),
            cursorBrush = SolidColor(VadeDesign.colors.accent))
        Remote(revision, go, { admin.listSkills().valueOrThrow().items }) { skills ->
            if (pendingOnly) LaunchedEffect(revision) { inbox.readProposals() }
            if (!pendingOnly && writable) {
                VadeLiquidButton(enabled = !op.working, onClick = { preview = true }) {
                    Text(if (install != null) "导入技能" else "预检技能")
                }
                if (canZip) VadeLiquidButton(enabled = !op.working, onClick = { zipRow = null; zip = true }) {
                    Text("导入本地 ZIP")
                }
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
                    skill.catalogCaption()) {
                    selectedPending = skill.revision.takeIf { skill.status == "pending" }
                    selected = skill.name
                }
                if (canZip && possibleZipReview(skill.name, skill.revision, skill.status == "pending",
                        skill.origin, skill.description)) {
                    VadeLiquidButton(enabled = !op.working, onClick = { zipRow = skill; zip = true }) {
                        Text("若为本地 ZIP，单独复核")
                    }
                }
            }
            if (visible < matches.size) VadeLiquidButton(onClick = { visible += 20 }) { Text("显示更多技能", color = VadeDesign.colors.textPrimary) }
        }
    } else Remote(name to revision, go, { admin.getSkill(name).valueOrThrow() }) { skill ->
        if (skill.name != name || selectedPending != null && skill.pending_revision != selectedPending) {
            Hint("待审版本已变化或被处理，请从列表重新选择。")
            return@Remote
        }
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
            val missing = remember(skill) { skill.missingHeadings() }
            if (missing.isNotEmpty()) Hint("缺少章节：${missing.joinToString()}")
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
                        requireOwner()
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
                if (!skill.hasCompleteDiff) Hint("未收到完整差异，不能批准。请核对来源或驳回后重提。")
                if (diff.isNotBlank()) SkillDifference(diff)
                if (writable && rev >= 0) {
                    var reason by remember(name, rev) { mutableStateOf("") }
                    TextField(reason, { reason = it.take(300) }, label = "驳回原因", modifier = Modifier.fillMaxWidth().editorSurface(),
                        colors = editorColors(),
                        cursorBrush = SolidColor(VadeDesign.colors.accent))
                    Actions {
                        VadeLiquidButton(primary = true, enabled = !op.working && skill.hasCompleteDiff, onClick = {
                            pending = Change("批准提案", "$name · r$rev\n$diff") {
                                requireOwner()
                                val receipt = admin.approveSkill(name, rev).valueOrThrow()
                                if (receipt.name != name || receipt.revision < maxOf(1, rev) || receipt.status != "active")
                                    throw UserIssue("批准回执未确认，请刷新待审列表。")
                                inbox.resolveProposal(name)
                                selected = null
                                "已批准 $name · r$rev"
                            }
                        }) { Text("批准", color = VadeDesign.colors.onAccent) }
                        VadeLiquidButton(enabled = !op.working && reason.isNotBlank(), onClick = {
                            val note = reason.trim()
                            pending = Change("驳回提案", "$name · r$rev\n$note") {
                                requireOwner()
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
        fun reviewMaintenance(action: SkillMaintenance?) {
            if (action == null || op.working || pending != null) return
            pending = Change(action.confirmLabel, action.description +
                "\n提交前会重新读取。管理面不锁定版本，请勿同时在其他设备修改。") {
                requireOwner()
                if (selected != name) throw UserIssue("当前技能已变化，请重新选择。")
                val receipt = action.confirm()
                selected = null
                selectedPending = null
                if (!receipt.verified) throw UserIssue(receipt.message)
                receipt.message
            }
        }
        Section("版本历史")
        if (skill.history.isEmpty()) Hint("暂无历史版本，无法回滚。")
        skill.history.sortedByDescending { it.revision }.forEach { entry ->
            Panel {
                Text("r${entry.revision} · ${entry.bytes} B")
                if (install != null && writable && !pendingOnly && SkillMaintenance.canRollback(skill, entry))
                    VadeLiquidTextButton(text = "回滚到 r${entry.revision}…", enabled = !op.working, onClick = {
                        reviewMaintenance(SkillMaintenance.rollback(install, skill, entry, current))
                    })
            }
        }
        if (!pendingOnly && skill.pending_revision != null) Hint("处理待审版本后才可回滚或卸载。")
        else if (install != null && writable && !pendingOnly && SkillMaintenance.eligible(skill)) {
            var removing by remember(skill) { mutableStateOf(false) }
            var typed by remember(skill) { mutableStateOf("") }
            Panel {
                VadeLiquidTextButton(text = if (removing) "取消卸载" else "卸载技能…",
                    enabled = !op.working, onClick = { removing = !removing; typed = "" })
                if (removing) {
                    Hint("请输入完整技能名「$name」。不再使用时也可以先停用。")
                    TextField(typed, { if (it.length <= 255) typed = it }, label = "确认技能名",
                        enabled = !op.working, singleLine = true, modifier = Modifier.fillMaxWidth().editorSurface(),
                        colors = editorColors(), cursorBrush = SolidColor(VadeDesign.colors.accent))
                    VadeLiquidTextButton(text = "核对卸载范围", enabled = !op.working && typed == name, onClick = {
                        reviewMaintenance(SkillMaintenance.uninstall(install, skill, typed, current))
                        typed = ""
                        removing = false
                    })
                }
            }
        }
    }
    ConfirmChange(pending, op) { pending = null }
}

// Memory module's staging_promote reads only the staging table, not active session rows.
internal fun mayPromote(status: String): Boolean = status == "staging"

private val memoryLayers = listOf(null to "全部", "global" to "全局", "session" to "会话")
private val memoryStates = listOf(null to "常规", "staging" to "暂存", "active" to "生效",
    "archived" to "归档", "superseded" to "已替代")

private val memoryPeriods = listOf(
    0 to "不限时间", 1 to "近 1 天", 7 to "近 7 天", 30 to "近 30 天", 90 to "近 90 天", -1 to "自定义日期（UTC）",
)

@Composable
internal fun MemoryFilters(status: String?, days: Int, changeStatus: (String?) -> Unit, changeDays: (Int) -> Unit) {
    Hint("状态")
    Segments(memoryStates, status, changeStatus)
    Hint("时间范围")
    Segments(memoryPeriods, days, changeDays)
}

@Composable internal fun Memories(admin: AdminApi, go: (Destination) -> Unit, current: () -> Boolean) {
    val inspector = admin.memoryInspection
    var showCapacity by remember { mutableStateOf(false) }
    var days by remember { mutableIntStateOf(0) }
    var since by remember { mutableStateOf("") }
    var until by remember { mutableStateOf("") }
    var filterError by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf(MemoryQuery(limit = MEMORY_PAGE_SIZE)) }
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
        pending = null
        filterError = null
        query = next.copy(cursor = null)
        selected = null
        refresh++
    }
    Feedback(op, go)
    if (!admin.writable || op.readOnly) Hint("当前会话仅可查看。")
    fun applyFilters(next: MemoryQuery) {
        val ns = namespace.trim()
        val range = if (days < 0) MemoryDateRange.parse(since, until) else null
        filterError = when {
            days < 0 && range == null -> "请填写有效的 UTC 日期范围，至少填一端；列表暂时保留上次有效条件。"
            search.trim().length > 200 -> "搜索词不能超过 200 字。"
            ns.isNotEmpty() && !Regex("[a-z0-9][a-z0-9:_-]{0,63}").matches(ns) ->
                "命名空间为 1 到 64 位小写字母、数字、冒号、横线或下划线，以字母或数字开头。"
            else -> null
        }
        if (filterError != null) return
        reset(next.copy(q = search.trim().ifBlank { null }, namespace = ns.ifBlank { null },
            from = if (days > 0) System.currentTimeMillis() / 1000L - days * 86_400L else range?.start, to = range?.end))
    }
    if (inspector != null) {
        VadeLiquidTextButton(selected = showCapacity, text = if (showCapacity) "收起容量" else "查看记忆容量",
            enabled = !op.working, onClick = { showCapacity = !showCapacity })
        if (showCapacity) Remote(refresh to op.revision, go, { inspector.capacity().valueOrThrow() }) { capacity ->
            Hint(capacity.label)
            if (capacity.full) {
                Hint("全局容量已满，晋升或恢复可能导致服务端归档其他记录。")
                VadeLiquidTextButton(text = "去整理全局记忆", enabled = !op.working, onClick = {
                    search = ""; namespace = ""; since = ""; until = ""; days = 0
                    reset(MemoryQuery(layer = "global", status = "active", limit = MEMORY_PAGE_SIZE))
                })
            }
        }
    }
    BackHandler(selected != null && !op.working) { selected = null }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
            TextField(search, { search = it }, label = "搜索记忆", singleLine = true,
                enabled = !op.working, modifier = Modifier.weight(1f).editorSurface(),
                colors = editorColors(),
                cursorBrush = SolidColor(VadeDesign.colors.accent),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { applyFilters(query) }))
            VadeAction(VadeIcons.Search, "查询记忆", enabled = !op.working) { applyFilters(query) }
        }
        Segments(memoryLayers, query.layer) { if (!op.working) applyFilters(query.copy(layer = it)) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
            VadeLiquidTextButton(modifier = Modifier.weight(1f), selected = filters, text = if (filters) "收起筛选" else "更多筛选",
                enabled = !op.working, onClick = { filters = !filters })
            VadeLiquidTextButton("重置", modifier = Modifier.weight(1f), enabled = !op.working, onClick = {
                search = ""; namespace = ""; since = ""; until = ""; filters = false; days = 0; reset(MemoryQuery(limit = MEMORY_PAGE_SIZE))
            })
        }
        if (filters) {
            TextField(namespace, { namespace = it }, label = "命名空间（可选）",
                singleLine = true, enabled = !op.working, modifier = Modifier.fillMaxWidth().editorSurface(),
                colors = editorColors(),
                cursorBrush = SolidColor(VadeDesign.colors.accent))
            MemoryFilters(query.status, days,
                changeStatus = { if (!op.working) applyFilters(query.copy(status = it)) },
                changeDays = {
                    if (!op.working) {
                        days = it
                        if (it != -1) applyFilters(query)
                    }
                },
            )
            if (days == -1) {
                TextField(since, { since = it }, label = "从 YYYY-MM-DD 起", singleLine = true,
                    enabled = !op.working, modifier = Modifier.fillMaxWidth().editorSurface(), colors = editorColors())
                TextField(until, { until = it }, label = "至 YYYY-MM-DD 止（含当天）", singleLine = true,
                    enabled = !op.working, modifier = Modifier.fillMaxWidth().editorSurface(), colors = editorColors())
            }
            VadeLiquidTextButton("应用筛选", modifier = Modifier.fillMaxWidth(), primary = true, enabled = !op.working,
                onClick = { applyFilters(query); if (filterError == null) filters = false })
        }
    }
    filterError?.let { Hint(it) }
    val appliedDates = listOfNotNull(query.from?.let { "起 " + kotlin.time.Instant.fromEpochSeconds(it).toString().take(10) },
        query.to?.let { "至 " + kotlin.time.Instant.fromEpochSeconds(it).toString().take(10) })
    Hint(listOfNotNull("第 ${cursors.size + 1} 页", appliedDates.takeIf { it.isNotEmpty() }?.joinToString(" ", postfix = " UTC"), query.q?.let { "关键词：$it" }, query.namespace,
        memoryStates.find { it.first == query.status }?.second).joinToString(" · "))
    Remote(Triple(query, op.revision, refresh), go, {
        val result = admin.listMemory(query).valueOrThrow()
        if (!result.isValidMemoryPage(cursors)) throw UserIssue("管理面返回的记忆分页无效，请重置筛选。")
        result
    }) { page ->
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
                    VadeLiquidTextButton(enabled = !op.working, selected = selected == id, text = if (selected == id) "收起" else "详情",
                        onClick = { selected = if (selected == id) null else id })
                    if (selected == id) {
                        Hint("$id · 已命中 ${item.hit_count} 次")
                        item.session_id?.takeIf { it.isNotBlank() }?.let { Hint("会话 $it") }
                        item.turn_id?.takeIf { it.isNotBlank() }?.let { Hint("回合 $it") }
                        if (item.supersedes.isNotEmpty()) Hint("直接替代：" + item.supersedes.joinToString())
                        suspend fun verify(): MemoryInspectionResult {
                            if (!current() || inspector == null) throw UserIssue("管理面绑定已变化，请重新打开记忆。")
                            val detail = inspector.detail(id).valueOrThrow()
                            if (!current() || selected != id || !detail.matches(item))
                                throw UserIssue("记忆已变化，请刷新并重新核对。")
                            return detail
                        }
                        if (inspector != null) Remote(item, go, { verify() }) { detail ->
                            if (detail.chain.isNotEmpty()) Hint("关联记录 · 服务端顺序")
                            detail.chain.forEach { link ->
                                val state = memoryStates.firstOrNull { it.first == link.status }?.second ?: "未知"
                                Hint("${link.id} · $state")
                            }
                        }
                        if (inspector != null && admin.writable && !op.readOnly) {
                            var reason by remember { mutableStateOf("") }
                            val archive = item.status == "active"
                            if (archive) TextField(reason, { reason = it.take(300) }, label = "归档原因（必填）",
                                enabled = !op.working, modifier = Modifier.fillMaxWidth().editorSurface(),
                                colors = editorColors(),
                                cursorBrush = SolidColor(VadeDesign.colors.accent))
                            Actions {
                                if (mayPromote(item.status)) VadeLiquidTextButton(text = "提升",
                                    enabled = !op.working, onClick = {
                                    pending = Change("提升记忆", item.text + "\n可能与已有全局记录合并，容量不足时可能归档其他条目。") {
                                        verify()
                                        admin.promoteMemory(id).valueOrThrow().checked()
                                        if (current()) reset(query)
                                        "已提升记忆"
                                    }
                                })
                                if (archive) VadeLiquidTextButton(text = "归档",
                                    enabled = !op.working && reason.isNotBlank(), onClick = {
                                    val note = reason.trim()
                                    pending = Change("归档记忆", item.text + "\n" + note) {
                                        verify()
                                        admin.archiveMemory(id, note).valueOrThrow().checked()
                                        if (current()) reset(query)
                                        "已归档记忆"
                                    }
                                })
                                if (item.status == "archived") VadeLiquidTextButton(text = "恢复",
                                    enabled = !op.working, onClick = {
                                    pending = Change("恢复记忆", item.text + "\n可能重新参与召回，受配额和遗忘规则限制。") {
                                        verify()
                                        admin.restoreMemory(id).valueOrThrow().checked()
                                        if (current()) reset(query)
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
            if (cursors.isNotEmpty()) VadeLiquidButton(enabled = !op.working, onClick = {
                cursors.removeAt(cursors.lastIndex)
                query = query.copy(cursor = cursors.lastOrNull())
                selected = null
            }) { Text("上一页", color = VadeDesign.colors.textPrimary) }
            page.next_cursor?.takeIf { it.isNotBlank() && it !in cursors }?.let { cursor ->
                VadeLiquidButton(enabled = !op.working, onClick = { cursors.add(cursor); query = query.copy(cursor = cursor); selected = null }) { Text("下一页", color = VadeDesign.colors.textPrimary) }
            }
        }
    }
    ConfirmChange(pending, op) { pending = null }
}

