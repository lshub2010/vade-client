package vade.ui.pages.modules

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.data.PairingRuntime
import vade.ui.data.RealSessionState
import vade.ui.data.SESSION_LIST_MAX_PAGES
import vade.ui.data.SESSION_LIST_PAGE_LIMIT
import vade.ui.module.ModulePageKey
import vade.ui.module.PageNode
import vade.ui.pages.real.RealSources
import vade.ui.pages.sessions.SessionItem
import vade.ui.pages.sessions.SessionsState
import vade.ui.protocol.*

/** An untrusted navigation hint. No raw URI survives parsing; no host, instance, query or payload. */
internal sealed interface LinkTarget {
    class Session(val id: String) : LinkTarget
    class Module(val module: String, val page: String) : LinkTarget
    class Settings(val tab: String) : LinkTarget
    object Invalid : LinkTarget
}

private val sessionName = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
private val settingsTabs = setOf("appearance", "models", "devices", "about")

internal fun parseNavigationLink(raw: String?): LinkTarget {
    if (raw == null || raw.length !in 1..190 || !raw.startsWith("vade://")) return LinkTarget.Invalid
    // Compare the wire spelling. Never decode, trim, resolve path segments, or parse a nested URL.
    val parts = raw.substring(7).split('/')
    return when {
        parts.size == 2 && parts[0] == "session" && sessionName.matches(parts[1]) ->
            LinkTarget.Session(parts[1])
        parts.size == 3 && parts[0] == "module" && validModuleName(parts[1]) &&
            pageName.matches(parts[2]) ->
            LinkTarget.Module(parts[1], parts[2])
        parts.size == 2 && parts[0] == "settings" && parts[1] in settingsTabs ->
            LinkTarget.Settings(parts[1])
        else -> LinkTarget.Invalid
    }
}

/** UI-thread, one delivery only. A launch can wait for stored credentials, never a manual pairing. */
class NavigationRequest private constructor(
    private var target: LinkTarget, private var owner: VadeTransportFactory?, val cold: Boolean,
) {
    private var consumed = false

    val pending: Boolean get() = !consumed
    fun discard(): Boolean {
        if (consumed) return false
        consumed = true
        target = LinkTarget.Invalid
        owner = null
        return true
    }

    internal fun take(factory: VadeTransportFactory?): LinkTarget? {
        val original = target
        val bound = owner
        if (!discard() || factory == null || !factory.isUsable || (!cold && factory !== bound)) return null
        return original.takeUnless { it === LinkTarget.Invalid }
    }

    companion object {
        fun launch(raw: String?) = NavigationRequest(parseNavigationLink(raw), null, true)
        fun current(raw: String?) = NavigationRequest(parseNavigationLink(raw), PairingRuntime.pairedFactory, false)

        fun session(id: String) = NavigationRequest(
            if (sessionName.matches(id)) LinkTarget.Session(id) else LinkTarget.Invalid,
            PairingRuntime.pairedFactory, false,
        )

        fun settings(tab: String) = current("vade://settings/" + tab)

        fun desktop(args: Array<String>): NavigationRequest? {
            val links = args.filter { it.startsWith("vade:") || it.startsWith("--module-link=") }
            if (links.isEmpty()) return null
            val value = links.singleOrNull()
            return launch(if (value?.startsWith("--module-link=") == true) {
                value.removePrefix("--module-link=").takeIf { it.startsWith("vade://module/") }
            } else value)
        }
    }
}

internal fun SessionsState.visibleLinkSession(id: String): SessionItem? =
    (this as? SessionsState.Loaded)?.groups?.asSequence()?.flatMap { it.sessions.asSequence() }
        ?.singleOrNull { it.id == id }?.takeUnless { it.archived || it.isDraft }

/** Count *all* owners first. Filtering out offline, panel-only or invalid siblings is not disambiguation. */
internal fun UiModulesResult.linkRoute(target: LinkTarget.Module, panel: Boolean): ModuleRoute? {
    val module = modules.singleOrNull { it.moduleId == target.module } ?: return null
    if (!module.online) return null
    return workspaceRoutes().singleOrNull {
        it.module === module && it.page.id == target.page && it.canEnter(panel)
    }
}

