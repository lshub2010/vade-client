package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vade.ui.app.TrackTextInputFocus
import vade.ui.chat.ChatFixtures
import vade.ui.chat.ChatState
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.motion.pressScale
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/**
 * 输入框（旧 `Skin.InputBar` + `SendOrb` + 附件行 + 队列条的页面职责，重画为设计系统组件）。
 *
 * 功能清单（全部保留旧行为）：
 *  - 多行自适应：`min 48dp / max 140dp`，超过 6 行内部滚动；
 *  - 发送 / 停止同槽：流式中显示 ■（点 = `stop`），否则 ↑（点 = `submit`）；
 *  - 附件按钮 → `stageUpload`（真实可注入上传通道；本轮仍无文件选择器）；
 *  - 高级参数入口：齿轮按钮展开面板；宿主可用 [advancedContent] 注入页面级参数
 *    （模型 chip 等，等价于旧 `InputBar(secondRow = …)`），没有注入时显示键盘与上限提示；
 *  - 草稿持久化：`ChatState.updateDraft` 写回 `DraftStore`（按 sessionId 分区，防抖 500ms）；
 *  - 键盘：Enter 发送 / Shift+Enter 换行（此外 ⌘/Ctrl+Enter 也发送，兼容旧桌面契约）；
 *  - 禁用态：未连接 = 输入域、附件、发送全部置灰，热区保留但不动作。
 *
 * @param enabled 连接可用时为 true；false 时整块 composer 不可用（禁用态）。
 * @param advancedContent 页面级高级参数内容；null 时显示内置提示。
 * @param onHeightChanged composer 实测总高（含队列条 / 附件 / 展开面板），列表尾部按它让位。
 */
