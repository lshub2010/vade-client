package vade.android.features.chat

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import top.yukonga.miuix.kmp.theme.LocalContentColor
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults as MiuixTextFieldDefaults
import vade.android.design.components.VadeAction
import vade.android.design.glass.vadeGlass
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.components.VadeChoice
import vade.android.design.tokens.VadeDesign
import vade.android.integration.VadeConnection
import vade.ui.app.BackPage
import vade.ui.app.LocalAppBackStack
import vade.ui.chat.*
import vade.ui.navigation.GuardInboundRoute
import vade.ui.icon.VadeIcons

@Composable
internal fun ChatField(
    text: String,
    label: String,
    change: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    send: (() -> Unit)? = null,
) {
    val t = VadeDesign.tokens
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    GuardInboundRoute { value.composition != null }
    val current = if (value.text == text) value else TextFieldValue(text, TextRange(text.length))
    val enter = remember { ComposerEnter() }
    SideEffect {
        if (value.text != text) {
            enter.invalidate()
            value = current
        }
    }
    MiuixTextField(
        value = current,
        enabled = enabled,
        onValueChange = { next: TextFieldValue ->
            if (next != value) enter.invalidate()
            value = next
            if (next.text != text) change(next.text)
        },
        modifier = modifier.fillMaxWidth().onFocusChanged {
            if (!it.hasFocus) enter.invalidate()
        }.onPreviewKeyEvent { event ->
            if (event.key != Key.Enter || send == null ||
                (event.type != KeyEventType.KeyDown && event.type != KeyEventType.KeyUp)
            ) return@onPreviewKeyEvent false
            val native = event.nativeKeyEvent
            when (enter.key(
                time = native.downTime, device = native.deviceId,
                down = event.type == KeyEventType.KeyDown, repeated = native.repeatCount > 0,
                shortcut = enabled && (event.isCtrlPressed || event.isMetaPressed) && !event.isShiftPressed,
                composing = value.composition != null || current.composition != null || value.text != text,
                cancelled = native.isCanceled,
            )) {
                EnterAction.Pass -> false
                EnterAction.Consume -> true
                EnterAction.Submit -> { send(); true }
            }
        },
        insideMargin = DpSize(t.spacing.space12, t.spacing.space12),
        label = label,
        useLabelAsPlaceholder = true,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(t.colors.accent),
        maxLines = 6,
        textStyle = t.typography.body.copy(color = t.colors.textPrimary),
        colors = MiuixTextFieldDefaults.textFieldColors(
            backgroundColor = Color.Transparent,
            labelColor = t.colors.textSecondary,
            borderColor = Color.Transparent,
        ),
        cornerRadius = t.radii.md,
    )
}

