package vade.ui.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import vade.ui.protocol.TextAttachment

/** Server-issued identifiers never become URLs, filesystem paths or callable actions. */
internal data class NamedWorkspace(val id: String, val title: String)
internal data class WorkspaceProduct(val id: String, val title: String, val kind: String)
internal data class WorkspaceIndex(val activeId: String?, val choices: List<NamedWorkspace>)
internal data class WorkspaceProductPage(val scope: String, val entries: List<WorkspaceProduct>, val more: Boolean)

internal data class WorkspaceChatRef(val id: String, val title: String)
internal data class WorkspaceSessionPage(val scope: String, val entries: List<WorkspaceChatRef>, val more: Boolean)
internal data class WorkspaceDoc(val id: String, val title: String, val content: String)
internal data class WorkspaceMembers(val scope: String, val rows: List<WorkspaceChatRef>, val more: Boolean, val offset: Int)

internal interface WorkspaceDirectoryPort {
    val available: Boolean
    val writable: Boolean
    suspend fun index(): WorkspaceIndex
    suspend fun choose(id: String): String
    suspend fun create(name: String): String = throw WorkspaceUnavailable()
    suspend fun sessions(id: String, offset: Int): WorkspaceSessionPage = WorkspaceSessionPage(id, emptyList(), false)
    suspend fun document(id: String, doc: String): WorkspaceDoc = throw WorkspaceUnavailable()
    suspend fun add(id: String, binding: TextAttachment, current: () -> Boolean): Unit = throw WorkspaceUnavailable()
    suspend fun save(id: String, binding: TextAttachment, message: String, title: String, current: () -> Boolean): String =
        throw WorkspaceUnavailable()
    suspend fun products(id: String, offset: Int): WorkspaceProductPage
}
internal class WorkspaceUnavailable : Exception()

internal sealed interface DirectoryView {
    data object Loading : DirectoryView
    data object Offline : DirectoryView
    data object Unsupported : DirectoryView
    data object Failed : DirectoryView
    data class Ready(
        val index: WorkspaceIndex,
        val entries: List<WorkspaceProduct> = emptyList(),
        val offset: Int = 0,
        val more: Boolean = false,
        val loadingProducts: Boolean = false,
        val productError: Boolean = false,
    ) : DirectoryView
}

/** One instance per authenticated socket generation. No prefs, deferred writes or automatic retry. */
internal class WorkspaceDirectory(private val port: WorkspaceDirectoryPort?) {
    private val mutable = MutableStateFlow<DirectoryView>(if (port == null) DirectoryView.Offline else DirectoryView.Loading)
    val state = mutable.asStateFlow()
    private var epoch = 0L
    private var mutation = false
    private var memberTicket = 0L
    private var sharedScope = false
    private val shared = MutableStateFlow(false)
    val showShared = shared.asStateFlow()
    private val membership = MutableStateFlow<WorkspaceMembers?>(null)
    val members = membership.asStateFlow()
    private val memberFailure = MutableStateFlow(false)
    val membersFailed = memberFailure.asStateFlow()
    fun setShared(value: Boolean) {
        if (sharedScope != value) {
            memberTicket++
            membership.value = null
        }
        sharedScope = value
        shared.value = value
    }

    private val opened = MutableStateFlow<WorkspaceDoc?>(null)
    val document = opened.asStateFlow()
    private val documentError = MutableStateFlow(false)
    val documentFailed = documentError.asStateFlow()
    private var openTicket = 0L

    private fun activeId(): String? = (mutable.value as? DirectoryView.Ready)?.index?.activeId
    private fun stillActive(id: String): Boolean = !retired && port?.available == true && activeId() == id
    fun closeDocument() { openTicket++; opened.value = null; documentError.value = false }

    private var retired = false
    val mayChoose: Boolean get() = !retired && port?.writable == true
    fun retire() {
        retired = true
        epoch++
        memberTicket++
        membership.value = null
        closeDocument()
        mutable.value = DirectoryView.Offline
    }

    suspend fun refresh() = fetch()
    suspend fun choose(id: String) {
        val old = mutable.value as? DirectoryView.Ready ?: return
        if (!mayChoose || old.index.activeId == id || old.index.choices.none { it.id == id }) return
        fetch(choose = id)
    }
    suspend fun create(name: String) {
        if (mutable.value !is DirectoryView.Ready || !mayChoose || !validWorkspaceName(name)) return
        fetch(create = name.trim())
    }

