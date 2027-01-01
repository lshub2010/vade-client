package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.LaunchedEffect
import vade.ui.navigation.GuardInboundRoute
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import vade.ui.app.LocalComposerImeGuard
import vade.ui.app.LocalWorkspaceIntake
import vade.ui.app.LocalWorkspaceMode
import vade.ui.app.LocalWorkspaceSession
import vade.ui.app.LocalRequestComposerFocus
import vade.ui.app.SkinPreferenceBackend
import vade.ui.chat.AttachmentState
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
import vade.ui.chat.ChatPhase
import vade.ui.chat.ChatFixtures
import vade.ui.chat.ChatState
import vade.ui.chat.ComposerBudget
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
 *  - 附件按钮 → `stageUpload`（配对后仅使用宿主选择器；演示源保留示例）；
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
) {
    val colors = VadeDesign.colors
    if (state.sessionClosed || state.closeNeedsReload) {
        TerminalTranscriptFooter(state, enabled, modifier, onHeightChanged)
        return
    }
    val miuix = vade.ui.app.LocalMiuixWorkspace.current
    val workspace = LocalWorkspaceMode.current != null
    var expanded by remember(state) { mutableStateOf(false) }
    val uploads = LocalWorkspaceIntake.current?.takeIf { it.owner === state }
    val picking = uploads?.preparing != null
    val canAdd = state.canStageFiles && !picking && state.staged.size < ChatState.MAX_PER_TURN &&
        (!state.isRealSource || uploads != null)
    val finished = state.staged.count { it.attachment.state == AttachmentState.Uploaded }
    val outbox = LocalChatOutbox.current
    val offline = outbox?.offline(state) == true
    val textEnabled = enabled || offline
    val pending = outbox?.rows?.isNotEmpty() == true
    val blocked = (workspace && (picking || finished < state.staged.size || state.currentInput != null)) ||
        outbox?.maySubmit(state) == false
    fun send() {
        if (outbox != null) outbox.submit(state) else if (enabled) state.submit()
    }
    val enterPref = "vade.workspace.enterSends.v1"
    var enterSends by remember(workspace) { mutableStateOf(workspace && SkinPreferenceBackend.read(enterPref) != "off") }
    val focusManager = LocalFocusManager.current
    val attachmentFocus = remember { FocusRequester() }
    val editorFocus = remember { FocusRequester() }
    val queueFocus = remember { FocusRequester() }
    val sendFocus = remember { FocusRequester() }
    val focusNewDraft = LocalRequestComposerFocus.current
    LaunchedEffect(state, focusNewDraft, enabled) {
        if (enabled && focusNewDraft?.invoke(state.sessionId) == true) editorFocus.requestFocus()
    }
    var editor by remember(state) { mutableStateOf(TextFieldValue(state.draft, TextRange(state.draft.length))) }
    // Only rebase on a real external change (e.g. successful send), never on a cursor
    // move or composition update. Rebuilding TextFieldValue on every key loses IME state.
    val field = if (editor.text == state.draft) editor else TextFieldValue(state.draft, TextRange(state.draft.length))
    // The send slot stays a stop action throughout streaming. Queueing is separate,
    // available only in a real, ready desktop/web session, never in a fixture.
    val queueVisible = workspace && state.isRealSource && state.isStreaming && state.phase == ChatPhase.Ready
    val queueEnabled = queueVisible && textEnabled && field.composition == null && !blocked && state.canSend
    LaunchedEffect(field.text) { if (editor.text != state.draft) editor = field }
    var advanced by remember(state) { mutableStateOf(false) }
    var choosingModel by remember(state) { mutableStateOf(false) }
    var showingUsage by remember(state) { mutableStateOf(false) }
    val client = LocalWorkspaceSession.current?.client
    LaunchedEffect(state, client, enabled, state.phase) {
        if (workspace && enabled && client != null && state.phase == ChatPhase.Ready) state.models?.watch()
    }
    var modelRequest by remember(state) { mutableStateOf(0) }
    fun openModels() {
        if (miuix) {
            modelRequest++
            return
        }
        advanced = true
        choosingModel = true
        showingUsage = false
    }
    fun openUsage() {
        advanced = true
        choosingModel = false
        showingUsage = true
    }
    var inputFocused by remember(state.sessionId) { mutableStateOf(false) }
    GuardInboundRoute {
        inputFocused || editor.composition != null || choosingModel || uploads?.preparing != null
    }
    val panelShape = RoundedCornerShape(VadeDesign.radii.xl)

    // 全局快捷键（⌘/Ctrl+N、⌘/Ctrl+1..4 …）在输入框聚焦时必须让路：焦点在文字里，
    // 这些组合键属于输入法 / 文本编辑。注册表由组合根读，见 `vade.ui.app.InputFocus`。
    TrackTextInputFocus(inputFocused)
    if (inputFocused) LocalComposerImeGuard.current?.invoke()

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
        if (outbox != null) {
            val hint = when {
                outbox.observed?.writable == false -> "当前连接没有发送权限。"
                outbox.full -> "待发文本已达 20 条，请先处理待发内容。"
                offline && (state.staged.isNotEmpty() || state.draftQuote != null) -> "附件和引用请在重连后发送。"
                pending || offline -> "仅暂存本次打开期间的文本。重连后按序补发，切换会话暂停，关闭或换配对将清空。"
                else -> null
            }
            if (hint != null) DsText(hint, color = colors.textSecondary, style = VadeDesign.typography.caption)
        }
        // 行形态 11 · 队列条：每条排队回合一行，取消按钮逐个生效。
        state.quoteCheckNotice?.let { status ->
            if (state.quoteNeedsReopen) DsText(status, style = VadeDesign.typography.caption, color = colors.primary)
            else QuoteBar(quoted = status, changed = false, onClear = state::cancelQuote)
        }
        state.draftQuote?.let { quote ->
            // Structured quote is not user-editable draft text and never sent as a fake prefix.
            QuoteBar(quoted = quote.text, changed = quote.changed, onClear = state::cancelQuote)
        }
        if (state.queue.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(VadeDesign.radii.md))
                    .background(colors.primary.copy(alpha = 0.06f))
                    .heightIn(max = 144.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = VadeDesign.spacing.space8, vertical = VadeDesign.spacing.space4),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                state.queue.forEachIndexed { index, turn ->
                    // A peer's pending turns are not in the local cancellable list.
                    QueuedTurnRow(state, turn, position = turn.queuePos.takeIf { it > 0 } ?: (index + 1))
                }
            }
        }

        // 行形态 9 · 已暂存附件（上传进度 / 失败重试 / 取消）。
        if (state.staged.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
            ) {
                state.staged.forEach { staged ->
                    val id = staged.uploadId ?: staged.attachment.fileId
                    key(id) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (workspace && state.staged.size > 1) AttachmentHandle(state, id)
                            UploadProgressRow(
                                staged = staged,
                                serverThumbnail = freshUploadThumbnail(state, staged),
                                modifier = Modifier.width(230.dp),
                                onCancel = {
                                    staged.uploadId?.let { state.cancelUpload(it) }
                                        ?: state.removeStaged(staged.attachment.fileId)
                                },
                                onRetry = when {
                                    staged.requiresSelection -> null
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
                }
            }
        }
        val review = state.visionReview
        if (workspace && review != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                DsText(review.name, style = VadeDesign.typography.caption, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = colors.onSurface)
                DsText(review.prompt, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = VadeDesign.typography.caption, color = colors.textSecondary)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    val canAct = enabled && state.canStageFiles && !picking
                    DsText("切换模型", Modifier.clickable(enabled = canAct, role = Role.Button,
                        onClick = ::openModels).padding(12.dp), style = VadeDesign.typography.caption, color = colors.primary)
                    if (review.asFileAllowed || review.canResume) DsText(
                        review.button, Modifier.clickable(enabled = canAct, role = Role.Button) {
                            state.resolveVision(review, asFile = review.asFileAllowed)
                        }.padding(12.dp), style = VadeDesign.typography.caption, color = colors.primary,
                    )
                    DsText("移除图片", Modifier.clickable(enabled = canAct, role = Role.Button) {
                        state.cancelUpload(review.uploadId)
                    }.padding(12.dp), style = VadeDesign.typography.caption, color = colors.danger)
                }
            }
        } else if (workspace && state.unknownVision) {
            DsText("图片能力未知，将由服务端判断。", Modifier.padding(horizontal = 10.dp),
                style = VadeDesign.typography.caption, color = colors.textSecondary)
        }
        if (workspace && review == null && state.models?.snapshot?.unavailable == true && !choosingModel) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                DsText("当前模型不可用，发送前请切换模型。", Modifier.weight(1f),
                    style = VadeDesign.typography.caption, color = colors.danger)
                DsText("切换模型", Modifier.clickable(enabled = enabled, role = Role.Button, onClick = ::openModels)
                    .padding(12.dp), style = VadeDesign.typography.caption, color = colors.primary)
            }
        }
        if (workspace && !showingUsage) UsageHint(state.sessionId, ::openUsage)
        ComposerBudgetHint(state.draftBudget)
        val attachmentNotice = when {
            state.currentInput != null -> "请先回答当前问题，再继续发送消息。"
            uploads?.preparing != null -> uploads.preparing
            uploads?.failure != null -> uploads.failure
            state.staged.any { it.requiresSelection } -> "草稿文件需要重新上传。请移除对应条目后重新选择。"
            state.staged.any { it.isUploadFailed() } -> "附件上传失败。请重试或移除后再发送。"
            state.staged.any { it.attachment.mime.startsWith("image/") } -> "图片已压缩，原图未保留。"
            else -> null
        }
        if (attachmentNotice != null) {
            val failed = uploads?.failure != null
            Row(
                Modifier.fillMaxWidth().then(if (failed) Modifier
                    .border(1.dp, colors.danger, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DsText(
                    text = attachmentNotice, style = VadeDesign.typography.caption,
                    color = if (failed) colors.danger else colors.textSecondary,
                    modifier = Modifier.weight(1f).heightIn(max = 100.dp)
                        .verticalScroll(rememberScrollState())
                        .semantics { liveRegion = if (failed) LiveRegionMode.Assertive else LiveRegionMode.Polite },
                )
                if (failed && uploads != null) {
                    if (canAdd) DsText(
                        text = "换一个", color = colors.primary, style = VadeDesign.typography.caption,
                        modifier = Modifier.clickable(role = Role.Button) { uploads.select() }.padding(12.dp),
                    )
                    ChatIconAction(VadeIcons.Close, "关闭提示", uploads::dismissFailure, size = 44.dp)
                }
            }
        }

        @Composable
        fun TurnActions() {
            if (queueVisible) {
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(VadeDesign.radii.full))
                        .background(if (queueEnabled) colors.primary else colors.surfaceElevated)
                        .focusRequester(queueFocus)
                        .focusProperties { previous = editorFocus; next = sendFocus }
                        .workspaceFocusRing()
                        .clickable(enabled = queueEnabled, role = Role.Button) {
                            // A stale click must never turn into a stop or a different action.
                            if (state.isStreaming && state.phase == ChatPhase.Ready &&
                                state.currentInput == null && state.canSend && !blocked
                            ) send()
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    DsText(
                        "排队发送", style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1, color = if (queueEnabled) colors.onPrimary else colors.textDisabled,
                    )
                }
            }
            Spacer(Modifier.width(VadeDesign.spacing.space12))
            SendOrStop(
                streaming = state.isStreaming,
                enabled = if (state.isStreaming) enabled && outbox?.observed?.writable != false
                    else textEnabled && field.composition == null && !blocked && state.canSend,
                modifier = Modifier.focusRequester(sendFocus)
                    .focusProperties { if (workspace) previous = if (queueEnabled) queueFocus else editorFocus }
                    .workspaceFocusRing(),
                progress = if (workspace && finished < state.staged.size) "$finished/${state.staged.size}" else null,
                onSend = {
                    if (state.isStreaming) {
                        if (enabled && outbox?.observed?.writable != false) state.stop()
                    } else if (!blocked && field.composition == null) send()
                },
            )
        }
        Row(verticalAlignment = Alignment.Bottom) {
            GlassSurface(
                modifier = Modifier.weight(1f),
                shape = if (miuix) RoundedCornerShape(22.dp) else panelShape,
                tint = colors.surface.copy(alpha = VadeDesign.glass.tintAlpha),
                contentPadding = PaddingValues(
                    start = VadeDesign.spacing.space8,
                    end = VadeDesign.spacing.space8,
                    top = VadeDesign.spacing.space8,
                    bottom = VadeDesign.spacing.space8,
                ),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4)) {
                    val inputModifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 24.dp, max = if (workspace) 240.dp else 132.dp)
                        .semantics { contentDescription = "输入消息" }
                        .focusRequester(editorFocus)
                        .focusProperties {
                            if (workspace && canAdd) previous = attachmentFocus
                            if (queueEnabled) next = queueFocus
                            else if (workspace && ((state.canSend && !blocked) || state.isStreaming)) next = sendFocus
                        }
                        .workspaceFocusRing()
                        .onFocusChanged {
                            if (inputFocused && !it.isFocused) state.flushDraft()
                            inputFocused = it.isFocused
                        }
                        .onPreviewKeyEvent { event ->
                            // A multiline BasicTextField otherwise inserts a TAB in the draft.
                            if (workspace && event.type == KeyEventType.KeyDown && event.key == Key.Tab &&
                                !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed &&
                                field.composition == null
                            ) {
                                focusManager.moveFocus(if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                                true
                            } else if (event.type == KeyEventType.KeyDown && event.key == Key.V &&
                                (event.isCtrlPressed || event.isMetaPressed) && !event.isAltPressed &&
                                !event.isShiftPressed && field.composition == null && uploads?.pasteImage() == true
                            ) true
                            else handleComposerKey(
                                event, state, textEnabled, enterSends, field.composition != null, blocked,
                                allowQueue = workspace, send = ::send,
                            )
                        }
                    if (miuix) {
                        top.yukonga.miuix.kmp.basic.TextField(
                            value = field, enabled = textEnabled,
                            onValueChange = {
                                editor = it
                                if (it.text != state.draft) state.updateDraft(it.text)
                            },
                            modifier = inputModifier,
                            insideMargin = androidx.compose.ui.unit.DpSize(12.dp, 10.dp),
                            label = if (offline) "输入待发文本" else "输入消息",
                            cornerRadius = 15.dp, maxLines = if (expanded) 8 else 2,
                        )
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        ChatIconAction(
                            vector = VadeIcons.Attach,
                            contentDescription = "添加附件",
                            enabled = enabled && canAdd,
                            onClick = {
                                if (!state.isRealSource) {
                                    state.stageUpload(ChatFixtures.nextPending(state.staged.size))
                                } else if (uploads != null && !picking) {
                                    uploads.select()
                                }
                            },
                            modifier = Modifier.focusRequester(attachmentFocus)
                                .focusProperties { if (workspace) next = editorFocus }
                                .workspaceFocusRing(),
                            tint = colors.textSecondary,
                            size = if (workspace) 44.dp else 40.dp,
                            iconSize = 20.dp,
                        )
                        Spacer(Modifier.width(VadeDesign.spacing.space4))
                        if (miuix) {
                            MiuixSessionModelControls(state, enabled, Modifier.weight(1f), modelRequest)
                        } else {
                            Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                                if (state.draft.isEmpty()) {
                                    DsText(
                                        text = if (offline) "输入待发文本…" else if (enabled) "输入消息…" else "未连接，暂时不能发送",
                                        style = VadeDesign.typography.body,
                                        color = colors.textDisabled,
                                    )
                                }
                                BasicTextField(
                                    value = field,
                                    onValueChange = {
                                        editor = it
                                        if (it.text != state.draft) state.updateDraft(it.text)
                                    },
                                    enabled = textEnabled,
                                    textStyle = VadeDesign.typography.body.copy(
                                        color = if (textEnabled) colors.onSurface else colors.textDisabled,
                                    ),
                                    cursorBrush = SolidColor(colors.primary),
                                    maxLines = if (workspace) 10 else 6,
                                    modifier = inputModifier,
                                )
                            }
                        }
                        ChatIconAction(
                            vector = VadeIcons.PageSettings,
                            contentDescription = if (advanced) "收起高级参数" else "展开高级参数",
                            enabled = enabled,
                            onClick = { advanced = !advanced; choosingModel = false; showingUsage = false },
                            modifier = Modifier.workspaceFocusRing(),
                            tint = if (advanced) colors.primary else colors.textSecondary,
                            size = if (workspace) 44.dp else 40.dp,
                            iconSize = 20.dp,
                        )
                        if (miuix && !queueVisible) TurnActions()
                    }
                    if (miuix && queueVisible) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically) { TurnActions() }
                    }
                    if (miuix && (expanded || '\n' in field.text)) top.yukonga.miuix.kmp.basic.TextButton(
                        text = if (expanded) "收起输入框" else "展开输入框",
                        onClick = { expanded = !expanded }, minHeight = 40.dp,
                    )
                    if (advanced) {
                        if (workspace) {
                            DsText(
                                if (enterSends) "Enter 发送 · Shift+Enter 换行" else "Enter 换行 · Ctrl/Cmd+Enter 发送",
                                style = VadeDesign.typography.caption, color = colors.primary,
                                modifier = Modifier.fillMaxWidth().workspaceFocusRing()
                                    .clickable(role = Role.Button, onClickLabel = "切换发送快捷键") {
                                        enterSends = !enterSends
                                        SkinPreferenceBackend.write(enterPref, if (enterSends) "on" else "off")
                                    }.padding(12.dp),
                            )
                        }
                        if (workspace && state.isRealSource) {
                            if (showingUsage) SessionUsagePanel(state.sessionId) { showingUsage = false }
                            else WorkspaceSessionTools(state, enabled && !picking && !pending, choosingModel, ::openUsage) {
                                choosingModel = it
                            }
                        }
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
                                        text = if (workspace) "可选择多个文件、拖入文件或粘贴截图。" else state.sendHint,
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
            if (!miuix) TurnActions()
        }
    }
}

