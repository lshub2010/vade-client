package vade.ui.pages.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.data.TimeBucket
import vade.ui.data.bucketFor
import vade.ui.ds.components.GlassIconButton
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.navigation.GuardInboundRoute
import vade.ui.meta.MetaEditor
import vade.ui.meta.SessionMenuItem
import vade.ui.pages.real.RealSessionsSource
import vade.ui.pages.real.RealSessionsSource.View
import vade.ui.protocol.SessionRenameParams
import vade.ui.protocol.VadeClient

/** Display-only buckets. Never pass a bucket id into a folder action. */
internal fun recentGroups(groups: List<SessionGroup>, now: Long): List<SessionGroup> {
    val byTime = sortSessions(groups.flatMap { it.sessions })
        .groupBy { bucketFor(it.updatedAt, it.pinned, now) }
    return TimeBucket.entries.mapNotNull { bucket ->
        byTime[bucket]?.let { SessionGroup("time-" + bucket.name, bucket.label, sessions = it) }
    }
}

internal class SessionControls(
    val source: RealSessionsSource,
    val owner: VadeClient.CatalogOwner?,
    private val denied: State<Boolean>?,
    val current: () -> Boolean,
) {
    val readOnly: Boolean get() = denied?.value == true
    var edit by mutableStateOf<RealSessionsSource.Edit?>(null)

    var unavailable by mutableStateOf(false)
    val blocksInboundRoute: Boolean
        get() = unavailable || edit?.let { active ->
            active.busy || active.consumed || active.error != null ||
                active.meta.editor is MetaEditor.RenameSession ||
                active.meta.editor is MetaEditor.ConfirmDeleteSession
        } == true

    fun open(row: SessionItem) {
        if (edit != null) return
        edit = if (current() && source.loadedOwner === owner) source.edit(row) else null
        unavailable = edit == null
    }
}

internal val LocalSessionControls = compositionLocalOf<SessionControls?> { null }
/** True if an additional owner (such as an outbox) still holds data for this id. */
internal val LocalPendingSession = staticCompositionLocalOf<(String) -> Boolean> { { false } }

@Composable
internal fun SessionMore(item: SessionItem, detail: Boolean = false) {
    val controls = LocalSessionControls.current ?: return
    if (item.isDraft) return
    val enabled = controls.owner != null && controls.owner === controls.source.loadedOwner
    GlassIconButton(onClick = { controls.open(item) }, size = 44.dp, enabled = enabled) {
        VadeIcon(VadeIcons.More, if (detail) "当前会话操作" else "会话操作：${item.title}",
            size = 19.dp, tint = if (enabled) VadeDesign.colors.onSurface else VadeDesign.colors.textDisabled)
    }
}

@Composable
internal fun SessionFilters(source: RealSessionsSource, refresh: () -> Unit) {
    val colors = VadeDesign.colors
    val controls = LocalSessionControls.current
    val view = source.view
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (vade.ui.app.LocalMiuixWorkspace.current) {
            top.yukonga.miuix.kmp.basic.TabRow(
                tabs = View.entries.map { it.label }, selectedTabIndex = view.ordinal,
                onTabSelected = { source.view = View.entries[it] }, modifier = Modifier.weight(1f),
                minWidth = 52.dp, itemSpacing = 3.dp, height = 40.dp,
            )
        } else Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            View.entries.forEach { filter ->
                val selected = filter == view
                Box(Modifier.heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(VadeDesign.radii.md))
                    .background(if (selected) colors.primary.copy(alpha = .14f) else colors.background)
                    .selectable(selected = selected, role = Role.Tab) { source.view = filter }
                    .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(filter.label, color = if (selected) colors.primary else colors.textSecondary,
                        style = VadeDesign.typography.caption, maxLines = 1)
                }
            }
        }
        GlassIconButton(onClick = refresh, size = 44.dp) {
            VadeIcon(VadeIcons.Refresh, "刷新会话", size = 17.dp, tint = colors.textSecondary)
        }
    }
    val status = when {
        controls?.readOnly == true -> "此连接不能修改会话。请在可写的设备上操作。"
        view == View.Archive -> source.archiveWarning
        else -> source.warning
    }
    if (status != null) Text(status, Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        color = colors.textSecondary, style = VadeDesign.typography.caption)
}

