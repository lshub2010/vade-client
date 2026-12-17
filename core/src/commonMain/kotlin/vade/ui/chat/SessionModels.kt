package vade.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import vade.ui.data.ModuleStatusChangedEvent
import vade.ui.data.VadeEvent
import vade.ui.protocol.*

/** Keep unknown capabilities out of positive filters, without hiding them in the full list. */
enum class SessionModelFilter(val label: String) {
    All("全部"), Vision("图片"), Tools("工具"), LongContext("上下文 ≥ 128k"), Online("可用");

    fun matches(entry: ModelEntry): Boolean = when (this) {
        All -> true
        Vision -> entry.inputModalities?.contains("image") == true
        Tools -> entry.supportsTools == true
        LongContext -> (entry.contextWindow ?: 0L) >= 128_000L
        Online -> entry.available == true
    }
}

data class SessionModelSnapshot(val choice: SessionModelGetResult, val catalog: ModelListResult) {
    val entries get() = catalog.models.orEmpty()
    val overrideId get() = choice.sessionOverrideId
    val id get() = choice.effective?.id ?: choice.modelId
    val current get() = entries.firstOrNull { it.id == id }
    val unavailable get() = choice.resolved == false || current?.available == false
    val sourceLabel get() = when (choice.sourceEnum) {
        ModelSource.SESSION -> "仅本会话"
        ModelSource.GLOBAL -> if (choice.globalDefault != null && choice.globalDefault != id &&
            choice.resolved == true) "全局默认已回退" else "全局默认"
        ModelSource.PRIORITY -> "默认（按优先级）"
        ModelSource.NONE -> "未配置模型"
        ModelSource.UNKNOWN -> "来源未知"
    }
    val label get() = listOfNotNull(sourceLabel, current?.displayName?.takeIf { it.isNotBlank() } ?: id)
        .joinToString(" · ")

    fun describe(entry: ModelEntry): String = listOfNotNull(
        sourceLabel.takeIf { entry.id == id },
        entry.id.takeIf { !entry.displayName.isNullOrBlank() && entry.id != entry.displayName },
        entry.provider,
        entry.contextWindow?.let { "上下文 $it" } ?: "上下文未知",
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
        entry.maxImagePx?.let { "长边 ≤ $it 像素" },
        entry.maxImageBytes?.let { "单图 ≤ ${formatBytes(it)}" },
        "不可用".takeIf { entry.available == false },
        "可用性未知".takeIf { entry.available == null },
    ).joinToString(" · ")

    fun canSelect(id: String?): Boolean = if (id == null) overrideId != null
        else id != overrideId && entries.any { it.id == id && it.available == true }
}

/**
 * One cache per chat and connected client. A reconnect can reuse a revision number,
 * never the old client's catalogue. Only a positively acknowledged session override
 * is a pin. Re-reading the resolved model after each write also updates its badges.
 */
class SessionModels(
    private val sessionId: String,
    private val events: Flow<VadeEvent>,
    private val client: () -> VadeClient?,
) {
    private val mutex = Mutex()
    private var owner by mutableStateOf<VadeClient?>(null)
    private var cached by mutableStateOf<SessionModelSnapshot?>(null)
    val snapshot get() = cached.takeIf { owner === client() }
    var loading by mutableStateOf(false)
        private set
    var changing by mutableStateOf(false)
        private set
    var readOnly by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    internal val legacyLink get() = readOnly && owner != null && owner === client()
    val canChoose get() = !changing && !loading && !readOnly && failure == null && snapshot != null

    /** Subscribe before the initial pull and coalesce module bursts; no discovery or upstream call. */
    suspend fun watch() {
        events.filterIsInstance<ModuleStatusChangedEvent>().map { Unit }
            .onStart { emit(Unit) }.conflate().collect { refresh() }
    }

    suspend fun refresh(): SessionModelSnapshot? = mutex.withLock {
        val link = client() ?: return@withLock null
        read(link)
    }

    private suspend fun read(link: VadeClient): SessionModelSnapshot? {
        if (owner !== link) {
            cached = null
            owner = link
            readOnly = false
        }
        loading = true
        try {
            val choice = link.sessionModelGet(SessionModelGetParams(sessionId))
            if (client() !== link) return null
            val prior = cached?.catalog
            val result = link.modelList(ModelListParams(ifRevision = prior?.revision))
            if (client() !== link) return null
            val catalog = if (result.notModified) {
                requireNotNull(prior?.takeIf { it.revision == result.revision })
            } else {
                val entries = requireNotNull(result.models)
                require(entries.none { it.id.isBlank() } && entries.distinctBy { it.id }.size == entries.size)
                result
            }
            failure = null
            readOnly = false
            return SessionModelSnapshot(choice, catalog).also { cached = it }
        } catch (cancel: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (client() === link) {
                readOnly = false
                failure = "核对会话模型超时，请刷新后重试。"
            }
            return null
        } catch (error: Exception) {
            if (client() !== link) return null
            readOnly = error is VadeException && (error.isMethodMissing() || error.code == VadeErrorCodes.UNSUPPORTED)
            if (readOnly) cached = null
            failure = if (readOnly) "当前服务不支持会话模型选择，使用服务端配置。"
                else "无法核对当前会话模型，请刷新后重试。"
            return null
        } finally {
            loading = false
        }
    }

    suspend fun select(id: String?, writable: () -> Boolean): Boolean {
        val link = client() ?: return false
        if (!canChoose || !writable() || !mutex.tryLock()) return false
        try {
            if (snapshot?.canSelect(id) != true || client() !== link) return false
            changing = true
            val result = link.sessionModelSet(
                SessionModelSetParams(sessionId, if (id == null) Optional.Null else Optional.of(id)),
            )
            if (!writable() || client() !== link) return false
            val actual = read(link) ?: return false
            if (!writable() || client() !== link) return false
            if (result.confirmsOverride(id) && actual.overrideId == id) return true
            failure = "会话模型与选择不一致，请刷新后核对。"
            return false
        } catch (cancel: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (client() === link) failure = "切换超时，请刷新后核对，不要重复提交。"
            return false
        } catch (error: Exception) {
            if (client() !== link) return false
            readOnly = error is VadeException && (error.isMethodMissing() || error.code == VadeErrorCodes.UNSUPPORTED)
            failure = if (readOnly) "当前服务不支持切换会话模型。" else "切换未确认，请刷新后核对。"
            return false
        } finally {
            changing = false
            mutex.unlock()
        }
    }
}