/** An immutable, separately cancellable snapshot; render it only as plain text. */
@Composable
private fun QuoteBar(quoted: String, changed: Boolean, onClear: () -> Unit) {
    val colors = VadeDesign.colors
    val preview = quoted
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
                text = if (changed) "引用 · 原消息已变更" else "引用这条消息",
                style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.Medium),
                color = colors.primary,
                maxLines = 1,
            )
            if (preview.isNotEmpty()) {
                DsText(
                    text = preview,
                    style = VadeDesign.typography.micro,
                    color = colors.textSecondary,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ChatIconAction(
            vector = VadeIcons.Close,
            contentDescription = "取消引用",
            onClick = onClear,
            size = 44.dp,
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
    modifier: Modifier = Modifier,
    progress: String? = null,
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
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        top.yukonga.miuix.kmp.basic.IconButton(
            onClick = onSend, enabled = enabled, backgroundColor = fill,
            minWidth = 48.dp, minHeight = 48.dp, cornerRadius = 24.dp, modifier = modifier,
        ) {
            if (!streaming && progress != null) DsText(progress, style = VadeDesign.typography.caption)
            else VadeIcon(if (streaming) VadeIcons.Stop else VadeIcons.Send,
                if (streaming) "停止生成" else "发送", size = 22.dp, tint = iconTint)
        }
        return
    }
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onSend,
            )
            .pressScale(interaction, enabled = enabled),
        contentAlignment = Alignment.Center,
    ) {
        if (!streaming && progress != null) {
            DsText(progress, style = VadeDesign.typography.caption, color = colors.textSecondary,
                modifier = Modifier.semantics { contentDescription = "附件已就绪 $progress，等待其余附件" })
        } else VadeIcon(
            vector = if (streaming) VadeIcons.Stop else VadeIcons.Send,
            contentDescription = if (streaming) "停止生成" else "发送",
            size = 22.dp,
            tint = iconTint,
        )
    }
}

