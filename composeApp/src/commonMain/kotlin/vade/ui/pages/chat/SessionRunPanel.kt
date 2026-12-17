package vade.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import vade.ui.data.RealSessionSource
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.PageText
import vade.ui.pages.PageTextButton
import vade.ui.pages.activity.*
import vade.ui.pages.real.RealActivitySource
import vade.ui.pages.real.RealCoreLink
import vade.ui.subagent.SubagentState

/** A separate read scope; opening it must not displace the desktop Activity pane or attach a child. */
@Composable
internal fun SessionRunPanel(session: RealSessionSource, parent: String, dismiss: () -> Unit) {
    val source = remember(session, parent) { RealActivitySource(RealCoreLink(session), runParent = parent) }
    val state by source.activities.collectAsState()
    val scope = rememberCoroutineScope()
    var refresh by remember(source) { mutableIntStateOf(0) }
    val active = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(source, refresh, active) { if (active) source.whileVisible(ActivityView.RUNS) }
    val page = state as? ActivityState.Loaded
    var expanded by remember(source, page?.grant) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().heightIn(max = 256.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PageTextButton("返回", dismiss)
            PageText("本会话的子代理", Modifier.weight(1f), style = VadeDesign.typography.caption)
            PageTextButton("刷新", {
                if (state is ActivityState.Failed) refresh++ else scope.launch { source.refresh() }
            }, enabled = state !is ActivityState.Loading)
        }
        val caption = VadeDesign.typography.caption
        when (val current = state) {
            is ActivityState.Loading -> PageText("正在读取运行记录…", style = caption)
            is ActivityState.Empty -> PageText("本会话暂无子代理运行。", style = caption)
            is ActivityState.Failed -> PageText(current.message, style = caption, color = VadeDesign.colors.warning)
            is ActivityState.Loaded -> key(current.grant) {
                val activeCount = current.runs.count {
                    it.run.state == SubagentState.SPAWNED || it.run.state == SubagentState.RUNNING
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        PageText("本页 ${current.runs.size} 个 · ${activeCount} 个进行中", style = caption)
                    }
                    items(current.runs, key = { it.run.runId }) { row ->
                        val open = expanded == row.run.runId
                        ActivityRunCard(source, row, visible = active, expanded = open) {
                            expanded = if (open) null else row.run.runId
                        }
                    }
                    item {
                        ActivityPager(source, current) { forward ->
                            val grant = current.grant ?: return@ActivityPager
                            scope.launch { source.move(grant, forward) }
                        }
                    }
                }
            }
        }
    }
}