/** Root-level popup: not clipped to a dock column, keyboard focus stays off the composer. */
@Composable
internal fun SessionActionPopup(
    controls: SessionControls,
    hasPending: (String) -> Boolean,
    onDeleted: (String) -> Unit,
) {
    GuardInboundRoute { controls.blocksInboundRoute }
    // A completed wire response must still update the right list if focus moved meanwhile.
    val scope = rememberCoroutineScope()
    if (controls.unavailable) {
        Popup(alignment = Alignment.Center, onDismissRequest = { controls.unavailable = false },
            properties = PopupProperties(focusable = true)) {
            Column(Modifier.widthIn(max = 320.dp).background(VadeDesign.colors.surface).padding(16.dp)) {
                Text("会话连接或列表已变更，请刷新后重新核对。", color = VadeDesign.colors.onSurface)
                SessionAction("关闭") { controls.unavailable = false }
            }
        }
    }
    val edit = controls.edit ?: return
    val row = edit.row
    val source = controls.source
    val meta = edit.meta
    val colors = VadeDesign.colors
    val focus = remember(edit) { FocusRequester() }
    var title by remember(edit) { mutableStateOf(row.title) }
    val pending by rememberUpdatedState(hasPending)
    fun dismiss() {
        if (!edit.busy && controls.edit === edit) controls.edit = null
    }
    fun submit(action: SessionMenuItem) {
        scope.launch {
            val ok = source.commit(edit, action, title, stillVisible = {
                controls.edit === edit && controls.current() &&
                    (action != SessionMenuItem.Delete || !pending(row.id))
            }, onDeleted = onDeleted)
            if (ok) dismiss()
        }
    }

    Popup(
        alignment = Alignment.Center,
        onDismissRequest = ::dismiss,
        properties = PopupProperties(focusable = true),
    ) {
        val shape = RoundedCornerShape(VadeDesign.radii.lg)
        Column(
            Modifier.widthIn(max = 336.dp).fillMaxWidth().heightIn(max = 480.dp)
                .padding(12.dp).clip(shape).background(colors.surface).border(1.dp, colors.divider, shape)
                .focusRequester(focus).focusable().verticalScroll(rememberScrollState()).padding(16.dp),
        ) {
            LaunchedEffect(edit) { focus.requestFocus() }
            Text(row.title, color = colors.onSurface, style = VadeDesign.typography.subtitle,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            val current = controls.current() && source.currentRow(row, edit.owner)
            val writable = !controls.readOnly && !edit.consumed
            when {
                edit.busy -> Text("正在提交…", color = colors.textSecondary)
                !current -> Text("会话或连接已变更，请关闭后重新核对。", color = colors.danger)
                edit.error != null -> Text(edit.error.orEmpty(), color = colors.danger)
                meta.editor is MetaEditor.ConfirmDeleteSession && writable -> {
                    val blocked = hasPending(row.id)
                    Text("永久删除这条会话、全部消息和本机草稿？此操作无法撤销，归档可以保留记录。",
                        color = colors.onSurface, style = VadeDesign.typography.body)
                    if (blocked) Text("请先处理未发送的内容、附件或正在运行的任务。", color = colors.danger)
                    SessionAction("取消", onClick = ::dismiss)
                    SessionAction("确认永久删除", dangerous = true, enabled = !blocked) { submit(SessionMenuItem.Delete) }
                }
                meta.editor is MetaEditor.RenameSession && writable -> {
                    val valid = SessionRenameParams.validTitle(title)
                    if (vade.ui.app.LocalMiuixWorkspace.current) top.yukonga.miuix.kmp.basic.TextField(
                        value = title, onValueChange = { if (it.length <= 800) title = it },
                        label = "会话名称", singleLine = true, modifier = Modifier.fillMaxWidth(),
                    ) else BasicTextField(
                        value = title,
                        onValueChange = { if (it.length <= 800) title = it },
                        textStyle = VadeDesign.typography.body.copy(color = colors.onSurface),
                        singleLine = true, cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "会话名称" }
                            .padding(vertical = 8.dp).background(colors.surfaceElevated, shape).padding(12.dp),
                    )
                    if (!valid) Text("名称须为 1 至 200 个字符。", color = colors.danger)
                    SessionAction("保存名称", enabled = valid && title.trim() != row.title) { submit(SessionMenuItem.Rename) }
                }
                else -> {
                    if (writable) {
                        SessionAction("重命名") { scope.launch { meta.onMenuItem(row.id, SessionMenuItem.Rename) } }
                        SessionAction(if (row.pinned) "取消置顶" else "置顶") { submit(SessionMenuItem.TogglePin) }
                        SessionAction(if (row.archived) "取消归档" else "归档") { submit(SessionMenuItem.ToggleArchive) }
                    } else Text("当前连接不能修改会话。", color = colors.textSecondary)
                    SessionAction(if (row.id in source.localUnread) "撤销未读标记（本次连接）" else "标为未读（本次连接）") {
                        source.markLocal(row, edit.owner)
                        dismiss()
                    }
                    if (writable) SessionAction("删除会话", dangerous = true) { meta.requestDelete(row.id) }
                }
            }
            if (!edit.busy && (meta.editor !is MetaEditor.ConfirmDeleteSession ||
                    !current || edit.error != null || !writable)) SessionAction("关闭", onClick = ::dismiss)
        }
    }
}

@Composable
private fun SessionAction(
    label: String, dangerous: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) {
    val colors = VadeDesign.colors
    Text(label, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(vertical = 12.dp),
        color = when {
            !enabled -> colors.textDisabled
            dangerous -> colors.danger
            else -> colors.onSurface
        }, style = VadeDesign.typography.body)
}