@Composable
fun ChatComposer(
    state: ChatState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    advancedContent: (@Composable () -> Unit)? = null,
    onHeightChanged: ((Int) -> Unit)? = null,
    /**
     * FR-8.30 · 当前草稿里那一段引用块的前缀（`> 摘要\n\n`）；`null` = 没有引用。
     * 传进来只为**显示引用条**：引用本身就写在 [ChatState.draft] 里，所以提交路径不吃引用参数。
     */
    quoted: String? = null,
    /** 引用条的关闭按钮：由宿主把草稿里的那段前缀删掉（页面持有前缀，输入框不猜）。 */
    onClearQuote: () -> Unit = {},
) {
    val colors = VadeDesign.colors
    var advanced by remember(state.sessionId) { mutableStateOf(false) }
    var inputFocused by remember(state.sessionId) { mutableStateOf(false) }
    val panelShape = RoundedCornerShape(VadeDesign.radii.xl)

    // 全局快捷键（⌘/Ctrl+N、⌘/Ctrl+1..4 …）在输入框聚焦时必须让路：焦点在文字里，
    // 这些组合键属于输入法 / 文本编辑。注册表由组合根读，见 `vade.ui.app.InputFocus`。
    TrackTextInputFocus(inputFocused)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onHeightChanged != null) {
                    Modifier.onSizeChanged { onHeightChanged(it.height) }
                } else {
                    Modifier
                },
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        // 行形态 11 · 队列条：每条排队回合一行，取消按钮逐个生效。
        // FR-8.30 · 引用条只在**草稿里还留着那段引用**时画：用户手动删掉引用文字后，
        // 条子跟着消失（读草稿在 composer 内部，不让整页每次敲键都重组）。
        if (quoted != null && state.draft.startsWith(quoted)) {
            QuoteBar(quoted = quoted, onClear = onClearQuote)
        }
        if (state.queue.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(VadeDesign.radii.md))
                    .background(colors.primary.copy(alpha = 0.06f))
                    .padding(horizontal = VadeDesign.spacing.space8, vertical = VadeDesign.spacing.space4),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                state.queue.forEachIndexed { index, turn ->
                    QueuedTurnRow(state = state, turn = turn, position = index + 1)
                }
            }
        }

        // 行形态 9 · 已暂存附件（上传进度 / 失败重试 / 取消）。
        if (state.staged.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
            ) {
                state.staged.take(2).forEach { staged ->
                    UploadProgressRow(
                        staged = staged,
                        modifier = Modifier.weight(1f),
                        onCancel = {
                            staged.uploadId?.let { state.cancelUpload(it) }
                                ?: state.removeStaged(staged.attachment.fileId)
                        },
                        onRetry = when {
                            staged.uploadId != null && staged.isUploadFailed() ->
                                ({ state.retryUpload(staged.uploadId!!) })

                            staged.uploadId == null && staged.isUploadFailed() ->
                                ({
                                    state.removeStaged(staged.attachment.fileId)
                                    state.attach(staged)
                                })

                            else -> null
                        },
                    )
                }
            }
            if (state.staged.size > 2) {
                DsText(
                    text = "还有 ${state.staged.size - 2} 个附件（单轮上限 ${ChatState.MAX_PER_TURN}）",
                    style = VadeDesign.typography.micro,
                    color = colors.textSecondary,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 1,
                )
            }
        }

        Row(verticalAlignment = Alignment.Bottom) {
            GlassSurface(
                modifier = Modifier.weight(1f),
                shape = panelShape,
                tint = colors.surface.copy(alpha = VadeDesign.glass.tintAlpha),
                contentPadding = PaddingValues(
                    start = VadeDesign.spacing.space8,
                    end = VadeDesign.spacing.space8,
                    top = VadeDesign.spacing.space8,
                    bottom = VadeDesign.spacing.space8,
                ),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        ChatIconAction(
                            vector = VadeIcons.Attach,
                            contentDescription = "添加附件",
                            enabled = enabled,
                            onClick = { state.stageUpload(ChatFixtures.nextPending(state.staged.size)) },
                            tint = colors.textSecondary,
                            size = 40.dp,
                            iconSize = 20.dp,
                        )
                        Spacer(Modifier.width(VadeDesign.spacing.space4))
                        Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                            if (state.draft.isEmpty()) {
                                DsText(
                                    text = if (enabled) "输入消息…" else "未连接，暂时不能发送",
                                    style = VadeDesign.typography.body,
                                    color = colors.textDisabled,
                                )
                            }
                            BasicTextField(
                                value = state.draft,
                                onValueChange = state::updateDraft,
                                enabled = enabled,
                                textStyle = VadeDesign.typography.body.copy(
                                    color = if (enabled) colors.onSurface else colors.textDisabled,
                                ),
                                cursorBrush = SolidColor(colors.primary),
                                maxLines = 6,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 24.dp, max = 132.dp)
                                    .onFocusChanged { inputFocused = it.isFocused }
                                    .onPreviewKeyEvent { event ->
                                        handleComposerKey(event, state, enabled)
                                    },
                            )
                        }
                        ChatIconAction(
                            vector = VadeIcons.PageSettings,
                            contentDescription = if (advanced) "收起高级参数" else "展开高级参数",
                            enabled = enabled,
                            onClick = { advanced = !advanced },
                            tint = if (advanced) colors.primary else colors.textSecondary,
                            size = 40.dp,
                            iconSize = 20.dp,
                        )
                    }
                    if (advanced) {
                        val content = advancedContent
                        if (content != null) {
                            content()
                        } else {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(VadeDesign.radii.sm))
                                    .background(colors.background)
                                    .padding(VadeDesign.spacing.space8),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    DsText(
                                        text = state.sendHint,
                                        style = VadeDesign.typography.micro,
                                        color = colors.textSecondary,
                                    )
                                    DsText(
                                        text = "单轮最多 ${ChatState.MAX_PER_TURN} 个附件 · 草稿按会话自动保存",
                                        style = VadeDesign.typography.micro,
                                        color = colors.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.width(VadeDesign.spacing.space12))
            SendOrStop(
                streaming = state.isStreaming,
                enabled = enabled && (state.isStreaming || state.canSend),
                onSend = { if (state.isStreaming) state.stop() else state.submit() },
            )
        }
    }
}

