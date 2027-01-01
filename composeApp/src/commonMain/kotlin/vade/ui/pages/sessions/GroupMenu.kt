package vade.ui.pages.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassDialog
import vade.ui.ds.components.GlassSheet
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.meta.MetaColors

/**
 * 长按菜单的 6 项（固定集合 —— 多一项少一项都算破坏契约）。
 *
 * | 项 | 做什么 | 落点 |
 * |----|--------|------|
 * | 改分组 | 把这一行移到别的分组（含「未分组」） | `session/group.assign` |
 * | 改图标 | 换**这一行所属分组**的图标（39 个白名单） | `session/group.update(icon)` |
 * | 改颜色 | 换分组的强调色（10 个预设） | `session/group.update(color)` |
 * | 重命名 | 改分组名 | `session/group.update(name)` |
 * | 删除 | 删**分组**（二次确认；**不删会话**） | `session/group.delete` |
 * | 取消 | 关菜单，什么都不做 | —— |
 *
 * 「改图标 / 改颜色 / 重命名 / 删除」作用在**分组**上，因为它们是分组的属性；「改分组」
 * 作用在这条会话上。所以在一行上长按 = 改这条会话 + 它所在的分组；在组头上长按 =
 * 只改这个分组（没有会话可移，改分组一项禁用）。
 */
enum class GroupMenuItem(val label: String) {
    MoveToGroup("改分组"),
    ChangeIcon("改图标"),
    ChangeColor("改颜色"),
    Rename("重命名"),
    Delete("删除"),
    Cancel("取消"),
    ;

    /** 破坏性项：整行 error 色，且必须先过二次确认。 */
    val destructive: Boolean get() = this == Delete
}

/**
 * 长按的目标。
 *
 * @param session 长按的是**行**时非空；长按**组头**时为 `null`。
 * @param group 这一行所属的分组（查不到就是「未分组」兜底桶）。
 * @param anchor 被按住那一行/组头此刻的窗口矩形（px），菜单贴它下方弹出。
 */
@Immutable
data class GroupMenuTarget(
    val session: SessionItem?,
    val group: SessionGroup?,
    val anchor: IntRect = IntRect.Zero,
)

/** 菜单里选中某项之后打开的编辑器（同一时刻只开一个）。 */
private enum class GroupEditor { Move, Icon, Color, Rename, Delete }

/**
 * 长按菜单的完整链路宿主：菜单 → 六个动作 → 三个选择器 / 一个重命名表单 / 一个删除确认。
 *
 * 页面只需要把 [GroupMenuTarget] 设进来，其余（锚点、二次确认、失败回显）都在这里。
 * [actions] 为 `null`（没接写缝）时**整条链禁用**，而不是点了没反应。
 */
@Composable
fun GroupMenuHost(
    target: GroupMenuTarget?,
    groups: List<SessionGroup>,
    actions: SessionGroupActions?,
    onDismiss: () -> Unit,
) {
    if (target == null) return
    vade.ui.navigation.GuardInboundRoute { true }

    val scope = rememberCoroutineScope()
    val key = target.session?.id ?: target.group?.id
    var menuOpen by remember(key) { mutableStateOf(true) }
    var editor by remember(key) { mutableStateOf<GroupEditor?>(null) }
    var error by remember(key) { mutableStateOf<String?>(null) }

    val group = target.group
    val canWrite = actions != null

    /** 成功才关整条链；失败留在编辑器里把原话说出来（不静默吞）。 */
    fun dispatch(action: suspend () -> Unit) {
        scope.launch {
            val result = runCatching { action() }
            val failure = result.exceptionOrNull()
            if (failure != null) {
                error = failure.message ?: "操作失败（数据层没有给原因）"
            } else {
                onDismiss()
            }
        }
    }

    fun enabled(item: GroupMenuItem): Boolean = when (item) {
        GroupMenuItem.MoveToGroup -> canWrite && target.session != null
        GroupMenuItem.Cancel -> true
        else -> canWrite && group != null && !group.isDefault
    }

    if (menuOpen) {
        GroupMenu(
            target = target,
            onSelect = { item ->
                when (item) {
                    GroupMenuItem.Cancel -> onDismiss()
                    GroupMenuItem.MoveToGroup -> editor = GroupEditor.Move
                    GroupMenuItem.ChangeIcon -> editor = GroupEditor.Icon
                    GroupMenuItem.ChangeColor -> editor = GroupEditor.Color
                    GroupMenuItem.Rename -> editor = GroupEditor.Rename
                    GroupMenuItem.Delete -> editor = GroupEditor.Delete
                }
                menuOpen = false
            },
            onDismiss = onDismiss,
            isEnabled = { item -> enabled(item) },
        )
    }

    when (editor) {
        GroupEditor.Move -> {
            val session = target.session ?: return
            MoveToGroupSheet(
                visible = true,
                groups = groups,
                currentGroupId = session.groupId,
                error = error,
                onPick = { groupId -> dispatch { actions?.moveSession(session.id, groupId) } },
                onDismiss = onDismiss,
            )
        }

        GroupEditor.Icon -> IconPickerSheet(
            visible = true,
            selected = group?.iconName,
            error = error,
            onPick = { iconName ->
                val id = group?.id
                if (id != null) dispatch { actions?.setGroupIcon(id, iconName) }
            },
            onDismiss = onDismiss,
        )

        GroupEditor.Color -> ColorPickerSheet(
            visible = true,
            selected = group?.colorHex,
            error = error,
            onPick = { hex ->
                val id = group?.id
                if (id != null) dispatch { actions?.setGroupColor(id, hex) }
            },
            onDismiss = onDismiss,
        )

        GroupEditor.Rename -> RenameGroupDialog(
            visible = true,
            initial = group?.title.orEmpty(),
            error = error,
            onConfirm = { name ->
                val id = group?.id
                if (id != null) dispatch { actions?.renameGroup(id, name) }
            },
            onDismiss = onDismiss,
        )

        GroupEditor.Delete -> DeleteGroupDialog(
            visible = true,
            group = group,
            error = error,
            onConfirm = {
                val id = group?.id
                if (id != null) dispatch { actions?.deleteGroup(id) }
            },
            onDismiss = onDismiss,
        )

        null -> Unit
    }
}