    private suspend fun fetch(choose: String? = null, create: String? = null) {
        val api = port ?: return
        if (retired || mutation) return
        val n = ++epoch
        val oldId = activeId()
        mutation = choose != null || create != null
        membership.value = null
        closeDocument()
        mutable.value = DirectoryView.Loading // discard the previous workspace’s labels before any suspension
        try {
            if (!api.available) { mutable.value = DirectoryView.Offline; return }
            if (choose != null) check(api.choose(choose) == choose)
            val created = create?.let { api.create(it) }
            val index = api.index()
            if (retired || n != epoch) return
            if (!api.available) { mutable.value = DirectoryView.Offline; return }
            check(index.choices.size <= 100 && index.choices.distinctBy { it.id }.size == index.choices.size)
            check(index.choices.all { validWorkspaceId(it.id) && validWorkspaceLabel(it.title) })
            check(if (index.activeId == null) index.choices.isEmpty() else index.choices.any { it.id == index.activeId })
            if (choose != null) check(index.activeId == choose)
            if (created != null) check(index.choices.any { it.id == created && it.title == create } &&
                (oldId != null || index.activeId == created))
            if (choose != null || oldId == null && index.activeId != null) setShared(false)
            mutable.value = DirectoryView.Ready(index)
        } catch (e: CancellationException) {
            if (!retired && n == epoch) mutable.value = DirectoryView.Failed
            throw e
        } catch (e: Exception) {
            if (!retired && n == epoch) mutable.value = when {
                !api.available -> DirectoryView.Offline
                e is WorkspaceUnavailable -> DirectoryView.Unsupported
                else -> DirectoryView.Failed
            }
        } finally { mutation = false }
    }

    suspend fun loadMembers(id: String, offset: Int = 0) {
        val api = port ?: return
        if (!stillActive(id) || sharedScope || offset !in 0..10000) return
        val ticket = ++memberTicket
        membership.value = null
        memberFailure.value = false
        try {
            val result = api.sessions(id, offset)
            if (ticket != memberTicket || !stillActive(id) || sharedScope) return
            check(result.scope == id && result.entries.size <= PAGE_SIZE)
            check(result.entries.distinctBy { it.id }.size == result.entries.size &&
                result.entries.all { validWorkspaceId(it.id) && validWorkspaceLabel(it.title) })
            membership.value = WorkspaceMembers(id, result.entries, result.more, offset)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (ticket == memberTicket && stillActive(id)) memberFailure.value = true }
    }

    suspend fun openProduct(id: String, row: WorkspaceProduct) {
        val state = mutable.value as? DirectoryView.Ready ?: return
        if (!stillActive(id) || row !in state.entries) return
        val ticket = ++openTicket
        opened.value = null
        documentError.value = false
        try {
            val doc = port!!.document(id, row.id)
            if (ticket == openTicket && stillActive(id) && doc.id == row.id) opened.value = doc
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (ticket == openTicket && stillActive(id)) documentError.value = true }
    }

    suspend fun noteDemoSession(id: String, session: String) {
        val demo = port as? DemoWorkspacePort ?: return
        if (!stillActive(id)) return
        demo.noteNewSession(id, session)
        loadMembers(id)
    }

    suspend fun addChat(id: String, binding: TextAttachment, current: () -> Boolean): Boolean =
        withWorkspaceWrite(id, current) { live -> live.add(id, binding, current); true } == true

    suspend fun saveDocument(id: String, binding: TextAttachment, message: String, title: String,
        current: () -> Boolean): Boolean = withWorkspaceWrite(id, current) { live ->
        // Server acknowledges the canonical persisted ID and matching workspace.
        // Do not request document bytes until the user opens the artifact.
        validWorkspaceId(live.save(id, binding, message, title, current))
    } == true

