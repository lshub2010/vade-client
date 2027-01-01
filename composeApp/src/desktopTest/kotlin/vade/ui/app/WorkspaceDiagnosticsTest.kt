package vade.ui.app

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.test.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import vade.ui.data.RealSessionState
import vade.ui.writeDiagnosticFile

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceDiagnosticsTest {
    private val offline = DiagnosticSnapshot(WorkspaceMode.Browser, DiagnosticState.DISCONNECTED, emptyList())
    private val noSave = DiagnosticSave { fail("A preview must not export") }

    @Test fun openingOrRefreshingAPreviewDoesNotAddEventsOrSave() {
        val link = MutableStateFlow<RealSessionState>(RealSessionState.Connected)
        val model = WorkspaceDiagnostics(WorkspaceMode.Desktop, link, noSave)
        val first = DiagnosticArchive.prepare(model.snapshot())
        val again = DiagnosticArchive.prepare(model.snapshot())
        assertEquals(0, first.count)
        assertEquals(DiagnosticState.CONNECTED, first.state)
        assertContentEquals(first.copyBytes(), again.copyBytes())
        assertEquals("timestamp_ms,event\n", first.files[1].content)
        assertEquals(0, link.subscriptionCount.value)
    }

    @Test fun theObservedWindowIsBoundedAndFrozenEvenAsTheLinkChanges() = runTest {
        val link = MutableStateFlow<RealSessionState>(RealSessionState.Disconnected)
        val model = WorkspaceDiagnostics(WorkspaceMode.Browser, link, noSave)
        val observer = backgroundScope.launch { model.observe() }
        runCurrent()
        repeat(137) { i ->
            link.value = RealSessionState.Reconnecting(i + 1, 123456789L)
            runCurrent()
        }
        link.value = RealSessionState.Connected
        runCurrent()
        val before = model.snapshot()
        assertEquals(100, before.events.size)
        assertEquals(99, before.events.count { it.state == DiagnosticState.RETRYING })
        assertEquals(DiagnosticState.CONNECTED, before.events.last().state)
        val zip = DiagnosticArchive.prepare(before)
        link.value = RealSessionState.Connecting
        runCurrent()
        assertEquals(DiagnosticState.CONNECTING, model.snapshot().events.last().state)
        assertEquals(DiagnosticState.CONNECTED, before.events.last().state)
        assertEquals("observed_events=100\nDISCONNECTED=0\nCONNECTING=0\nCONNECTED=1\nRETRYING=99\n",
            zip.files.last().content)
        assertEquals(101, zip.files[1].content.trimEnd().lines().size)
        assertTrue(zip.files[1].content.trimEnd().lines().drop(1).all { it.matches(Regex("[0-9]+,(CONNECTED|RETRYING)")) })
        observer.cancelAndJoin()
    }

    @Test fun sameEndpointNewSourceHasNoPreviousEventsAndDisposalStopsObservation() = runTest {
        val first = MutableStateFlow<RealSessionState>(RealSessionState.Connecting)
        val old = WorkspaceDiagnostics(WorkspaceMode.Desktop, first, noSave)
        val observer = backgroundScope.launch { old.observe() }
        runCurrent()
        first.value = RealSessionState.Connected
        runCurrent()
        observer.cancelAndJoin()
        val before = old.snapshot().events
        first.value = RealSessionState.Disconnected
        val next = MutableStateFlow<RealSessionState>(RealSessionState.Disconnected)
        val replacement = WorkspaceDiagnostics(WorkspaceMode.Desktop, next, noSave)
        val current = backgroundScope.launch { replacement.observe() }
        runCurrent()
        assertEquals(0, first.subscriptionCount.value)
        assertEquals(before, old.snapshot().events)
        assertEquals(listOf(DiagnosticState.DISCONNECTED), replacement.snapshot().events.map { it.state })
        current.cancelAndJoin()
    }

    @Test fun buildIdentityIsOnlyTheInjectedReleaseAndUtcStamp() {
        val stamp = "2026-12-13T16:16:48Z"
        val web = DiagnosticArchive.prepare(offline, "1.2.3-beta.1", stamp)
        assertEquals("Vade 1.2.3-beta.1\nbuild_id_utc=20261213161648\nplatform=Web\nconnection_state=DISCONNECTED\n",
            web.files.first().content)
        val desktop = DiagnosticArchive.prepare(offline.copy(mode = WorkspaceMode.Desktop), "1.2.3", stamp)
        assertTrue("platform=Desktop\n" in desktop.files.first().content)
        for (unsafe in listOf(
            "token KEY password", "1.2.3\n正文", "127.0.0.1", "https://private", "1.2.3-RC.cookie",
            "1.2.3-beta.1 file.txt", "1.2.3+" + "0".repeat(256), "=1", "２０２６",
        )) {
            val archive = DiagnosticArchive.prepare(offline, unsafe, unsafe)
            assertEquals("Vade unknown\nbuild_id_utc=unknown\nplatform=Web\nconnection_state=DISCONNECTED\n",
                archive.files.first().content)
            for (file in archive.files) {
                assertFalse(Regex("token|key|password|cookie|https?://|正文|附件", RegexOption.IGNORE_CASE)
                    .containsMatchIn(file.name + file.content))
            }
        }
        assertTrue("build_id_utc=unknown" in DiagnosticArchive.prepare(offline,
            "1.2.3", "2026-13-32T25:00:00Z").files[0].content)
    }

    @Test fun archiveIsReadableOfflineAndExactlyMatchesTheReviewedContentAndByteCount() {
        val events = (1..150).map { LinkObservation(it.toLong(), DiagnosticState.CONNECTING) }
        val zip = DiagnosticArchive.prepare(offline.copy(events = events))
        assertEquals(100, zip.count)
        assertEquals("51,CONNECTING", zip.files[1].content.lines()[1])
        assertEquals(listOf("app.txt", "connections.csv", "summary.log"), zip.files.map { it.name })
        val data = zip.copyBytes()
        assertEquals(data.size, zip.size)
        assertTrue(data.size in 1..DIAGNOSTIC_LIMIT && DIAGNOSTIC_LIMIT < 5_000_000)
        ZipInputStream(data.inputStream()).use { stream ->
            for (file in zip.files) {
                val entry = assertNotNull(stream.nextEntry)
                assertEquals(file.name, entry.name)
                assertEquals(ZipEntry.STORED, entry.method)
                assertEquals(file.size.toLong(), entry.size)
                assertEquals(file.content, stream.readBytes().decodeToString())
            }
            assertNull(stream.nextEntry)
        }
        data.fill(0)
        assertNotEquals(0.toByte(), zip.copyBytes().first())
    }

    @Test fun logRowsNeverCarryCsvFormulaeOrUnboundedNumbersOfEvents() {
        val items = List(500) { LinkObservation(if (it == 499) Long.MIN_VALUE else Long.MAX_VALUE, DiagnosticState.DISCONNECTED) }
        val bundle = DiagnosticArchive.prepare(offline.copy(events = items), "999.999.999-alpha.999", "2026-01-01T00:00:00Z")
        assertEquals(100, bundle.count)
        assertTrue(bundle.size < DIAGNOSTIC_LIMIT)
        assertEquals("0,DISCONNECTED", bundle.files[1].content.trimEnd().lines().last())
    }

    @Test fun desktopOnlyCreatesANewZipAndNeverReplacesAFile() {
        val temp = Files.createTempDirectory("vade-report-test").toFile()
        try {
            val target = temp.resolve(DIAGNOSTIC_NAME).toPath()
            val archive = DiagnosticArchive.prepare(offline)
            assertEquals(SaveOutcome.Saved, writeDiagnosticFile(target, archive))
            assertContentEquals(archive.copyBytes(), Files.readAllBytes(target))
            ZipFile(target.toFile()).use { zip ->
                assertEquals(3, zip.size())
                assertNull(zip.comment)
                for (file in archive.files) {
                    val entry = zip.getEntry(file.name)
                    assertNull(entry.extra)
                    assertEquals(file.content, zip.getInputStream(entry).use { it.readBytes().decodeToString() })
                }
            }
            val different = DiagnosticArchive.prepare(offline.copy(state = DiagnosticState.CONNECTING))
            assertEquals(SaveOutcome.Exists, writeDiagnosticFile(target, different))
            assertContentEquals(archive.copyBytes(), Files.readAllBytes(target))
            val invalid = temp.resolve("note.txt").toPath()
            assertEquals(SaveOutcome.InvalidName, writeDiagnosticFile(invalid, archive))
            assertFalse(Files.exists(invalid))
            if ("posix" in target.fileSystem.supportedFileAttributeViews()) {
                assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(target)))
                val link = Files.createSymbolicLink(temp.resolve("another.zip").toPath(), target)
                assertEquals(SaveOutcome.Exists, writeDiagnosticFile(link, different))
                assertContentEquals(archive.copyBytes(), Files.readAllBytes(target))
            }
        } finally { temp.deleteRecursively() }
    }
}
