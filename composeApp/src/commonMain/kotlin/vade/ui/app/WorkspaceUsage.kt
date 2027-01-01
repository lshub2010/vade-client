package vade.ui.app

import androidx.compose.runtime.mutableStateMapOf
import vade.ui.data.epochNowMs
import vade.ui.protocol.*

/** Connection-scoped, bounded event hints, never a replacement for the authenticated usage report. */
internal class WorkspaceUsage(private val clock: () -> Long = ::epochNowMs) {
    class Turn(val seq: Long, val state: String, val usage: VadeUsage?)
    class Alert(val payload: UsageBudgetPayload, val day: Long?, val session: String?) {
        val label get() = when {
            payload.degraded -> "本轮计量不完整，超限已降为警告。"
            payload.stateEnum == BudgetState.EXCEEDED -> "已达到预算上限。"
            else -> "用量接近预算上限。"
        }
        val scope get() = if (day == null) "本会话" else "今日 Core"
    }

    private val turns = mutableStateMapOf<String, Turn>()
    private val order = ArrayDeque<String>()
    private val alerts = mutableStateMapOf<String, Alert>()
    private val periods = LinkedHashSet<String>()

    fun turn(session: String) = turns[session]
    fun alert(session: String): Alert? {
        val scoped = alerts[session]
        val daily = alerts[DAY]?.takeIf { it.day == day() }
        return if (daily?.payload?.stateEnum == BudgetState.EXCEEDED &&
            scoped?.payload?.stateEnum != BudgetState.EXCEEDED) daily else scoped ?: daily
    }

    private fun day() = clock() / DAY_MS
    fun untilMidnight(): Long = DAY_MS - clock() % DAY_MS
    fun expireDay() {
        val alert = alerts[DAY] ?: return
        if (alert.day != day()) dismiss(alert)
    }

    fun dismiss(alert: Alert) {
        val key = alert.session ?: DAY
        if (alerts[key] === alert) alerts.remove(key)
    }

    fun record(event: VadeEvent) {
        if (event is UsageBudget) {
            val p = event.payload
            if (p.stateEnum != BudgetState.WARN && p.stateEnum != BudgetState.EXCEEDED) return
            if (p.used < 0 || p.limit <= 0 || !p.ratio.isFinite() || p.ratio < 0) return
            if (event.sessionId != null && p.sessionId != null && p.sessionId != event.sessionId) return
            val session = when (p.scope) {
                "day" -> null // A day notification carries just the Core-wide aggregate.
                "session" -> (p.sessionId ?: event.sessionId)?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return
                else -> return
            }
            val day = if (session == null) day() else null
            val period = "${p.scope}:${p.state}:${session ?: day}"
            if (!periods.add(period)) return
            if (periods.size > 200) periods.remove(periods.first())
            val key = session ?: DAY
            val previous = alerts[key]
            if (previous?.payload?.stateEnum == BudgetState.EXCEEDED && previous.day == day) return
            if (alerts.size >= 51 && key !in alerts) alerts.keys.firstOrNull { it != DAY }?.let { alerts.remove(it) }
            alerts[key] = Alert(p.copy(sessionId = session), day, session)
            return
        }
        val id = event.sessionId?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return
        val turn = when (event) {
            is TurnCompleted -> Turn(event.seq, "已完成", event.payload.usage)
            is TurnFailed -> Turn(event.seq, "失败", event.payload.usage)
            is TurnInterrupted -> Turn(event.seq, "已中断", event.payload.usage)
            else -> return
        }
        val previous = turns[id]
        if (previous != null && turn.seq <= previous.seq) return
        order.remove(id)
        if (order.size == 50) turns.remove(order.removeFirst())
        order.addLast(id)
        turns[id] = turn
    }

    fun clear() {
        turns.clear()
        order.clear()
        alerts.clear()
        periods.clear()
    }

    private companion object {
        const val DAY = ""
        const val DAY_MS = 86_400_000L
    }
}
