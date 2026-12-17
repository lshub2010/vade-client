package vade.ui.pages.modules

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import vade.ui.data.Sha256
import vade.ui.module.*
import vade.ui.protocol.*

/** A complete route always includes the *instance*. Never resolve a page by bare module id. */
internal data class ModuleRoute(val module: UiModuleEntry, val page: UiModulePage) {
    val key get() = ModulePageKey(module.moduleId, module.instanceId, page.id)
    val title get() = module.displayName?.takeIf { it.isNotBlank() } ?: module.moduleId
    val needsSession get() = "session" in page.requires
    fun canEnter(panel: Boolean): Boolean = panel || page.entry != "panel"
}

// C-03 module_id and instance_id, not free-form URL fields.
internal fun validModuleName(value: String) = value.length in 3..128 && moduleName.matches(value)
private val moduleName = Regex("[a-z][a-z0-9]*([.][a-z][a-z0-9_-]*)+")
private val instanceName = Regex("[a-z0-9][a-z0-9-]{0,31}")
internal val pageName = Regex("[a-z][a-z0-9_-]{0,31}")

internal fun UiModulesResult.workspaceRoutes(): List<ModuleRoute> {
    val peers = modules.groupingBy { it.moduleId to it.instanceId }.eachCount()
    return modules.flatMap { module ->
        if (!validModuleName(module.moduleId) || !instanceName.matches(module.instanceId) ||
            peers[module.moduleId to module.instanceId] != 1 || module.pages.size > 8 ||
            module.pages.distinctBy { it.id }.size != module.pages.size
        ) return@flatMap emptyList()
        module.pages.filter { page ->
            page.version in 1..ModulePageParser.SUPPORTED_PAGE_VERSION &&
                pageName.matches(page.id) && page.title.isNotBlank() &&
                page.entry in setOf("auto", "panel", "capabilities") &&
                page.requires.all { it == "session" } && page.refreshS in 0..3600
        }.map { ModuleRoute(module, it) }
    }
}

/** No query params, host/credential changes, guessed instances or arbitrary URLs. */
internal fun resolveModuleLink(link: String, routes: List<ModuleRoute>, panel: Boolean): ModuleRoute? {
    val target = parseNavigationLink(link) as? LinkTarget.Module ?: return null
    val owners = routes.filter { it.module.moduleId == target.module }
    if (owners.map { it.module.instanceId }.distinct().size != 1) return null
    return owners.singleOrNull { it.page.id == target.page && it.canEnter(panel) && it.module.online }
}

internal fun advanceModuleRoute(
    current: List<ModulePageKey>, target: String, routes: List<ModuleRoute>, panel: Boolean,
): List<ModulePageKey>? {
    val from = current.lastOrNull() ?: return null
    val next = from.copy(pageId = target)
    if (routes.none { it.key == next && it.canEnter(panel) && it.module.online }) return null
    // Bounded history, not a browser. Returning to a previous crumb collapses the loop.
    val prior = current.indexOf(next)
    return if (prior >= 0) current.take(prior + 1) else current.take(2) + next
}

private val bannedKeys = setOf("script", "on_load", "onclick", "eval", "js", "html",
    "innerhtml", "expression", "lambda")
private val scriptLiteral = Regex("""<\s*script\b|\beval\s*\(|\bjavascript\s*:""", RegexOption.IGNORE_CASE)

/** No partial UI. Walk the complete schema, including inactive tabs, metadata and action arguments. */
private fun checkTree(value: JsonElement, depth: Int = 0) {
    require(depth <= 36)
    when (value) {
        is JsonObject -> value.forEach { (key, child) ->
            require(key.lowercase() !in bannedKeys)
            require(!key.equals("template", true) || child !is JsonPrimitive || !child.content.contains("$" + "{"))
            checkTree(child, depth + 1)
        }
        is JsonArray -> value.forEach { checkTree(it, depth + 1) }
        is JsonPrimitive -> require(!value.isString || !scriptLiteral.containsMatchIn(value.content))
    }
}

// Matches core/vade/registry/uipage.py: serialize(ensure_ascii=False, separators=(",",":"),
// sort_keys=True). Sort Unicode scalar values (not UTF-16 code units); preserve wire number tokens.
private val scalarOrder = Comparator<String> { a, b ->
    fun rank(c: Char) = when (c.code) {
        in 0xD800..0xDFFF -> c.code + 0x10000
        else -> c.code
    }
    val at = (0 until minOf(a.length, b.length)).firstOrNull { a[it] != b[it] }
    if (at == null) a.length.compareTo(b.length) else rank(a[at]).compareTo(rank(b[at]))
}

internal fun canonicalModuleJson(node: JsonElement): String = when (node) {
    is JsonPrimitive -> node.toString()
    is JsonArray -> node.joinToString(",", "[", "]") { canonicalModuleJson(it) }
    is JsonObject -> node.keys.sortedWith(scalarOrder).joinToString(",", "{", "}") {
        JsonPrimitive(it).toString() + ":" + canonicalModuleJson(node.getValue(it))
    }
}

