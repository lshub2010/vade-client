package vade.android.features.sessions

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.onFocusChanged
import vade.android.design.glass.vadeLiquidField
import top.yukonga.miuix.kmp.window.WindowDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcons
import vade.ui.meta.MetaColors
import vade.ui.meta.MetaCopy
import vade.ui.pages.sessions.*
import vade.ui.protocol.*

internal sealed interface SessionPrompt {
    data class Row(val value: SessionItem) : SessionPrompt
    data class Rename(val value: SessionItem) : SessionPrompt
    data class Move(val value: SessionItem) : SessionPrompt
    data class Delete(val value: SessionItem) : SessionPrompt
    data class Group(val value: SessionGroup) : SessionPrompt
    data class EditGroup(val value: SessionGroup) : SessionPrompt
    data class DeleteGroup(val value: SessionGroup) : SessionPrompt
    data object CreateGroup : SessionPrompt
}

@Composable
internal fun SessionDialogs(
    prompt: SessionPrompt, groups: List<SessionGroup>, client: VadeClient,
    actions: SessionGroupActions?, show: (SessionPrompt?) -> Unit,
    onDeleted: (String) -> Unit, memory: vade.android.features.chat.ConversationMemory, changed: () -> Unit,
) {
    val t = VadeDesign.tokens
    var fieldFocused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var busy by remember(prompt) { mutableStateOf(false) }
    var failure by remember(prompt) { mutableStateOf<SessionsState.Failed?>(null) }
    var visible by remember { mutableStateOf(true) }
    val enabled = visible && !busy && failure?.kind != FailureKind.Unsupported
    val group = (prompt as? SessionPrompt.EditGroup)?.value
    val initial = group?.title ?: (prompt as? SessionPrompt.Rename)?.value?.title.orEmpty()
    var name by remember(prompt) { mutableStateOf(initial) }
    var icon by remember(prompt) { mutableStateOf(group?.iconName) }
    var color by remember(prompt) { mutableStateOf(group?.colorHex) }
    val creating = prompt == SessionPrompt.CreateGroup
    val rename = prompt is SessionPrompt.Rename
    val deletion = prompt is SessionPrompt.Delete || prompt is SessionPrompt.DeleteGroup
    val nameChanged = name.trim() != initial
    val canSave = enabled && name.isNotBlank() &&
        (creating || nameChanged || icon != group?.iconName || color != group?.colorHex)
    fun dismiss() { if (!busy) visible = false }
    fun change(block: suspend () -> Unit) {
        if (!enabled || busy) return
        busy = true
        failure = null
        scope.launch {
            try {
                block()
                show(null)
                changed()
                if (prompt is SessionPrompt.Delete) onDeleted(prompt.value.id)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                failure = sessionFailure(error, "未能保存更改")
            } finally {
                busy = false
            }
        }
    }
    fun save() {
        if (!canSave) return
        val title = name.trim()
        when (prompt) {
            SessionPrompt.CreateGroup -> change { client.sessionGroupCreate(SessionGroupCreateParams(title, icon, color)) }
            is SessionPrompt.EditGroup -> change {
                val old = prompt.value
                client.sessionGroupUpdate(SessionGroupUpdateParams(
                    old.id, title.takeIf { nameChanged }, groupFieldChange(old.iconName, icon),
                    groupFieldChange(old.colorHex, color),
                ))
            }
            is SessionPrompt.Rename -> change { client.sessionRename(SessionRenameParams(prompt.value.id, title)) }
            else -> Unit
        }
    }
    val title = when (prompt) {
        is SessionPrompt.Row -> prompt.value.title
        is SessionPrompt.Group -> prompt.value.title
        is SessionPrompt.Move -> "移动到分组"
        is SessionPrompt.Delete -> "删除会话？"
        is SessionPrompt.DeleteGroup -> "删除分组？"
        is SessionPrompt.Rename -> "重命名会话"
        is SessionPrompt.EditGroup -> "编辑分组"
        SessionPrompt.CreateGroup -> "新建分组"
    }
    WindowDialog(
        show = visible, onDismissRequest = ::dismiss, onDismissFinished = { show(null) },
        backgroundColor = t.colors.surfaceElevated,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
            Text(title, modifier = Modifier.fillMaxWidth().semantics { heading() },
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis, style = t.typography.subtitle)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let {
                Text(it.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = t.colors.danger, style = t.typography.caption)
            }
            Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState())) {
                when (prompt) {
                    is SessionPrompt.Row -> {
                        val item = prompt.value
                        val marked = memory.marked(item.id)
                        Action(VadeIcons.Chat, if (marked) "取消本机未读标记" else "标记未读（本次连接）", !busy) {
                            memory.mark(item.id, !marked)
                            show(null)
                        }
                        Action(VadeIcons.Compose, "重命名", !busy) { show(SessionPrompt.Rename(item)) }
                        Action(if (item.pinned) VadeIcons.PinOff else VadeIcons.Pin,
                            if (item.pinned) "取消置顶" else "置顶", enabled) {
                            change { check(client.sessionPin(SessionPinParams(item.id, !item.pinned)).ok) }
                        }
                        if (actions != null) Action(VadeIcons.Folder, "移动到分组", !busy) { show(SessionPrompt.Move(item)) }
                        Action(if (item.archived) VadeIcons.ArchiveOff else VadeIcons.Archive,
                            if (item.archived) "恢复会话" else "归档会话", enabled) {
                            change { check(client.sessionArchive(SessionArchiveParams(item.id, !item.archived)).ok) }
                        }
                        Action(VadeIcons.Trash, "删除会话", !busy, destructive = true) { show(SessionPrompt.Delete(item)) }
                    }
                    is SessionPrompt.Group -> {
                        Action(VadeIcons.Compose, "编辑分组", !busy) { show(SessionPrompt.EditGroup(prompt.value)) }
                        if (actions != null) Action(VadeIcons.Trash, "删除分组", !busy, destructive = true) {
                            show(SessionPrompt.DeleteGroup(prompt.value))
                        }
                    }
                    is SessionPrompt.Move -> if (actions != null) {
                        val choices = groups.filterNot { it.isDefault } +
                            SessionGroup(DEFAULT_GROUP_ID, DEFAULT_GROUP_TITLE, isDefault = true)
                        choices.forEach { choice ->
                            val id = choice.id.takeUnless { choice.isDefault }
                            val current = prompt.value.groupId == id
                            Action(choice.iconName?.let { MetaIcons[it] } ?: VadeIcons.Folder,
                                choice.title, enabled && !current, current = current) {
                                change { actions.moveSession(prompt.value.id, id) }
                            }
                        }
                    }
                    is SessionPrompt.Delete -> Text("「${prompt.value.title}」及其消息记录将永久删除，无法撤销。", style = t.typography.body)
                    is SessionPrompt.DeleteGroup -> Text("「${prompt.value.title}」\n" + MetaCopy.GROUP_DELETE_NOTE,
                        style = t.typography.body)
                    else -> {
                        val limit = if (rename) 200 else 64
                        TextField(name, { if (it.length <= limit) name = it },
                            enabled = !busy, label = if (rename) "会话名称" else "分组名称", singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { save() }),
                            modifier = Modifier.fillMaxWidth().onFocusChanged { fieldFocused = it.isFocused }.vadeLiquidField(fieldFocused),
                            colors = TextFieldDefaults.textFieldColors(backgroundColor = Color.Transparent,
                                labelColor = t.colors.textSecondary, borderColor = Color.Transparent),
                            cursorBrush = SolidColor(VadeDesign.colors.accent),
                        )
                        if (!rename) {
                            PickerSection("颜色", color != null, !busy, { color = null }) {
                                MetaColors.presets.forEach { hex ->
                                    val chosen = color.equals(hex, ignoreCase = true)
                                    PickerCell(chosen, !busy, hex, { color = hex }) {
                                        Box(Modifier.size(t.metrics.iconLg).background(MetaColors.parse(hex), CircleShape))
                                    }
                                }
                            }
                            PickerSection("图标", icon != null, !busy, { icon = null }) {
                                MetaIcons.names.forEach { value ->
                                    PickerCell(icon == value, !busy, value, { icon = value }) {
                                        Icon(MetaIcons[value] ?: VadeIcons.Folder, null,
                                            Modifier.size(t.metrics.iconLg))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                VadeLiquidTextButton(text = "取消", enabled = visible && !busy, onClick = ::dismiss,
                    modifier = Modifier.weight(1f))
                if (deletion) {
                    VadeLiquidTextButton(
                        text = "确认删除", enabled = enabled, modifier = Modifier.weight(1f),
                        destructive = true,
                        onClick = {
                            when (prompt) {
                                is SessionPrompt.Delete -> change { check(client.sessionDelete(SessionDeleteParams(prompt.value.id)).ok) }
                                is SessionPrompt.DeleteGroup -> if (actions != null) change { actions.deleteGroup(prompt.value.id) }
                                else -> Unit
                            }
                        },
                    )
                } else if (rename || creating || group != null) {
                    VadeLiquidTextButton(text = if (creating) "创建" else "保存", enabled = canSave, onClick = ::save,
                        modifier = Modifier.weight(1f), primary = true)
                }
            }
        }
    }
}

@Composable
private fun Action(
    vector: ImageVector, title: String, enabled: Boolean,
    destructive: Boolean = false, current: Boolean? = null, click: () -> Unit,
) {
    val t = VadeDesign.tokens
    val tint = when {
        !enabled -> t.colors.textSecondary
        destructive -> t.colors.danger
        else -> t.colors.textPrimary
    }
    BasicComponent(
        modifier = Modifier.heightIn(min = if (current == null) t.metrics.touchTargetMin else t.metrics.choiceMinHeight).semantics {
            if (!enabled) disabled()
            if (current != null) selected = current
        },
        startAction = { Icon(vector, null, Modifier.size(t.metrics.iconMd), tint = tint) },
        endActions = { if (current == true) Icon(VadeIcons.Check, "当前分组", tint = t.colors.accent) },
        insideMargin = PaddingValues(horizontal = t.spacing.space8, vertical = t.spacing.space8),
        enabled = enabled, role = if (current == null) Role.Button else Role.RadioButton, onClick = click,
    ) {
        Text(title, style = t.typography.body, color = tint)
    }
}

@Composable
private fun PickerSection(title: String, chosen: Boolean, enabled: Boolean, clear: () -> Unit, cells: @Composable () -> Unit) {
    val t = VadeDesign.tokens
    Row(Modifier.heightIn(min = t.metrics.touchTargetMin), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = t.typography.body)
        if (chosen) VadeLiquidTextButton(text = "清除$title",
            onClick = clear, enabled = enabled)
    }
    FlowRow(Modifier.selectableGroup().fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(t.spacing.space4, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(t.spacing.space4)) { cells() }
}

@Composable
private fun PickerCell(chosen: Boolean, enabled: Boolean, label: String, click: () -> Unit, content: @Composable () -> Unit) {
    VadeLiquidButton(
        onClick = click, enabled = enabled, selected = chosen,
        modifier = Modifier.size(VadeDesign.metrics.choiceMinHeight)
            .semantics { contentDescription = label; role = Role.RadioButton },
    ) { content() }
}