/**
 * 菜单本体：`Popup` 贴在锚点下方；没有锚点（老调用 / 未布局）时退回父布局右上角。
 *
 * 键盘可达：`focusable` 的 Popup 抓住焦点，Esc 关菜单（[onPreviewKeyEvent] 挂卡片根）。
 */
@Composable
private fun GroupMenu(
    target: GroupMenuTarget,
    onSelect: (GroupMenuItem) -> Unit,
    onDismiss: () -> Unit,
    isEnabled: (GroupMenuItem) -> Boolean,
) {
    val colors = VadeDesign.colors
    val density = LocalDensity.current
    val placed = target.anchor != IntRect.Zero
    val focus = remember { FocusRequester() }
    val shape = RoundedCornerShape(VadeDesign.radii.lg)
    val gap = with(density) { MENU_ROW_GAP.roundToPx() }

    Popup(
        alignment = if (placed) Alignment.TopStart else Alignment.TopEnd,
        offset = if (placed) {
            IntOffset(target.anchor.left, target.anchor.bottom + gap)
        } else {
            IntOffset(0, with(density) { LEGACY_MENU_TOP_GAP.roundToPx() })
        },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            Modifier
                .width(MENU_WIDTH)
                .clip(shape)
                .background(colors.surface)
                .border(1.dp, colors.divider, shape)
                .focusRequester(focus)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyUp && event.key == Key.Escape) {
                        onDismiss()
                        true
                    } else {
                        false
                    }
                }
                .padding(vertical = 6.dp),
        ) {
            // 头部：改的是哪一条 / 哪一个分组（用户按在第 25 行，菜单不能说别处的名字）。
            Column(Modifier.fillMaxWidth().padding(horizontal = MENU_SIDE_PADDING, vertical = 6.dp)) {
                Text(
                    text = target.session?.title ?: target.group?.title ?: "",
                    color = colors.onSurface,
                    style = VadeDesign.typography.body.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (target.session != null && target.group != null) {
                    Text(
                        text = "${GROUP_PREFIX}${target.group.title}",
                        color = colors.textSecondary,
                        style = VadeDesign.typography.micro,
                        maxLines = 1,
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))

            GroupMenuItem.entries.forEach { item ->
                val enabled = isEnabled(item)
                MenuRow(
                    item = item,
                    enabled = enabled,
                    onClick = { onSelect(item) },
                )
            }

            if (target.group != null && target.group.isDefault) {
                Text(
                    text = DEFAULT_GROUP_HINT,
                    color = colors.textDisabled,
                    style = VadeDesign.typography.micro,
                    modifier = Modifier.padding(horizontal = MENU_SIDE_PADDING, vertical = 6.dp),
                )
            }
        }
    }

    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (error: IllegalStateException) {
            // 菜单在拿到焦点前就被关掉（点遮罩）：没有焦点可给，不是错误。
        }
    }
}

