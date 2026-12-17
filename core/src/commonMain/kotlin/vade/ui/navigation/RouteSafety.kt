package vade.ui.navigation

/** One UI-thread owner's passive navigation guards. Predicates read live state, never saved data. */
class RouteSafety {
    private val blockers = mutableMapOf<Any, () -> Boolean>()
    val blocked get() = blockers.values.any { it() }

    fun observe(probe: () -> Boolean): () -> Unit {
        val key = Any()
        blockers[key] = probe
        return { blockers.remove(key) }
    }
}

/**
 * The very same guard covers read admission, post-fetch state and the final synchronous apply.
 * A denial is terminal; clearing the draft or moving back to the old page cannot replay a link.
 */
class RouteAttempt(
    private val origin: () -> List<Any?>,
    private val blocked: () -> Boolean,
    private val pending: (String) -> Boolean,
) {
    private val original = origin()
    private var consumed = false

    fun check(destination: String? = null): Boolean {
        if (consumed) return false
        if (origin() == original && !blocked() && (destination == null || !pending(destination))) return true
        consumed = true
        return false
    }

    fun apply(destination: String?, live: () -> Boolean, navigate: () -> Unit): Boolean {
        if (!check(destination) || !live()) {
            consumed = true
            return false
        }
        consumed = true
        navigate()
        return true
    }
}

/** The data plane can never authorize entering the independently bound management plane. */
fun externallyRoutableSetting(tab: String, android: Boolean): Boolean =
    tab == "appearance" || tab == "about" || android && tab == "models"