@Composable
internal fun ChatComposer(
    chat: ChatState, connection: VadeConnection, ready: Boolean, modifier: Modifier,
    answer: (@Composable () -> Unit)?, onSent: () -> Unit, actions: ConversationActions,
) {
    val t = VadeDesign.tokens
    if (chat.sessionClosed || chat.closeNeedsReload) {
        val retry = rememberCoroutineScope()
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (chat.sessionClosed) "会话已结束 · 仅可查看" else "结束结果未确认",
                    color = t.colors.textPrimary, style = t.typography.body)
                if (chat.draft.isNotBlank()) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text("未发送草稿：${chat.draft}", maxLines = 2, color = t.colors.textSecondary, style = t.typography.caption)
                    }
                }
            }
            if (chat.closeNeedsReload) ChatButton("重新载入", enabled = connection.connected) {
                retry.launch { chat.loadHistory() }
            }
            ExportMenu(chat, actions)
        }
        return
    }
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keepFocus = preference("KeepComposerFocus", true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = connection.client
    val models = chat.models
    val selection = models?.snapshot
    val model = selection?.current
    val switching = models?.changing == true
    var focused by remember { mutableStateOf(false) }
    var savingEdit by remember { mutableStateOf(false) }
    var showModels by remember(client, chat) { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    val editing = chat.editingId != null
    val draft = if (editing) chat.editDraft else chat.draft
    var checking by remember { mutableIntStateOf(0) }
    val uploads = composerUploads(chat.staged.map { it.attachment.state }, checking, editing)
    val unsentFiles = uploads.blocked
    val streaming = chat.streamingTickerKey
    val count = remember(draft) { draft.codePointCount(0, draft.length) }
    val outbox = actions.outbox
    val offline = chat.allowsChanges && !connection.connected && chat.phase == ChatPhase.Ready && !editing && chat.quoteCheckNotice == null && chat.draftQuote == null &&
        chat.staged.isEmpty() && outbox.hasSpace && !connection.busy
    var pendingOffline by remember { mutableStateOf<String?>(null) }
    GuardInboundRoute { focused || savingEdit || showModels || showQueue || checking != 0 || pendingOffline != null }
    val awaitingInput = chat.currentInput != null
    val valid = chat.quoteCheckNotice == null && !awaitingInput && (editing || chat.draftQuote == null || chat.quoteSupported) &&
        canSendDraft((ready && outbox.entries.isEmpty() && !outbox.draining) || offline, switching || savingEdit,
        if (editing) chat.canConfirmEdit else chat.canSend, count, unsentFiles)
    val canCancelEdit = editing && !savingEdit
    // Use the shell's return order so an open panel closes before a draft is discarded.
    if (LocalAppBackStack.current != null) {
        BackPage(enabled = canCancelEdit) { chat.cancelEdit() }
    } else {
        BackHandler(enabled = canCancelEdit) { chat.cancelEdit() }
    }
    LaunchedEffect(client, chat, chat.phase) {
        if (client != null && chat.phase == ChatPhase.Ready) models?.watch()
    }
    LaunchedEffect(chat.lastNotice) {
        chat.lastNotice?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
    LaunchedEffect(chat.editingId, chat.draftQuote) {
        if (!awaitingInput && (editing || chat.draftQuote != null)) requester.requestFocus()
    }
    fun complete() {
        if (keepFocus) requester.requestFocus() else focus.clearFocus()
        onSent()
    }
    fun send() {
        if (!valid || savingEdit) return
        if (offline) {
            pendingOffline = draft
            return
        }
        if (!connection.connected || outbox.entries.isNotEmpty() || outbox.draining) return
        if (editing) {
            savingEdit = true
            scope.launch {
                try { if (chat.confirmEdit()) complete() } finally { savingEdit = false }
            }
            return
        }
        val readyFiles = chat.staged.filter { it.attachment.state == AttachmentState.Uploaded }
        if (chat.submit() != null) {
            readyFiles.mapNotNull { it.pending }.forEach(connection.attachments::release)
            complete()
        }
    }
    Column(
        modifier.vadeGlass(
            shape = RoundedCornerShape(t.radii.xl),
            borderColor = if (focused) t.colors.accent else t.colors.border,
            borderWidth = if (focused) t.metrics.strokeBold else t.metrics.strokeHairline,
            tintAlpha = t.glass.composerAlpha,
        ).padding(t.spacing.space4),
    ) {
        // Pin the deferred request beside the editor, outside the queue/attachment scroll.
        Row(Modifier.fillMaxWidth().weight(1f, fill = false), verticalAlignment = Alignment.Bottom) {
            answer?.invoke()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
                if (editing) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("编辑并重新发送", Modifier.weight(1f).padding(start = t.spacing.space12), style = t.typography.caption)
                        VadeLiquidButton(enabled = !savingEdit, onClick = chat::cancelEdit) { Text("取消编辑") }
                    }
                } else {
                    chat.quoteCheckNotice?.let { status ->
                        Row(Modifier.fillMaxWidth().padding(start = t.spacing.space12),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(status, Modifier.weight(1f), style = t.typography.caption, color = t.colors.accent)
                            if (!chat.quoteNeedsReopen) VadeAction(VadeIcons.Close, "取消引用") { chat.cancelQuote() }
                        }
                    }
                    chat.draftQuote?.let { quote ->
                        Row(Modifier.fillMaxWidth().padding(start = t.spacing.space12),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(when {
                                    !ready || !chat.quoteSupported -> "等待连接确认引用支持"
                                    quote.changed -> "引用 · 原消息已变更"
                                    else -> "引用"
                                }, style = t.typography.caption, color = t.colors.accent)
                                Text(quote.text, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                    style = t.typography.body, color = t.colors.textSecondary)
                            }
                            VadeAction(VadeIcons.Close, "取消引用") { chat.cancelQuote() }
                        }
                    }
                    val review = chat.visionReview
                    if (review != null) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = t.spacing.space12)) {
                            Text(review.name, style = t.typography.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(review.prompt, style = t.typography.caption, color = t.colors.textSecondary)
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                                val canAct = ready && !switching && checking == 0
                                ChatButton("切换模型", enabled = canAct) { showModels = true }
                                if (review.asFileAllowed || review.canResume) ChatButton(review.button, enabled = canAct) {
                                    chat.resolveVision(review, asFile = review.asFileAllowed)
                                }
                                ChatButton("移除图片", enabled = canAct) {
                                    val pick = chat.staged.firstOrNull { it.uploadId == review.uploadId }?.pending
                                    if (chat.cancelUpload(review.uploadId)) pick?.let(connection.attachments::release)
                                }
                            }
                        }
                    } else if (chat.unknownVision) {
                        Text("图片能力未知，将由服务端判断。", Modifier.padding(start = t.spacing.space12),
                            style = t.typography.caption, color = t.colors.textSecondary)
                    } else if (selection?.unavailable == true) {
                        Row(Modifier.fillMaxWidth().padding(start = t.spacing.space12),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("当前模型不可用", Modifier.weight(1f), style = t.typography.caption, color = t.colors.danger)
                            ChatButton("切换模型", enabled = ready && !switching) { showModels = true }
                        }
                    }
                    if (checking > 0) Text("正在检查 $checking 个附件", style = t.typography.caption,
                        modifier = Modifier.padding(horizontal = t.spacing.space12))
                    if (chat.staged.any { it.attachment.state == AttachmentState.Failed }) {
                        val hint = if (chat.staged.any { it.requiresSelection })
                            "草稿附件需要重新上传，请移除后重新选择" else "请重试或移除上传失败的附件"
                        Text(hint, style = t.typography.caption, color = t.colors.danger,
                            modifier = Modifier.padding(horizontal = t.spacing.space12))
                    }
                    UploadStrip(chat, connection)
                    if (chat.queue.isNotEmpty()) {
                        VadeLiquidButton(selected = showQueue, onClick = { showQueue = !showQueue }) {
                            Text("排队中 · ${chat.queue.size} 条")
                            Icon(if (showQueue) VadeIcons.ChevronDown else VadeIcons.ChevronRight, null)
                        }
                        if (showQueue && chat.queue.size > 1) {
                            VadeLiquidButton(enabled = ready && chat.queue.all { !it.turnId.isNullOrBlank() }, onClick = {
                                chat.queue.toList().forEach { chat.cancelQueued(it.clientMsgId) }
                            }) { Text("全部取消排队") }
                        }
                        if (showQueue) chat.queue.forEach { queued ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(queued.text.ifBlank { "附件" }, Modifier.weight(1f).padding(start = t.spacing.space12),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = t.typography.caption)
                                VadeLiquidButton(enabled = ready && !queued.turnId.isNullOrBlank(),
                                    onClick = { chat.cancelQueued(queued.clientMsgId) }) { Text("取消排队") }
                            }
                        }
                    }
                }
                if (count >= MAX_TEXT - 2000) {
                    Text(if (count <= MAX_TEXT) "$count / $MAX_TEXT" else
                        "$count / $MAX_TEXT · 请拆分为 ${1 + (count - 1) / MAX_TEXT} 条或更多消息", Modifier.padding(horizontal = t.spacing.space12),
                        style = t.typography.caption,
                        color = if (count > MAX_TEXT) t.colors.danger else t.colors.textSecondary)
                }
                ChatField(
                    draft, when {
                        awaitingInput -> "请先回答或取消输入请求"
                        offline -> "离线草稿 · 可加入待发"
                        !connection.connected -> "离线草稿"
                        outbox.entries.isNotEmpty() -> "请先处理待发消息"
                        editing -> "修改消息"
                        streaming -> "添加到队列"
                        else -> "输入消息"
                    },
                    if (editing) chat::updateEditDraft else chat::updateDraft,
                    Modifier.focusRequester(requester).onFocusChanged {
                        if (focused && !it.hasFocus && !editing) chat.flushDraft()
                        focused = it.hasFocus
                    }.onPreviewKeyEvent {
                        if (editing && it.key == Key.Escape) {
                            if (it.type == KeyEventType.KeyDown && !savingEdit) chat.cancelEdit()
                            true
                        } else false
                    },
                    enabled = !savingEdit && !awaitingInput,
                ) { send() }
            }
        }
        val speech = if (!editing && !streaming && !awaitingInput) rememberSpeechAction(chat, requester) else null
        val showSend = !streaming || draft.isNotBlank() || chat.canSend || uploads.progress != null
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            val room = if (uploads.progress == null) maxWidth else
                maxWidth - t.spacing.space24 * (scale - 1f).coerceAtLeast(0f)
            val tools = t.composerTools(room, scale,
                hasSpeech = speech != null, stopAndSend = streaming && showSend)
            val arrangement = Arrangement.spacedBy(t.composerGap(room, scale, tools, streaming && showSend))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = arrangement, verticalAlignment = Alignment.CenterVertically) {
                val strip = if (tools.scrollTools) Modifier.horizontalScroll(rememberScrollState()) else Modifier
                Row(Modifier.weight(1f).then(strip), horizontalArrangement = arrangement, verticalAlignment = Alignment.CenterVertically) {
                    AttachmentMenu(chat, connection, ready && !editing && !awaitingInput && checking == 0) { checking = it }
                    val name = model?.displayName?.ifBlank { null } ?: selection?.id ?: "模型"
                    val pill = if (tools.scrollTools) Modifier.size(t.metrics.touchTargetMin) else Modifier.weight(1f)
                    VadeLiquidButton(
                        onClick = { showModels = true },
                        selected = showModels,
                        modifier = pill.height(t.metrics.touchTargetMin).semantics {
                            contentDescription = if (tools.showModelName) "显示模型选项" else "显示模型选项，$name"
                        },
                        enabled = models != null && client != null && !switching,
                    ) {
                        val ink = if (showModels) t.colors.onAccent else t.colors.textSecondary
                        if (tools.showModelName) {
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false),
                                color = ink, style = t.typography.caption)
                            Icon(VadeIcons.ChevronDown, null, Modifier.size(t.metrics.iconSm), tint = ink)
                        } else Icon(VadeIcons.Model, null, Modifier.size(t.metrics.iconMd), tint = ink)
                    }
                    ExportMenu(chat, actions, speech = if (tools.inlineSpeech) null else speech)
                    if (tools.inlineSpeech && speech != null) VadeAction(VadeIcons.Mic, "本机语音输入", onClick = speech)
                }
                if (streaming) {
                    VadeLiquidButton(
                        onClick = { chat.stop() }, enabled = ready, modifier = Modifier.size(t.metrics.touchTargetMin),
                    ) {
                        Icon(VadeIcons.Stop, "停止生成", tint = t.colors.danger)
                    }
                }
                if (uploads.progress != null) {
                    VadeLiquidButton(onClick = {}, enabled = false, primary = true) {
                        Text(uploads.progress, Modifier.clearAndSetSemantics {
                            contentDescription = "附件已上传 ${uploads.progress}，暂不能发送"
                        }, style = t.typography.caption, color = LocalContentColor.current, maxLines = 1)
                    }
                } else if (showSend) {
                    VadeLiquidButton(
                        onClick = { send() }, enabled = valid, primary = true,
                        modifier = Modifier.size(t.metrics.touchTargetMin),
                    ) {
                        Icon(if (offline) VadeIcons.Waiting else VadeIcons.Send, when {
                            offline -> "加入离线待发"
                            editing -> "保存并重新发送"
                            unsentFiles -> "附件尚未就绪"
                            streaming -> "加入队列"
                            else -> "发送"
                        })
                    }
                }
            }
        }
    }
    pendingOffline?.let { text ->
        ChatDialog(
            title = "重连后发送？",
            dismiss = { pendingOffline = null },
            body = {
                Text("本次连接恢复且打开此会话时，将按顺序自动发送。待发消息仅保存在内存，关闭应用或切换配对后会丢失。")
                Text(text, maxLines = 4, overflow = TextOverflow.Ellipsis, style = t.typography.caption)
                if (!offline) Text("连接状态已改变，请返回输入框核对。")
            },
            actions = {
                ChatButton("取消") { pendingOffline = null }
                ChatButton("加入待发", enabled = offline && text == chat.draft, primary = true) {
                    pendingOffline = null
                    if (!connection.connected && !connection.busy && !chat.isDisposed && text == chat.draft &&
                        chat.staged.isEmpty() && chat.quoteCheckNotice == null && chat.draftQuote == null && outbox.queueText(text)) {
                        chat.updateDraft("")
                        complete()
                    }
                }
            },
        )
    }
    if (showModels && models != null) {
        var filter by remember(client, chat) { mutableStateOf(SessionModelFilter.All) }
        LaunchedEffect(client, chat) { models.refresh() }
        fun select(id: String?) {
            if (client == null || !ready || !models.canChoose) return
            scope.launch {
                if (models.select(id) {
                        chat.allowsChanges && chat.phase == ChatPhase.Ready && connection.client === client
                    }) {
                    chat.recheckImagesAfterModelChange()
                    showModels = false
                    Toast.makeText(context, "已更新会话模型，下轮生效。", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val allowSwitch = client != null && ready && models.canChoose
        ChatDialog(
            title = "会话模型",
            dismiss = { showModels = false },
            body = {
                if (models.loading || switching) LinearProgressIndicator(Modifier.fillMaxWidth())
                models.failure?.let {
                    Text(it, style = t.typography.body, color = if (models.readOnly) t.colors.textSecondary else t.colors.danger)
                }
                if (selection != null) {
                    Text(selection.label, style = t.typography.caption, color = t.colors.textSecondary)
                    selection.choice.globalDefault?.let {
                        Text("全局配置 · $it", style = t.typography.caption, color = t.colors.textSecondary)
                    }
                    VadeChoice("跟随服务端默认模型", enabled = allowSwitch && selection.canSelect(null),
                        selected = selection.overrideId == null) { select(null) }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                        SessionModelFilter.entries.forEach { item ->
                            VadeChoice(item.label, selected = item == filter) { filter = item }
                        }
                    }
                    val visible = selection.entries.filter(filter::matches)
                    // One scroll owner (ChatDialog), one opaque Miuix row per model.
                    visible.forEach { entry ->
                        val active = entry.id == selection.overrideId
                        val canSelect = allowSwitch && selection.canSelect(entry.id)
                        BasicComponent(
                            title = entry.displayName?.takeIf { it.isNotBlank() } ?: entry.id,
                            summary = selection.describe(entry),
                            enabled = canSelect, role = Role.RadioButton,
                            modifier = Modifier.fillMaxWidth().heightIn(min = t.metrics.choiceMinHeight).semantics {
                                selected = active
                                if (!canSelect) disabled()
                            },
                            endActions = {
                                if (active) Icon(VadeIcons.Check, "当前模型", tint = t.colors.accent)
                            },
                            insideMargin = PaddingValues(horizontal = t.spacing.space8, vertical = t.spacing.space12),
                            onClick = { if (canSelect) select(entry.id) },
                        )
                    }
                    if (visible.isEmpty()) Text(
                        if (selection.entries.isEmpty()) "暂无可选模型" else "没有符合条件的模型",
                        color = t.colors.textSecondary,
                    )
                }
            },
            actions = {
                if (!models.readOnly) ChatButton(
                    if (models.failure == null) "刷新" else "重试",
                    enabled = !models.loading && !switching,
                ) { scope.launch { models.refresh() } }
                ChatButton("关闭") { showModels = false }
            },
        )
    }
}
