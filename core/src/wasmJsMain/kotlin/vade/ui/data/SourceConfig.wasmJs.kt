package vade.ui.data

import kotlinx.browser.window

/**
 * Wasm actual of the raw-source channel: the URL query
 * (`index.html?source=real&host=127.0.0.1&port=18744&pair_code=...`). The grammar
 * lives in the shared [rawStringsFromQuery]; a browser never sends env vars, so the
 * query is the whole channel.
 */
actual fun rawSourceStrings(): RawSourceStrings =
    rawStringsFromQuery(window.location.search)

/**
 * Requires the same HTTPS origin as Core. The browser manages its own
 * HttpOnly cookie. The page retains only the matching double-submit proof.
 */
actual fun canBootstrapPairing(): Boolean = true