internal fun verifiedModuleTree(body: PageGetResult, route: ModuleRoute): PageNode {
    checkTree(body.schema)
    // Non-component nodes must never silently absorb an event or a component tag.
    fun checkRoles(raw: JsonElement) {
        require(raw is JsonObject)
        if (raw["type"] != JsonPrimitive("component")) require("on" !in raw && "component" !in raw)
        if ("children" in raw) (raw["children"] as? JsonArray ?: error("MANIFEST_INVALID")).forEach(::checkRoles)
    }
    checkRoles(body.schema)
    val bytes = canonicalModuleJson(body.schema).encodeToByteArray(throwOnInvalidSequence = true)
    require(bytes.size <= 64 * 1024 && Sha256.hex(Sha256.digest(bytes)) == body.sha256)
    val ids = route.module.pages.map { it.id }.toSet()
    val parsed = ModulePageParser.parse(body.schema, ids) as? ParseResult.Ok ?: error("MANIFEST_INVALID")
    // A list inside another repeated list can amplify 50^n before layout. Refuse such
    // templates, and bound total expanded render work before creating any composables.
    fun cost(n: PageNode, repeated: Boolean): Int = 1 + when (n) {
        is PageNode.ListBlock -> {
            require(!repeated)
            ModulePageParser.LIST_WINDOW * cost(n.template, true)
        }
        is PageNode.Column -> n.children.sumOf { cost(it, repeated) }
        is PageNode.Row -> n.children.sumOf { cost(it, repeated) }
        is PageNode.Tabs -> n.tabs.sumOf { cost(it.child, repeated) }
        is PageNode.ComponentNode -> n.children.sumOf { cost(it, repeated) }
        is PageNode.TextLeaf -> 0
    }
    require(cost(parsed.root, false) <= 2048)
    return parsed.root
}

/** Rendering and periodic refresh are strictly read-only. Only explicit gestures can prepare actions. */
internal interface ModuleReader {
    suspend fun catalog(): UiModulesResult
    suspend fun body(key: ModulePageKey): PageGetResult
    suspend fun state(key: ModulePageKey): JsonObject
}

internal class LiveModuleReader(private val client: VadeClient) : ModuleReader {
    override suspend fun catalog() = client.uiModules()
    override suspend fun body(key: ModulePageKey) =
        client.uiPageGet(PageGetParams(key.moduleId, key.instanceId, key.pageId))
    override suspend fun state(key: ModulePageKey) =
        client.uiStateGet(StateGetParams(key.moduleId, key.instanceId, key.pageId)).state
}

internal sealed interface ModuleDisplay {
    data class Available(
        val content: ResolvedNode?, val warning: Boolean, val dynamic: Boolean,
        val env: PageEnv, val digest: String,
    ) : ModuleDisplay
    data class Problem(val label: String) : ModuleDisplay
    data object Loading : ModuleDisplay
}

internal const val INVALID_PAGE = "MANIFEST_INVALID · 页面未通过完整性或结构检查，已拒绝显示。"
internal const val PAGE_OFFLINE = "模块离线，恢复连接后会重新读取。"
internal const val PAGE_TIMEOUT = "加载超时，请重试。"

internal suspend fun readModule(
    reader: ModuleReader, route: ModuleRoute, hasSession: Boolean, timeoutMs: Long = 5000,
): ModuleDisplay {
    if (!route.module.online) return ModuleDisplay.Problem(PAGE_OFFLINE)
    return try {
        withTimeoutOrNull(timeoutMs) {
            val body = reader.body(route.key)
            val tree = verifiedModuleTree(body, route)
            val dynamic = referencesPageState(tree)
            val values = if (dynamic) reader.state(route.key) else null
            if (values != null) {
                require(values.size <= 64 && values.toString().encodeToByteArray().size <= 8192)
                require(values.values.all { value ->
                    value is JsonPrimitive || (value is JsonArray && value.size <= ModulePageParser.MAX_LIST_ITEMS &&
                        value.all { row -> row is JsonObject && row.values.all { it is JsonPrimitive } })
                })
            }
            // No session body, local credentials, foreign state or URLs enter the resolver.
            val env = PageEnv(values, true, route.module.version, hasSession = hasSession)
            val report = PageResolveReport()
            val content = ModulePageResolver.resolve(tree, env, report)
            ModuleDisplay.Available(content, report.notices.isNotEmpty(), dynamic, env, body.sha256)
        } ?: ModuleDisplay.Problem(PAGE_TIMEOUT)
    } catch (e: CancellationException) {
        throw e
    } catch (e: VadeException) {
        ModuleDisplay.Problem(when (e.code) {
            "MANIFEST_INVALID", "PROTOCOL_MISMATCH" -> INVALID_PAGE
            "UNAVAILABLE" -> PAGE_OFFLINE
            "TIMEOUT" -> PAGE_TIMEOUT
            "UNSUPPORTED" -> "模块不支持此页面或状态读取。"
            "PERMISSION_DENIED" -> "当前连接没有读取此页面的权限。"
            "NOT_FOUND" -> "模块已撤回此页面，请返回列表。"
            else -> "页面读取失败，请重试。"
        })
    } catch (_: Exception) {
        ModuleDisplay.Problem(INVALID_PAGE)
    }
}