    private suspend fun withWorkspaceWrite(id: String, current: () -> Boolean,
        work: suspend (WorkspaceDirectoryPort) -> Boolean): Boolean? {
        val api = port ?: return null
        if (mutation || !mayChoose || !stillActive(id) || !current()) return null
        mutation = true
        return try { work(api) && stillActive(id) && current() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
        finally { mutation = false }
    }

    /** Only called after the user opens the products disclosure; page calls return metadata, never bytes. */
    suspend fun loadPage(offset: Int) {
        val current = mutable.value as? DirectoryView.Ready ?: return
        val id = current.index.activeId ?: return
        val api = port ?: return
        if (retired || current.loadingProducts || offset !in 0..10000 || offset % PAGE_SIZE != 0) return
        val n = ++epoch
        mutable.value = current.copy(entries = emptyList(), offset = offset, more = false, loadingProducts = true, productError = false)
        try {
            val page = api.products(id, offset)
            if (retired || n != epoch) return
            if (!api.available) { mutable.value = DirectoryView.Offline; return }
            check(page.scope == id && page.entries.size <= PAGE_SIZE)
            check(!page.more || page.entries.size == PAGE_SIZE)
            check(page.entries.distinctBy { it.id }.size == page.entries.size)
            check(page.entries.all { validWorkspaceId(it.id) && validWorkspaceLabel(it.title, 255) && validWorkspaceLabel(it.kind, 64) })
            mutable.value = DirectoryView.Ready(current.index, page.entries, offset, page.more)
        } catch (e: CancellationException) {
            if (!retired && n == epoch) mutable.value = DirectoryView.Ready(current.index, offset = offset, productError = true)
            throw e
        } catch (_: Exception) {
            if (!retired && n == epoch) mutable.value = if (!api.available) DirectoryView.Offline else
                DirectoryView.Ready(current.index, offset = offset, productError = true)
        }
    }

    companion object { const val PAGE_SIZE = 50 }
}

internal fun validWorkspaceName(name: String) = name.trim().let {
    validWorkspaceLabel(it, 100) && it.encodeToByteArray().size <= 200 && it.none { c ->
        c.category in setOf(CharCategory.FORMAT, CharCategory.PRIVATE_USE, CharCategory.UNASSIGNED, CharCategory.SURROGATE)
    }
}

internal fun validWorkspaceId(id: String): Boolean =
    id.length in 1..128 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' || it == '.' || it == ':' }

internal fun validWorkspaceLabel(s: String, max: Int = 160): Boolean =
    s.length in 1..max && s.isNotBlank() && s.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

/** Isolated preview sample only. The live adapter must never fall back to it. */
internal class DemoWorkspacePort(
    private val demoChats: suspend () -> List<WorkspaceChatRef> = { emptyList() },
) : WorkspaceDirectoryPort {
    private val choices = mutableListOf(NamedWorkspace("demo-writing", "写作工作区"), NamedWorkspace("demo-design", "设计工作区"))
    private var active = choices[0].id
    private val newMembers = mutableMapOf<String, MutableSet<String>>()
    override val available = true
    override val writable = true
    override suspend fun index() = WorkspaceIndex(active, choices.toList())
    override suspend fun create(name: String): String {
        choices.firstOrNull { it.title == name }?.let { return it.id }
        require(choices.size < 100)
        val id = "demo-workspace-${choices.size}"
        choices.add(NamedWorkspace(id, name))
        return id
    }
    override suspend fun choose(id: String): String {
        require(choices.any { it.id == id })
        active = id
        return id
    }
    fun noteNewSession(workspace: String, id: String) {
        if (workspace == active) newMembers.getOrPut(workspace) { mutableSetOf() }.add(id)
    }

    override suspend fun sessions(id: String, offset: Int): WorkspaceSessionPage {
        require(id == active)
        val chats = demoChats().filterNot { it.id.startsWith("local-new-") }
        val designIds = setOf("s-audit", "s-vector", "s-wasm", "s-skin11", "s-u1a")
        val fixture = when (id) {
            choices[0].id -> chats.filterNot { it.id in designIds }
            choices[1].id -> chats.filter { it.id in designIds }
            else -> emptyList()
        }
        val selected = demoChats().filter { it.id in newMembers[id].orEmpty() }.filterNot { it in fixture }
        val all = selected + fixture
        return WorkspaceSessionPage(id, all.drop(offset).take(WorkspaceDirectory.PAGE_SIZE), offset + WorkspaceDirectory.PAGE_SIZE < all.size)
    }

    override suspend fun document(id: String, doc: String): WorkspaceDoc {
        val row = products(id, 0).entries.single { it.id == doc }
        return WorkspaceDoc(doc, row.title, if (id == choices[0].id) "# 发布说明\n\n- 整理预览"
            else "# 布局草图\n\n这是演示文档。")
    }
    override suspend fun products(id: String, offset: Int): WorkspaceProductPage {
        require(id == active)
        val rows = when (id) {
            choices[0].id -> listOf(WorkspaceProduct("demo-outline", "发布说明.md", "document"))
            choices[1].id -> listOf(WorkspaceProduct("demo-layout", "布局草图.md", "document"))
            else -> emptyList()
        }
        return WorkspaceProductPage(id, rows.drop(offset), false)
    }
}
