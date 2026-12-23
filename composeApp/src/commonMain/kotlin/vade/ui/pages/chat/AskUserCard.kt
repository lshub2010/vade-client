package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import vade.ui.app.commandKeyLabel
import vade.ui.chat.ChatState
import vade.ui.chat.PendingInput
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.protocol.InputKind
import vade.ui.protocol.InputOption

/** 倒计时刷新间隔（只影响读数；到点判定每次都用页面时钟重算）。 */
private const val InputCountdownTickMs = 250L

/**
 * 行形态 12 · 问答卡（RFC-0008 ask-user）。
 *
 * 旧实现是本页层叠里的模态卡，不是平台 Dialog（否则会连外壳顶栏一起盖住）。新页面
 * 延续同一条结构：遮罩只吞点击，卡片居中、可滚动、限高；`Esc` 取消、单选/多选回车提交、
 * 自由文本 `⌘/Ctrl+Enter` 提交。
 *
 * 到期只认 [PendingInput.expiresAtMs]（`ChatState` 在卡出现时算定），本地到点摘卡并补发
 * 幂等取消；**超时不是「默认答案」**。
 */
@Composable
internal fun AskUserCardHost(state: ChatState) {
    val input = state.currentInput ?: return
    AskUserCard(state, input)
}

@Composable
private fun AskUserCard(state: ChatState, input: PendingInput) {
    val colors = VadeDesign.colors
    val shape = RoundedCornerShape(VadeDesign.radii.xl)
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var now by remember(input.inputId) { mutableStateOf(state.nowMs()) }

    LaunchedEffect(input.inputId) {
        runCatching { focusRequester.requestFocus() }
        val deadline = input.expiresAtMs ?: return@LaunchedEffect
        now = state.nowMs()
        while (true) {
            if (state.nowMs() >= deadline) {
                state.timeoutInput(input.inputId)
                break
            }
            delay(InputCountdownTickMs)
            now = state.nowMs()
        }
    }

    val remaining = input.remainingSeconds(now)
    val kindLabel = inputKindLabel(input.kind)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.40f)),
        contentAlignment = Alignment.Center,
    ) {
        // 遮罩独立一层：只吞点击，不透传到消息行 / composer。
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        )
        GlassSurface(
            modifier = Modifier
                .padding(VadeDesign.spacing.space12)
                .widthIn(max = 460.dp)
                .semantics { contentDescription = "问答对话框：${input.request.prompt}。$kindLabel" }
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        event.key == Key.Escape -> {
                            state.cancelInput(input.inputId)
                            true
                        }

                        event.key == Key.Enter &&
                            (input.kind == InputKind.SINGLE_CHOICE || input.kind == InputKind.MULTI_CHOICE) -> {
                            state.submitInput(input.inputId)
                            true
                        }

                        else -> false
                    }
                }
                .focusable(),
            shape = shape,
            tint = colors.surface,
            contentPadding = PaddingValues(
                horizontal = VadeDesign.spacing.space20,
                vertical = VadeDesign.spacing.space16,
            ),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        DsText(
                            text = "需要你的回答",
                            style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.Medium),
                            color = colors.warning,
                        )
                        DsText(text = kindLabel, style = VadeDesign.typography.micro, color = colors.textSecondary)
                    }
                    if (remaining != null) {
                        DsText(
                            text = "剩余 ${remaining}s",
                            style = VadeDesign.typography.micro,
                            color = if (remaining <= 10) colors.warning else colors.textSecondary,
                        )
                    }
                }

                DsText(
                    text = input.request.prompt,
                    style = VadeDesign.typography.body.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                input.request.detail?.takeIf { it.isNotBlank() }?.let {
                    DsText(text = it, style = VadeDesign.typography.caption, color = colors.textSecondary)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (input.kind) {
                        InputKind.FREE_TEXT -> FreeTextAnswer(state, input)
                        InputKind.SINGLE_CHOICE, InputKind.MULTI_CHOICE ->
                            input.options.forEach { option -> OptionRow(state, input, option) }
                        InputKind.CONFIRM, InputKind.UNKNOWN -> Unit
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (vade.ui.app.LocalMiuixWorkspace.current) {
                        val confirm = input.kind == InputKind.CONFIRM
                        vade.ui.pages.PageTextButton(
                            label = if (confirm) "否，不继续" else "取消",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (confirm) state.submitConfirm(input.inputId, false)
                                else state.cancelInput(input.inputId)
                            },
                        )
                        Spacer(Modifier.width(8.dp))
                        vade.ui.pages.PagePrimaryButton(
                            label = if (confirm) "是，继续" else "提交",
                            enabled = confirm || state.canSubmitInput(input.inputId),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (confirm) state.submitConfirm(input.inputId, true)
                                else scope.launch { state.submitInput(input.inputId) }
                            },
                        )
                    } else if (input.kind == InputKind.CONFIRM) {
                        GlassButton(
                            onClick = { state.submitConfirm(input.inputId, false) },
                        ) {
                            DsText(
                                text = "否，不继续",
                                style = VadeDesign.typography.caption,
                                color = colors.onPrimary,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        GlassButton(onClick = { state.submitConfirm(input.inputId, true) }) {
                            DsText(
                                text = "是，继续",
                                style = VadeDesign.typography.caption,
                                color = colors.onPrimary,
                            )
                        }
                    } else {
                        GlassButton(onClick = { state.cancelInput(input.inputId) }) {
                            DsText(
                                text = "取消",
                                style = VadeDesign.typography.caption,
                                color = colors.onPrimary,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        GlassButton(
                            onClick = { scope.launch { state.submitInput(input.inputId) } },
                            enabled = state.canSubmitInput(input.inputId),
                        ) {
                            DsText(
                                text = "提交",
                                style = VadeDesign.typography.caption,
                                color = colors.onPrimary,
                            )
                        }
                    }
                }

                DsText(
                    text = keyboardHint(input.kind),
                    style = VadeDesign.typography.micro,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun FreeTextAnswer(state: ChatState, input: PendingInput) {
    val colors = VadeDesign.colors
    val shape = RoundedCornerShape(VadeDesign.radii.sm)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceElevated.copy(alpha = 0.55f))
            .border(1.dp, colors.divider, shape)
            .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
    ) {
        if (input.draft.isEmpty()) {
            DsText(text = "输入回答…", style = VadeDesign.typography.caption, color = colors.textDisabled)
        }
        BasicTextField(
            value = input.draft,
            onValueChange = { state.updateInputDraft(input.inputId, it) },
            textStyle = VadeDesign.typography.body.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            maxLines = 5,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .semantics { contentDescription = "回答输入框" },
        )
    }
}

/**
 * 一个选项：单选 = RadioButton 语义，多选 = Checkbox 语义（读屏能念出选中态）。
 * 选中标记用 [VadeIcons.Check] 而不是字符 ✓。
 */
@Composable
private fun OptionRow(state: ChatState, input: PendingInput, option: InputOption) {
    val colors = VadeDesign.colors
    val selected = input.isSelected(option.id)
    val shape = RoundedCornerShape(VadeDesign.radii.sm)
    val isRadio = input.kind == InputKind.SINGLE_CHOICE
    val indicatorShape = if (isRadio) RoundedCornerShape(VadeDesign.radii.full) else RoundedCornerShape(VadeDesign.radii.sm)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) colors.primary.copy(alpha = 0.10f) else colors.surface)
            .border(1.dp, if (selected) colors.primary else colors.divider, shape)
            .selectable(
                selected = selected,
                role = if (isRadio) Role.RadioButton else Role.Checkbox,
                onClick = { state.toggleInputOption(input.inputId, option.id) },
            )
            .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(indicatorShape)
                .border(1.5.dp, if (selected) colors.primary else colors.textSecondary, indicatorShape)
                .background(if (selected) colors.primary else colors.surface),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                VadeIcon(
                    vector = VadeIcons.Check,
                    contentDescription = null,
                    size = 12.dp,
                    tint = colors.onPrimary,
                )
            }
        }
        Spacer(Modifier.width(VadeDesign.spacing.space8))
        Column(Modifier.weight(1f)) {
            DsText(
                text = option.label,
                style = VadeDesign.typography.caption.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = colors.onSurface,
            )
            option.description?.takeIf { it.isNotBlank() }?.let {
                DsText(text = it, style = VadeDesign.typography.micro, color = colors.textSecondary)
            }
        }
    }
}

private fun inputKindLabel(kind: InputKind): String = when (kind) {
    InputKind.FREE_TEXT -> "自由作答"
    InputKind.SINGLE_CHOICE -> "单选"
    InputKind.MULTI_CHOICE -> "多选"
    InputKind.CONFIRM -> "确认"
    InputKind.UNKNOWN -> "问答"
}

@Composable
private fun keyboardHint(kind: InputKind): String = when (kind) {
    InputKind.FREE_TEXT -> "${commandKeyLabel()}/Ctrl+Enter 提交 · Esc 取消（超时按未作答处理）"
    InputKind.SINGLE_CHOICE, InputKind.MULTI_CHOICE -> "Enter 提交 · Esc 取消（超时按未作答处理）"
    InputKind.CONFIRM -> "选择一个按钮继续 · Esc 取消"
    InputKind.UNKNOWN -> "Esc 取消"
}
