package vade.ui.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.pages.activity.ActivitySource
import vade.ui.pages.activity.ActivityState
import vade.ui.pages.activity.ActivityStatus
import vade.ui.pages.activity.ActivityView
import vade.ui.pages.capabilities.CapabilitiesSource
import vade.ui.pages.capabilities.CapabilitiesState

/** Read-only task list. This entry does not request logs, subagent results or mutations. */
@Composable
internal fun MiuixWorkspaceActivity(source: ActivitySource) {
    val state by source.activities.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(source) { source.whileVisible(ActivityView.TASKS) }
    when (val current = state) {
        is ActivityState.Loaded -> LazyColumn(
            Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(current.entries, key = { it.id }) { activity ->
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
                    Text(activity.title.take(300))
                    Text(buildList {
                        add(when (activity.status) {
                            ActivityStatus.Queued -> "排队中"
                            ActivityStatus.Running -> "进行中"
                            ActivityStatus.Completed -> "已完成"
                            ActivityStatus.Failed -> "失败"
                            ActivityStatus.Cancelled -> "已取消"
                        })
                        if (activity.durationLabel.isNotBlank()) add(activity.durationLabel)
                        if (activity.timeLabel.isNotBlank()) add(activity.timeLabel)
                    }.joinToString(" · "), style = MiuixTheme.textStyles.body2)
                }
            }
            current.grant?.let { grant ->
                item("pages") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(text = "上一页", enabled = current.page > 1,
                            onClick = { scope.launch { source.move(grant, false) } })
                        TextButton(text = "下一页", enabled = current.hasMore,
                            onClick = { scope.launch { source.move(grant, true) } })
                    }
                }
            }
        }
        else -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (current) {
                ActivityState.Loading -> { CircularProgressIndicator(); Text("正在读取活动") }
                ActivityState.Empty -> Text("没有活动")
                is ActivityState.Failed -> {
                    Text("无法读取活动")
                    if (current.retryable) TextButton(text = "重试", onClick = { scope.launch { source.refresh() } })
                }
                is ActivityState.Loaded -> Unit
            }
        }
    }
}

/** A capability's catalog label/availability only; entries have no executable click target. */
@Composable
internal fun MiuixWorkspaceCapabilities(source: CapabilitiesSource) {
    val state by source.capabilities.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(source) { source.refresh() }
    when (val current = state) {
        is CapabilitiesState.Loaded -> LazyColumn(
            Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(current.modules) { module ->
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
                    Text(module.title.take(160))
                    Text(buildList {
                        add(if (module.available) "可用" else "暂不可用")
                        if (module.version.isNotBlank()) add(module.version.take(80))
                    }.joinToString(" · "), style = MiuixTheme.textStyles.body2)
                }
            }
        }
        else -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (current) {
                CapabilitiesState.Loading -> { CircularProgressIndicator(); Text("正在读取能力") }
                CapabilitiesState.Empty -> Text("没有可见能力")
                is CapabilitiesState.Failed -> {
                    Text(if (current.unsupported) "当前 Core 不支持读取能力" else "无法读取能力")
                    if (current.retryable) TextButton(text = "重试", onClick = { scope.launch { source.refresh() } })
                }
                is CapabilitiesState.Loaded -> Unit
            }
        }
    }
}
