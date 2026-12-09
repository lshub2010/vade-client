package vade.ui.pages.sessions

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import vade.ui.ds.theme.VadeTheme

/**
 * 独立渲染入口：双栏（左列表 + 右详情）跑在 [FakeSessionsSource] 上，不依赖外壳、
 * 不依赖真 core。用来做截图验收 / 手工点点看（本棒没有展厅页接它，第 4 棒再挂）。
 *
 * @param scenario 想让列表停在哪个状态（默认正常假数据）。
 * @param dark 亮/暗两套令牌。
 */
@Composable
fun SessionsPageDemo(
    scenario: FakeScenario = FakeScenario.Fixtures,
    dark: Boolean = false,
) {
    VadeTheme(darkTheme = dark) {
        val source = remember(scenario) { FakeSessionsSource(scenario = scenario) }
        var selected by remember(scenario) { mutableStateOf<SessionItem?>(null) }
        Row(Modifier.fillMaxSize()) {
            SessionsPage(
                source = source,
                modifier = Modifier.width(360.dp),
                selectedId = selected?.id,
                twoPane = true,
                onOpen = { selected = it },
            )
            SessionDetailPage(
                state = selected?.let { SessionDetailState.Ready(session = it, messageCount = 0) }
                    ?: SessionDetailState.NoSelection,
                modifier = Modifier.weight(1f),
                onBack = { selected = null },
            )
        }
    }
}
