package vade.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import vade.ui.protocol.*
import vade.ui.pages.sessions.SessionsSource
import vade.ui.pages.sessions.SessionsState

internal class LiveWorkspacePort(private val client: VadeClient, private val owner: VadeClient.CatalogOwner) :
    WorkspaceDirectoryPort {
    override val available get() = client.ownsCatalog(owner)
    override val writable get() = available && !owner.readOnly.value
    override suspend fun index(): WorkspaceIndex {
        val r = try { client.workspaceList(owner) } catch (e: VadeException) {
            if (e.isMethodMissing()) throw WorkspaceUnavailable()
            throw e
        }
        return WorkspaceIndex(r.activeId, r.rows.map { NamedWorkspace(it.id, it.title) })
    }
    override suspend fun choose(id: String) = client.workspaceChoose(owner, id) { available }
    override suspend fun create(name: String) = client.workspaceCreate(owner, name) { available }
    override suspend fun sessions(id: String, offset: Int): WorkspaceSessionPage {
        val r = client.workspacePage(owner, id, offset, documents = false)
        return WorkspaceSessionPage(id, r.rows.map { WorkspaceChatRef(it.id, it.title) }, r.hasMore)
    }
    override suspend fun products(id: String, offset: Int): WorkspaceProductPage {
        val r = client.workspacePage(owner, id, offset, documents = true)
        return WorkspaceProductPage(id, r.rows.map { WorkspaceProduct(it.id, it.title, "document") }, r.hasMore)
    }
    override suspend fun document(id: String, doc: String): WorkspaceDoc {
        val r = client.workspaceDocument(owner, id, doc)
        return WorkspaceDoc(r.id, r.title, r.content)
    }

    override suspend fun add(id: String, binding: TextAttachment, current: () -> Boolean) =
        client.workspaceAdd(owner, id, binding, current)

    override suspend fun save(id: String, binding: TextAttachment, message: String, title: String, current: () -> Boolean) =
        client.workspaceSave(owner, id, binding, message, title, current)
}

@Composable
internal fun rememberWorkspaceDirectory(client: VadeClient?, owner: VadeClient.CatalogOwner?, demo: SessionsSource?): WorkspaceDirectory {
    val port = remember(client, owner, demo) {
        when {
            demo != null -> DemoWorkspacePort {
                val list = demo.sessions.value as? SessionsState.Loaded ?: run {
                    demo.refresh()
                    demo.sessions.value as? SessionsState.Loaded
                }
                list?.groups.orEmpty().flatMap { group -> group.sessions.map { WorkspaceChatRef(it.id, it.title) } }
            }
            client != null && owner != null -> LiveWorkspacePort(client, owner)
            else -> null
        }
    }
    return rememberWorkspaceDirectory(port)
}
