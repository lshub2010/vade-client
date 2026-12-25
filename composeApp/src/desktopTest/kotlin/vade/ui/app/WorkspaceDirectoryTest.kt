package vade.ui.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test

class WorkspaceDirectoryTest {
    @Test fun selectionRequiresAcknowledgementAndIndependentReadback() = runBlocking {
        val demo = DemoWorkspacePort()
        val directory = WorkspaceDirectory(demo)
        directory.refresh()
        val first = (directory.state.value as DirectoryView.Ready).index
        val next = first.choices.last().id
        directory.loadPage(0)
        check((directory.state.value as DirectoryView.Ready).entries.single().kind == "document")
        directory.choose(next)
        check((directory.state.value as DirectoryView.Ready).entries.isEmpty())
        directory.loadPage(0)
        check((directory.state.value as DirectoryView.Ready).let { it.index.activeId == next && it.entries.single().id == "demo-layout" })
        val liar = WorkspaceDirectory(object : WorkspaceDirectoryPort by demo {
            override suspend fun choose(id: String) = id
        })
        liar.refresh()
        liar.choose(first.choices.first().id)
        check(liar.state.value == DirectoryView.Failed)
    }

    @Test fun previousScopeCannotPublishLateMetadataOrChangeNewSelection() = runBlocking {
        val demo = DemoWorkspacePort()
        val old = CompletableDeferred<WorkspaceProductPage>()
        val dir = WorkspaceDirectory(object : WorkspaceDirectoryPort by demo {
            override suspend fun products(id: String, offset: Int) = old.await()
        })
        dir.refresh()
        val ix = (dir.state.value as DirectoryView.Ready).index
        val page = launch(start = CoroutineStart.UNDISPATCHED) { dir.loadPage(0) }
        dir.choose(ix.choices.last().id)
        old.complete(WorkspaceProductPage(ix.choices.first().id, listOf(WorkspaceProduct("old", "old.txt", "file")), false))
        page.join()
        check((dir.state.value as DirectoryView.Ready).let { it.index.activeId == ix.choices.last().id && it.entries.isEmpty() })
        dir.retire()
        dir.refresh()
        check(dir.state.value == DirectoryView.Offline)
    }

    @Test fun dialogDocumentsHaveIndependentScopeAndRequireExplicitOpen() = runBlocking {
        val demo = DemoWorkspacePort()
        val dir = WorkspaceDirectory(demo)
        dir.refresh()
        val a = (dir.state.value as DirectoryView.Ready).index
        val id = checkNotNull(a.activeId)
        check(dir.document.value == null)
        dir.loadPage(0)
        val item = (dir.state.value as DirectoryView.Ready).entries.single()
        dir.openProduct(id, item)
        check(dir.document.value?.id == item.id)
        dir.choose(a.choices.last().id)
        check(dir.document.value == null)
        dir.openProduct(id, item)
        check(dir.document.value == null)
    }

    @Test fun admissionRejectsUnknownDuplicateMalformedAndWrongScopeValues() = runBlocking {
        val demo = DemoWorkspacePort()
        var bad = WorkspaceIndex("x", listOf(NamedWorkspace("x", "one"), NamedWorkspace("x", "two")))
        val dir = WorkspaceDirectory(object : WorkspaceDirectoryPort by demo {
            override suspend fun index() = bad
            override suspend fun products(id: String, offset: Int) =
                WorkspaceProductPage("other", listOf(WorkspaceProduct("x", "private.txt", "file")), false)
        })
        dir.refresh()
        check(dir.state.value == DirectoryView.Failed)
        bad = WorkspaceIndex("/path", listOf(NamedWorkspace("/path", "not an opaque id")))
        dir.refresh()
        check(dir.state.value == DirectoryView.Failed)
        bad = WorkspaceIndex("ok", listOf(NamedWorkspace("ok", "plain")))
        dir.refresh()
        dir.choose("not-granted")
        dir.loadPage(0)
        check((dir.state.value as DirectoryView.Ready).let { it.productError && it.entries.isEmpty() })
    }
}
