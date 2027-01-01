package vade.ui

import vade.ui.navigation.externallyRoutableSetting
import vade.ui.pages.modules.LinkTarget
import vade.ui.pages.modules.parseNavigationLink

/** Classification only. Even a Hint must pass the ordinary connection, queue and live route checks. */
internal enum class DesktopProtocolLaunch { Ordinary, Hint, Reject }

private const val PROTOCOL_ARG = "--vade-open"

/**
 * A dedicated envelope for the Windows URL handler, not an extension of the developer flags.
 * Once the marker is present, malformed input must exit before any ordinary launch fallback.
 * Compare unmodified argv; don't parse a command line here or record the URI.
 */
internal fun desktopProtocolLaunch(args: Array<String>): DesktopProtocolLaunch {
    if (args.none { it.trimStart().startsWith(PROTOCOL_ARG, ignoreCase = true) }) {
        return DesktopProtocolLaunch.Ordinary
    }
    if (args.size != 2 || args[0] != PROTOCOL_ARG) return DesktopProtocolLaunch.Reject
    val allowed = when (val target = parseNavigationLink(args[1])) {
        is LinkTarget.Session -> true
        is LinkTarget.Settings -> externallyRoutableSetting(target.tab, android = false)
        is LinkTarget.Module, LinkTarget.Invalid -> false
    }
    return if (allowed) DesktopProtocolLaunch.Hint else DesktopProtocolLaunch.Reject
}

/** In-process, offline smoke for the actual jpackage launcher; no URL is dispatched. */
internal fun verifyDesktopProtocolEnvelope() {
    val about = "vade://settings/about"
    check(desktopProtocolLaunch(arrayOf(PROTOCOL_ARG, about)) == DesktopProtocolLaunch.Hint)
    check(desktopProtocolLaunch(arrayOf(PROTOCOL_ARG, "vade://session/test_1")) == DesktopProtocolLaunch.Hint)
    check(desktopProtocolLaunch(arrayOf(PROTOCOL_ARG, about, "--demo")) == DesktopProtocolLaunch.Reject)
    check(desktopProtocolLaunch(arrayOf(PROTOCOL_ARG, "vade://bind")) == DesktopProtocolLaunch.Reject)
}
