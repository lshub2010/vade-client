package vade.android.features.chat

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults as MiuixTextFieldDefaults
import vade.android.design.components.VadeAction
import vade.android.design.glass.vadeGlass
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.tokens.VadeDesign
import vade.android.features.sessions.sessionFailure
import vade.android.integration.VadeConnection
import vade.ui.chat.*
import vade.ui.icon.VadeIcons
import vade.ui.pages.sessions.FailureKind
import vade.ui.pages.sessions.SessionsState
import vade.ui.protocol.ModelEntry
import vade.ui.protocol.ModelListParams
import vade.ui.protocol.Optional
import vade.ui.protocol.SessionModelGetParams
import vade.ui.protocol.SessionModelSetParams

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
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keepFocus = preference("KeepComposerFocus", true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = connection.client
    var modelId by remember(client) { mutableStateOf<String?>(null) }
    var catalog by remember(client) { mutableStateOf<List<ModelEntry>?>(null) }
    var catalogLoading by remember(client) { mutableStateOf(false) }
    var catalogError by remember(client) { mutableStateOf<SessionsState.Failed?>(null) }
    var switchError by remember(client) { mutableStateOf<SessionsState.Failed?>(null) }
    var focused by remember { mutableStateOf(false) }
    var savingEdit by remember { mutableStateOf(false) }
    var catalogRequest by remember { mutableIntStateOf(0) }
    var showModels by remember(client) { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    var warn by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    val model = catalog?.find { it.id == modelId }
    val editing = chat.editingId != null
    val draft = if (editing) chat.editDraft else chat.draft
    var checking by remember { mutableIntStateOf(0) }
    val uploads = composerUploads(chat.staged.map { it.attachment.state }, checking, editing)
    val unsentFiles = uploads.blocked
    val streaming = chat.streamingTickerKey
    val count = remember(draft) { draft.codePointCount(0, draft.length) }
    val outbox = actions.outbox
    val offline = !connection.connected && chat.phase == ChatPhase.Ready && !editing && chat.quoteCheckNotice == null && chat.draftQuote == null &&
        chat.staged.isEmpty() && outbox.hasSpace && !connection.busy
    var pendingOffline by remember { mutableStateOf<String?>(null) }
    val awaitingInput = chat.currentInput != null
    val valid = chat.quoteCheckNotice == null && !awaitingInput && (editing || chat.draftQuote == null || chat.quoteSupported) &&
        canSendDraft((ready && outbox.entries.isEmpty() && !outbox.draining) || offline, switching || savingEdit,
        if (editing) chat.canConfirmEdit else chat.canSend, count, unsentFiles)
    BackHandler(enabled = editing && !savingEdit) { chat.cancelEdit() }
    LaunchedEffect(client, catalogRequest) {
        if (client != null) {
            launch {
                val info = attempt { client.sessionModelGet(SessionModelGetParams(chat.sessionId)) }
                modelId = info?.effective?.id ?: info?.modelId ?: info?.globalDefault
            }
            catalogLoading = true
            catalogError = null
            try {
                catalog = client.modelList(ModelListParams()).models.orEmpty().filter { it.id.isNotBlank() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                catalogError = sessionFailure(error, "无法读取模型列表")
            } finally {
                catalogLoading = false
            }
        }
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
    fun send(force: Boolean = false) {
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
        if (!force && readyFiles.any { it.part is ContentPart.Image } &&
            model?.inputModalities?.let { "image" !in it } == true
        ) {
            warn = true
            return
        }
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
                    if (checking > 0) Text("正在检查 $checking 个附件", style = t.typography.caption,
                        modifier = Modifier.padding(horizontal = t.spacing.space12))
                    if (chat.staged.any { it.attachment.state == AttachmentState.Failed }) {
                        Text("请重试或移除上传失败的附件", style = t.typography.caption, color = t.colors.danger,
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
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val strip = if (tools.scrollTools) Modifier.horizontalScroll(rememberScrollState()) else Modifier
                Row(Modifier.weight(1f).then(strip), verticalAlignment = Alignment.CenterVertically) {
                    AttachmentMenu(chat, connection, ready && !editing && !awaitingInput && checking == 0) { checking = it }
                    val name = model?.displayName?.ifBlank { null } ?: modelId ?: "模型"
                    val pill = if (tools.scrollTools) Modifier.size(t.metrics.touchTargetMin) else Modifier.weight(1f)
                    VadeLiquidButton(
                        onClick = { switchError = null; showModels = true },
                        selected = showModels,
                        modifier = pill.height(t.metrics.touchTargetMin).semantics {
                            contentDescription = if (tools.showModelName) "显示模型选项" else "显示模型选项，$name"
                        },
                        enabled = client != null && !switching,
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
    ChatDialog(
        title = "此模型不支持图片",
        show = warn,
        dismiss = { warn = false },
        body = { Text("继续发送可能只会读取文字。", style = t.typography.body) },
        actions = {
            ChatButton("切换模型") { warn = false; showModels = true }
            ChatButton("仍然发送", primary = true) { warn = false; send(true) }
        },
    )
    if (showModels) {
        fun select(id: String?) {
            if (client == null || switching) return
            if (switchError?.kind == FailureKind.Unsupported) return
            switching = true
            switchError = null
            scope.launch {
                try {
                    val result = client.sessionModelSet(SessionModelSetParams(
                        chat.sessionId, if (id == null) Optional.Null else Optional.of(id),
                    ))
                    modelId = result.modelId
                    showModels = false
                    catalogRequest++
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    switchError = sessionFailure(error, "无法切换模型")
                } finally { switching = false }
            }
        }
        val allowSwitch = client != null && !switching && switchError?.kind != FailureKind.Unsupported
        ChatDialog(
            title = "会话模型",
            dismiss = { showModels = false },
            body = {
                if (catalogLoading || switching) LinearProgressIndicator(Modifier.fillMaxWidth())
                (switchError ?: catalogError)?.let { failure ->
                    Text(failure.message, style = t.typography.body, color = t.colors.danger)
                }
                ChatButton("使用服务端默认模型", enabled = allowSwitch, selected = modelId == null) { select(null) }
                // One scroll owner (ChatDialog), one opaque Miuix row per model.
                catalog.orEmpty().forEach { entry ->
                    val active = entry.id == modelId
                    val canSelect = allowSwitch && entry.available != false
                    val summary = listOfNotNull(
                        entry.provider, entry.contextWindow?.let { "上下文 $it" } ?: "上下文未知",
                        when (entry.inputModalities?.contains("image")) {
                            true -> "支持图片"
                            false -> "不支持图片"
                            null -> "图片能力未知"
                        },
                        when (entry.supportsTools) {
                            true -> "支持工具"
                            false -> "不支持工具"
                            null -> "工具能力未知"
                        },
                        entry.maxImagesPerTurn?.let { "每轮最多 $it 张" },
                        entry.maxImagePx?.let { "上限 $it 像素" },
                        entry.maxImageBytes?.let { "单图 ≤ ${formatBytes(it)}" },
                        "不可用".takeIf { entry.available == false },
                    ).joinToString(" · ")
                    BasicComponent(
                        title = entry.displayName ?: entry.id,
                        summary = summary.takeIf { it.isNotBlank() },
                        enabled = canSelect, role = Role.RadioButton,
                        modifier = Modifier.fillMaxWidth().semantics {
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
                if (!catalogLoading && catalogError == null && catalog.isNullOrEmpty()) {
                    Text("暂无可选模型", color = t.colors.textSecondary)
                }
            },
            actions = {
                if (catalogError?.retryable != false) {
                    ChatButton(
                        if (catalogError == null) "刷新" else "重试",
                        enabled = !catalogLoading && !switching,
                    ) { catalogRequest++ }
                }
                ChatButton("关闭") { showModels = false }
            },
        )
    }
}