/** FR-8.36: the IME owns composition keys. Never submit only a subset of a draft. */
internal fun handleComposerKey(
    event: KeyEvent, state: ChatState, enabled: Boolean,
    enterSends: Boolean = false, composing: Boolean = false, blocked: Boolean = false,
    allowQueue: Boolean = false, send: () -> Unit = { state.submit() },
): Boolean {
    if (!enabled || composing || event.type != KeyEventType.KeyDown) return false
    if (event.key != Key.Enter && event.key != Key.NumPadEnter) return false
    if (event.isAltPressed || event.isShiftPressed) return false
    if (!enterSends && !event.isMetaPressed && !event.isCtrlPressed) return false
    val mayQueue = allowQueue && state.isRealSource && state.phase == ChatPhase.Ready
    if (!blocked && state.canSend && state.currentInput == null && (!state.isStreaming || mayQueue)) send()
    return true
}

@Composable
internal fun ComposerBudgetHint(budget: ComposerBudget?) {
    if (budget == null) return
    DsText(
        text = budget.hint,
        style = VadeDesign.typography.caption,
        color = if (budget.overLimit) VadeDesign.colors.danger else VadeDesign.colors.textSecondary,
        modifier = Modifier.fillMaxWidth().semantics {
            // Announce the threshold once rather than interrupting every keystroke.
            stateDescription = if (budget.overLimit) "超过单条消息上限" else "接近单条消息上限"
        },
    )
}
