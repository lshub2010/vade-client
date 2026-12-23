package vade.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.app.WorkspaceButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.app.BackLayer
import vade.ui.app.LocalWorkspaceSession
import vade.ui.app.miuixKeyboardFocusRing
import vade.ui.chat.ChatPhase
import vade.ui.chat.ChatState
import vade.ui.chat.WorkspaceInference
import vade.ui.chat.SessionModelFilter

@Composable
internal fun MiuixSessionModelControls(
    chat: ChatState, connected: Boolean, modifier: Modifier = Modifier, request: Int = 0,
) {
    val source = LocalWorkspaceSession.current
    val paired = LocalWorkspaceOutboxes.current
    val link = source?.connectionState?.collectAsState()?.value
    val client = remember(source, link) { source?.client }
    val owner = client?.catalogOwner?.collectAsState()?.value
    val binding = client?.textAttachment?.collectAsState()?.value?.takeIf { it.sessionId == chat.sessionId }
    val latestConnected by rememberUpdatedState(connected)
    val ready = connected && chat.phase == ChatPhase.Ready
    val mounted = remember(chat, source, client, owner, binding, ready) { mutableStateOf(true) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    val settings = remember(chat, source, paired, client, owner, binding, ready) {
        if (!ready || client == null || owner == null || binding == null || paired?.current(client) != true) null
        else WorkspaceInference(client, owner, binding) {
            mounted.value && latestConnected && source?.client === client && paired.current(client) && chat.allowsChanges &&
                chat.phase == ChatPhase.Ready
        }
    }
    // Observe async server read-only notifications in addition to the negotiated attach bit.
    val readOnly = owner?.readOnly?.collectAsState()?.value == true || binding?.writable != true
    MiuixInferencePicker(settings, readOnly,
        if (!chat.isRealSource) "演示工作区未连接模型服务。"
        else if (!connected) "Core 已断开。"
        else "正在等待 Core 确认会话。", modifier, request,
        onModelChanged = {
            chat.models?.refresh()
            chat.recheckImagesAfterModelChange()
        })
}

@Composable
internal fun MiuixInferencePicker(settings: WorkspaceInference?, readOnly: Boolean, unavailable: String,
    modifier: Modifier = Modifier, request: Int = 0, onModelChanged: suspend () -> Unit = {}): Unit = key(settings) {
    var page by remember { mutableStateOf<String?>(null) }
    val initialRequest = remember { request }
    LaunchedEffect(request) { if (request > initialRequest) page = "model" }
    val scope = rememberCoroutineScope()
    val model = settings?.snapshot
    val effort = settings?.reasoning
    LaunchedEffect(settings) { settings?.refresh() }
    val modelValue = model?.current?.displayName ?: model?.id
    val effortValue = effort?.effort ?: if (effort?.options?.isNotEmpty() == true) "跟随模型" else null
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val compact = maxWidth < 168.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val chip = Modifier.weight(1f, fill = compact)
            InferenceChip("模型", modelValue, chip, compact) { page = "model" }
            InferenceChip("思考强度", effortValue, chip, compact) { page = "effort" }
        }
    }
    if (page != null) {
        val choosingModel = page == "model"
        fun dismiss() { page = null }
        BackLayer(enabled = true, onBack = ::dismiss)
        OverlayDialog(show = true, title = if (choosingModel) "会话模型" else "思考强度",
            onDismissRequest = ::dismiss, renderInRootScaffold = false) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val explanation = when {
                    settings == null -> unavailable
                    settings.busy && model == null -> "正在核对…"
                    choosingModel -> settings.modelNotice
                    else -> settings.effortNotice ?: settings.modelNotice
                }
                if (explanation != null) Text(explanation, style = MiuixTheme.textStyles.body2)
                if (settings != null && readOnly) Text("此会话仅供查看。", style = MiuixTheme.textStyles.footnote1)
                val canWrite = !readOnly && settings?.writable == true
                if (choosingModel && settings != null && model != null) {
                    var filter by remember { mutableStateOf(SessionModelFilter.All) }
                    val visible = model.entries.filter(filter::matches)
                    Text(if (filter == SessionModelFilter.LongContext) "上下文至少 128k" else model.label,
                        style = MiuixTheme.textStyles.footnote1)
                    vade.ui.app.WorkspaceTabs(
                        tabs = SessionModelFilter.entries.map { if (it == SessionModelFilter.LongContext) "长文" else it.label },
                        selectedTabIndex = filter.ordinal,
                        onTabSelected = { filter = SessionModelFilter.entries[it] }, minWidth = 56.dp,
                    )
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 264.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Choice("跟随 Core 默认模型", model.overrideId == null,
                                canWrite && model.canSelect(null)) {
                                scope.launch { if (settings.selectModel(null)) { onModelChanged(); dismiss() } }
                            }
                        }
                        if (visible.isEmpty()) item { Text("没有符合条件的模型。") }
                        items(visible, key = { it.id }) { entry ->
                            // Include the ID when display names collide; never send the translated label.
                            val name = entry.displayName?.takeIf { it.isNotBlank() }
                            val title = if (name == null || name == entry.id) entry.id else "$name · ${entry.id}"
                            Choice(title + if (entry.available == true) "" else " · 不可用",
                                model.overrideId == entry.id, canWrite && model.canSelect(entry.id)) {
                                scope.launch { if (settings.selectModel(entry.id)) { onModelChanged(); dismiss() } }
                            }
                            Text(model.describe(entry), style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                        }
                    }
                } else if (!choosingModel && settings != null && effort != null && effort.options.isNotEmpty()) {
                    Text("更改从下一回合生效。", style = MiuixTheme.textStyles.footnote1)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 264.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Choice("跟随模型默认强度", effort.effort == null, canWrite && effort.effort != null) {
                                scope.launch { if (settings.selectEffort(null)) dismiss() }
                            }
                        }
                        items(effort.options, key = { it }) { level ->
                            Choice(level, effort.effort == level, canWrite && effort.effort != level) {
                                scope.launch { if (settings.selectEffort(level)) dismiss() }
                            }
                        }
                    }
                }
                if (choosingModel && settings != null && settings.discoverySupported) {
                    WorkspaceButton(text = "发现上游模型", enabled = !settings.busy,
                        onClick = { scope.launch { settings.discover() } }, modifier = Modifier.fillMaxWidth())
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (settings != null) WorkspaceButton(text = "刷新", modifier = Modifier.weight(1f), enabled = !settings.busy,
                        onClick = { scope.launch { settings.refresh() } })
                    WorkspaceButton(text = "关闭", modifier = Modifier.weight(1f), onClick = ::dismiss)
                }
            }
        }
    }
}

@Composable
private fun InferenceChip(label: String, value: String?, modifier: Modifier, compact: Boolean, open: () -> Unit) {
    Button(onClick = open, modifier = modifier.miuixKeyboardFocusRing().semantics {
        contentDescription = listOfNotNull(label, value).joinToString("：")
    }, minHeight = 44.dp, cornerRadius = 12.dp,
        insideMargin = PaddingValues(horizontal = if (compact) 4.dp else 12.dp, vertical = 4.dp)) {
        val title = if (compact) label.take(2) else listOfNotNull(label, value).joinToString(" · ")
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MiuixTheme.textStyles.footnote1)
    }
}

@Composable
private fun Choice(label: String, current: Boolean, enabled: Boolean, activate: () -> Unit) {
    WorkspaceButton(text = if (current) "当前 · $label" else label, enabled = enabled,
        modifier = Modifier.fillMaxWidth().miuixKeyboardFocusRing().semantics { selected = current },
        onClick = activate)
}
