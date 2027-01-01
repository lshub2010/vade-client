package vade.android.features.sessions

/** A session ID is scoped to the backend that issued it. */
internal fun visibleSessionId(
    selectedId: String?,
    selectedEndpoint: String?,
    connectedEndpoint: String?,
): String? = selectedId?.takeIf {
    !it.isBlank() && selectedEndpoint != null && selectedEndpoint == connectedEndpoint
}

/** A malformed cursor must not let the next page append the same rows forever. */
internal fun advancingSessionCursor(current: Int?, next: Int?): Int? =
    next?.takeIf { it > (current ?: 0) }