@Composable
private fun MenuRow(item: GroupMenuItem, enabled: Boolean, onClick: () -> Unit) {
    val colors = VadeDesign.colors
    val tint = when {
        !enabled -> colors.textDisabled
        item.destructive -> colors.danger
        else -> colors.onSurface
    }
    Row(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = MENU_SIDE_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VadeIcon(vector = item.icon(), contentDescription = null, size = 20.dp, tint = tint)
        Spacer(Modifier.width(VadeDesign.spacing.space12))
        Text(text = item.label, color = tint, style = VadeDesign.typography.body, maxLines = 1)
    }
}

/** 每项的矢量图标（没有一处字符/汉字图标）。 */
private fun GroupMenuItem.icon(): ImageVector = when (this) {
    GroupMenuItem.MoveToGroup -> VadeIcons.Folder
    GroupMenuItem.ChangeIcon -> VadeIcons.Grid
    GroupMenuItem.ChangeColor -> VadeIcons.Palette
    GroupMenuItem.Rename -> VadeIcons.Compose
    GroupMenuItem.Delete -> VadeIcons.Trash
    GroupMenuItem.Cancel -> VadeIcons.Close
}

/** 改分组：列出全部分组（「未分组」= 传 `null`）+ 当前项打勾。 */
@Composable
private fun MoveToGroupSheet(
    visible: Boolean,
    groups: List<SessionGroup>,
    currentGroupId: String?,
    error: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = VadeDesign.colors
    GlassSheet(visible = visible, onDismissRequest = onDismiss, title = GroupMenuItem.MoveToGroup.label) {
        groups.forEach { group ->
            val current = if (group.isDefault) currentGroupId == null else group.id == currentGroupId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable { onPick(if (group.isDefault) null else group.id) }
                    .padding(vertical = VadeDesign.spacing.space4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val icon = MetaIcons[group.iconName.orEmpty()]
                VadeIcon(
                    vector = icon ?: VadeIcons.Folder,
                    contentDescription = null,
                    size = 18.dp,
                    tint = colors.textSecondary,
                )
                Spacer(Modifier.width(VadeDesign.spacing.space12))
                Text(
                    text = group.title,
                    modifier = Modifier.weight(1f),
                    color = colors.onSurface,
                    style = VadeDesign.typography.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${group.sessions.size}",
                    color = colors.textDisabled,
                    style = VadeDesign.typography.micro,
                )
                if (current) {
                    Spacer(Modifier.width(VadeDesign.spacing.space8))
                    VadeIcon(
                        vector = VadeIcons.Check,
                        contentDescription = CURRENT_GROUP_LABEL,
                        size = 18.dp,
                        tint = colors.primary,
                    )
                }
            }
        }
        ErrorLine(error)
    }
}

/** 改图标：39 个白名单图标（`MetaIcons.names`），7 个一行；选中 = accent 描边 + 淡染。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IconPickerSheet(
    visible: Boolean,
    selected: String?,
    error: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = VadeDesign.colors
    GlassSheet(visible = visible, onDismissRequest = onDismiss, title = GroupMenuItem.ChangeIcon.label) {
        Text(
            text = ICON_PICKER_NOTE,
            color = colors.textSecondary,
            style = VadeDesign.typography.micro,
        )
        Spacer(Modifier.height(VadeDesign.spacing.space12))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MetaIcons.names.forEach { name ->
                val isSelected = name == selected
                val shape = RoundedCornerShape(VadeDesign.radii.md)
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(shape)
                        .background(
                            if (isSelected) {
                                colors.primary.copy(alpha = if (VadeDesign.isDark) 0.14f else 0.08f)
                            } else {
                                Color.Transparent
                            },
                        )
                        .border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) colors.primary else colors.divider,
                            shape = shape,
                        )
                        .clickable { onPick(name) },
                    contentAlignment = Alignment.Center,
                ) {
                    VadeIcon(
                        vector = MetaIcons[name] ?: VadeIcons.Folder,
                        contentDescription = name,
                        size = 22.dp,
                        tint = if (isSelected) colors.primary else colors.textSecondary,
                    )
                }
            }
        }
        ErrorLine(error)
    }
}

/** 改颜色：10 个预设（[MetaColors.presets]），44dp 触摸盒里放 28dp 圆。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorPickerSheet(
    visible: Boolean,
    selected: String?,
    error: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = VadeDesign.colors
    GlassSheet(visible = visible, onDismissRequest = onDismiss, title = GroupMenuItem.ChangeColor.label) {
        Text(
            text = COLOR_PICKER_NOTE,
            color = colors.textSecondary,
            style = VadeDesign.typography.micro,
        )
        Spacer(Modifier.height(VadeDesign.spacing.space12))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            MetaColors.presets.forEach { hex ->
                val isSelected = MetaColors.normalize(hex) == MetaColors.normalize(selected ?: "")
                Box(
                    modifier = Modifier.size(44.dp).clickable { onPick(hex) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(MetaColors.parse(hex))
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) colors.primary else colors.divider,
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            VadeIcon(
                                vector = VadeIcons.Check,
                                contentDescription = "已选中 $hex",
                                size = 14.dp,
                                tint = Color.White,
                            )
                        }
                    }
                }
            }
        }
        ErrorLine(error)
    }
}

/** 重命名分组：一个单行输入框 + 保存/取消。空名不提交（保存按钮置灰）。 */
@Composable
private fun RenameGroupDialog(
    visible: Boolean,
    initial: String,
    error: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = VadeDesign.colors
    var name by remember(initial) { mutableStateOf(initial) }
    GlassDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = GroupMenuItem.Rename.label,
        confirmText = SAVE,
        dismissText = CANCEL,
        onConfirm = { if (name.isNotBlank()) onConfirm(name.trim()) },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(VadeDesign.radii.md))
                .background(colors.surfaceElevated)
                .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space12),
        ) {
            if (name.isEmpty()) {
                Text(
                    text = RENAME_HINT,
                    color = colors.textDisabled,
                    style = VadeDesign.typography.body,
                )
            }
            // 与仓里其余输入框（skin/material、skin/miuix）同一个重载；1.13 已把
            // `value` 版标成 deprecated（state-based 版 + TextFieldDecorator 还没迁），
            // 这里保持一致，迁移留一次统一改动。
            BasicTextField(
                value = name,
                onValueChange = { name = it.take(RENAME_MAX_LENGTH) },
                singleLine = true,
                textStyle = VadeDesign.typography.body.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        ErrorLine(error)
    }
}