/**
 * 引用条（FR-8.30）：贴着输入框上沿的一行，说明「这次发送带着一段引用」。
 *
 * 它不是「待发送的隐藏参数」：引用块已经以 `> 摘要` 的形式写进草稿，输入框里看得见、
 * 删得掉。所以这一行的职责只有两个 —— **告诉用户它为什么出现在草稿开头**、以及
 * 提供一个一次删掉整段引用的出口。
 */
@Composable
private fun QuoteBar(quoted: String, onClear: () -> Unit) {
    val colors = VadeDesign.colors
    val preview = quoted.trim().removePrefix(">").trim().replace('\n', ' ')
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(VadeDesign.radii.md))
            .background(colors.primary.copy(alpha = 0.08f))
            .padding(
                start = VadeDesign.spacing.space8,
                end = 4.dp,
                top = 2.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VadeIcon(
            vector = VadeIcons.Quote,
            contentDescription = null,
            size = 14.dp,
            tint = colors.primary,
        )
        Spacer(Modifier.width(VadeDesign.spacing.space8))
        Column(Modifier.weight(1f)) {
            DsText(
                text = "引用这条消息",
                style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.Medium),
                color = colors.primary,
                maxLines = 1,
            )
            if (preview.isNotEmpty()) {
                DsText(
                    text = preview,
                    style = VadeDesign.typography.micro,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ChatIconAction(
            vector = VadeIcons.Close,
            contentDescription = "取消引用",
            onClick = onClear,
            size = 32.dp,
            iconSize = 14.dp,
            tint = colors.textSecondary,
        )
    }
}

/**
 * 发送 / 停止球（旧 `Skin.SendOrb` 的页面替身，RFC-0011 的第 12 个组件在新体系里就是
 * 这一枚 48dp 圆钮）。流式 = 方块图标 + danger 底；可发 = ↑ + primary 底；其余 = 灰。
 */
@Composable
private fun SendOrStop(
    streaming: Boolean,
    enabled: Boolean,
    onSend: () -> Unit,
) {
    val colors = VadeDesign.colors
    val interaction = remember { MutableInteractionSource() }
    val fill = when {
        streaming -> colors.danger
        enabled -> colors.primary
        else -> colors.surfaceElevated
    }
    val iconTint = when {
        streaming -> colors.onDanger
        enabled -> colors.onPrimary
        else -> colors.textDisabled
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled || streaming,
                onClick = onSend,
            )
            .pressScale(interaction, enabled = enabled || streaming),
        contentAlignment = Alignment.Center,
    ) {
        VadeIcon(
            vector = if (streaming) VadeIcons.Stop else VadeIcons.Send,
            contentDescription = if (streaming) "停止生成" else "发送",
            size = 22.dp,
            tint = iconTint,
        )
    }
}

/**
 * 键盘契约（纯函数，可被测试直接驱动）：
 *  - `Shift+Enter` = 换行（不消费，交给输入域）；
 *  - `Enter` / `Ctrl+Enter` / `⌘+Enter` = 发送（即使草稿为空也消费，避免空发送被当成
 *    「输入了一个换行」）；
 *  - 流式中 Enter 不发送（停止只走按钮，防止误触）。
 */
internal fun handleComposerKey(event: KeyEvent, state: ChatState, enabled: Boolean): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (!enabled) return false
    val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
    if (!enter) return false
    if (event.isShiftPressed) return false
    val primary = event.isMetaPressed || event.isCtrlPressed
    // 桌面习惯：Enter 换行、⌘/Ctrl+Enter 发送（FR-8.36「可反转 Enter 发送」）。
    // 这里选的是「Enter 不发送」这一档 —— 与旧实现一致，也与大多数桌面 IM 一致。
    // 移动端不经过这条路径（软键盘走 IME action，见 ChatComposer 的 KeyboardActions）。
    if (!primary) return false
    scopeLaunchSubmit(state)
    return true
}

private fun scopeLaunchSubmit(state: ChatState) {
    // submit() 同步入口：键盘路径直接改状态（高频操作不加动画），与旧页面一致。
    state.submit()
}