/** The Android host uses the same page/version/digest checks as Desktop and Web. */
fun UiModulesResult.phonePages(): Map<UiModuleEntry, List<UiModulePage>> =
    workspaceRoutes().filter { it.canEnter(false) }.groupBy({ it.module }, { it.page })

fun UiModulesResult.isPhoneLinkCurrent(key: ModulePageKey): Boolean =
    linkRoute(LinkTarget.Module(key.moduleId, key.pageId), panel = false)?.key == key

fun verifiedPhonePage(module: UiModuleEntry, page: UiModulePage, body: PageGetResult): PageNode =
    verifiedModuleTree(body, ModuleRoute(module, page))

sealed class CheckedNavigation(val client: VadeClient, val current: () -> Boolean) {
    class Session internal constructor(client: VadeClient, current: () -> Boolean, val row: SessionItem) :
        CheckedNavigation(client, current)
    class Settings internal constructor(client: VadeClient, current: () -> Boolean, val tab: String) :
        CheckedNavigation(client, current)
    class Module internal constructor(client: VadeClient, current: () -> Boolean, val key: ModulePageKey) :
        CheckedNavigation(client, current)
}

/** No attach (especially null attach), writes, approval, retries, standalone clients or imports here. */
suspend fun NavigationRequest.resolve(sources: RealSources?, panel: Boolean): CheckedNavigation? =
    resolveOn(sources, panel) { PairingRuntime.pairedFactory }

internal suspend fun NavigationRequest.resolveOn(
    sources: RealSources?, panel: Boolean, owner: () -> VadeTransportFactory?,
): CheckedNavigation? {
    val factory = owner()
    val target = take(factory) ?: return null
    if (factory == null || sources == null || !sources.session.usesFactory(factory)) return null
    val session = sources.session
    return try {
        withTimeoutOrNull(5_000) {
            if (cold) session.connectionState.first {
                it is RealSessionState.Connected || it is RealSessionState.Reconnecting
            }
            val client = session.client ?: return@withTimeoutOrNull null
            val sameSocket = client.routeConnectionCheck() ?: return@withTimeoutOrNull null
            fun current() = sameSocket() && factory === owner() && factory.isUsable &&
                session.client === client && session.connectionState.value == RealSessionState.Connected &&
                client.state.value == VadeConnectionState.Connected
            if (!current()) return@withTimeoutOrNull null
            val result = when (target) {
                is LinkTarget.Session -> {
                    val rows = sources.sessions
                    if (rows.sessions.value is SessionsState.Loading) {
                        rows.refresh()
                    }
                    if (!current() || rows.sessions.value.visibleLinkSession(target.id) == null ||
                        !listedOnce(target.id, ::current) { client.sessionList(it) }) return@withTimeoutOrNull null
                    rows.sessions.value.visibleLinkSession(target.id)?.let { CheckedNavigation.Session(client, ::current, it) }
                }
                is LinkTarget.Module -> client.uiModules().linkRoute(target, panel)?.let {
                    CheckedNavigation.Module(client, ::current, it.key)
                }
                is LinkTarget.Settings -> CheckedNavigation.Settings(client, ::current, target.tab)
                LinkTarget.Invalid -> null
            }
            result?.takeIf { current() }
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null // No URI, wire exception, endpoint or credential in notices.
    }
}

/** Revalidate a visible row against the currently authenticated, unarchived directory, not cached UI. */
internal suspend fun listedOnce(
    id: String, current: () -> Boolean, read: suspend (SessionListParams) -> SessionListResult,
): Boolean {
    var cursor = 0
    var seen = false
    repeat(SESSION_LIST_MAX_PAGES) {
        if (!current()) return false
        val page = read(SessionListParams(limit = SESSION_LIST_PAGE_LIMIT, cursor = cursor, archived = false))
        if (!current() || page.sessions.size > SESSION_LIST_PAGE_LIMIT) return false
        for (row in page.sessions) if (row.sessionId == id) {
            if (seen || row.archivedAt != null || row.state !in setOf("open", "closed")) return false
            seen = true
        }
        val next = page.nextCursor ?: return seen
        if (next <= cursor || next != cursor + page.sessions.size) return false
        cursor = next
    }
    return false
}