/** 删除分组：**二次确认** + 一句「不删会话」的承诺（[DELETE_NOTE]）。 */
@Composable
private fun DeleteGroupDialog(
    visible: Boolean,
    group: SessionGroup?,
    error: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = VadeDesign.colors
    GlassDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = DELETE_TITLE,
        confirmText = DELETE_CONFIRM,
        dismissText = CANCEL,
        onConfirm = onConfirm,
    ) {
        Text(
            text = "「${group?.title.orEmpty()}」$DELETE_NOTE",
            color = colors.onSurface,
            style = VadeDesign.typography.body,
        )
        Spacer(Modifier.height(VadeDesign.spacing.space8))
        Text(
            text = DELETE_HINT,
            color = colors.textSecondary,
            style = VadeDesign.typography.caption,
        )
        ErrorLine(error)
    }
}

/** 失败回显：动作抛错时把原因原样留在弹层里（绝不静默吞掉一次写失败）。 */
@Composable
private fun ErrorLine(error: String?) {
    if (error == null) return
    Spacer(Modifier.height(VadeDesign.spacing.space8))
    Text(
        text = "操作失败：$error",
        color = VadeDesign.colors.danger,
        style = VadeDesign.typography.caption,
    )
}

// --- 尺寸与文案 ----------------------------------------------------------------------

/** 菜单卡宽度（与旧实现同为 220dp：够放「改图标」+ 图标，又不会压住整列行）。 */
internal val MENU_WIDTH = 220.dp

/** 菜单贴在行下方的呼吸。 */
internal val MENU_ROW_GAP = 4.dp

/** 没有锚点时菜单下移的距离（父布局右上角 + 48dp）。 */
internal val LEGACY_MENU_TOP_GAP = 48.dp

private val MENU_SIDE_PADDING = 14.dp

/** 重命名输入框长度上限（服务端同样会拒超长名字，客户端先挡一层）。 */
private const val RENAME_MAX_LENGTH = 40

internal const val GROUP_PREFIX: String = "分组："
internal const val CURRENT_GROUP_LABEL: String = "当前分组"
internal const val SAVE: String = "保存"
internal const val CANCEL: String = "取消"

internal const val DEFAULT_GROUP_HINT: String =
    "「未分组」不是真实分组：它没有名字、图标和颜色，所以这几项不可用。"

internal const val ICON_PICKER_NOTE: String = "39 个白名单图标；只换这个分组的图标。"
internal const val COLOR_PICKER_NOTE: String = "10 个预设色；服务端只接受 #RRGGBB。"
internal const val RENAME_HINT: String = "分组名称"

internal const val DELETE_TITLE: String = "删除分组"
internal const val DELETE_CONFIRM: String = "删除分组"
internal const val DELETE_NOTE: String = "这个分组将被删除，但组内会话一条都不会删。"
internal const val DELETE_HINT: String =
    "组内会话的 group_id 会被置空，它们回到「未分组」，随时可以再分配。此操作不可撤销。"
