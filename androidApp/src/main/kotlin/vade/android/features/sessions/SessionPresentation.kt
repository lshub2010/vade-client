package vade.android.features.sessions

import vade.ui.pages.sessions.*
import vade.ui.protocol.*

/** The shared source also carries the first page of archived rows. The archive tab owns those. */
internal fun activeGroups(groups: List<SessionGroup>): List<SessionGroup> {
    val seen = mutableSetOf<String>()
    return groups.mapNotNull { group ->
        val rows = group.sessions.filter { !it.archived && it.id.isNotBlank() && seen.add(it.id) }
        group.copy(sessions = rows).takeUnless { group.isDefault && rows.isEmpty() }
    }
}

internal fun groupFieldChange(before: String?, after: String?): Optional<String> = when {
    before == after -> Optional.Absent
    after == null -> Optional.Null
    else -> Optional.of(after)
}

internal fun sessionFailure(error: Exception, fallback: String): SessionsState.Failed {
    val failure = sessionsFailureOf(error)
    return when {
        failure.kind == FailureKind.Unsupported || (error as? VadeException)?.code == VadeErrorCodes.UNSUPPORTED ->
            SessionsState.Failed("当前服务不支持此操作", false, FailureKind.Unsupported)
        failure.retryable -> failure.copy(message = fallback)
        else -> failure.copy(message = "$fallback，请检查权限或输入内容")
    }
}

/** Offset counts raw hits, not the number of displayed sessions. A body and title can both match. */
internal data class SearchPage(
    val hits: List<SessionSearchHit> = emptyList(),
    val total: Int = 0,
    val offset: Int = 0,
    val more: Boolean = false,
) {
    fun append(result: SessionSearchResult): SearchPage {
        val merged = (hits + result.results).filter { it.sessionId.isNotBlank() }.distinctBy { it.sessionId }
        return SearchPage(
            merged, result.total, offset + result.results.size,
            more = result.results.isNotEmpty() && merged.size < result.total && merged.size > hits.size,
        )
    }
}
