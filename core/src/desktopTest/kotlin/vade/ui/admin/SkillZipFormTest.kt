package vade.ui.admin

import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class SkillZipFormTest {
    private val bytes = byteArrayOf(80, 75, 3, 4, 1)
    private val sha = adminSha256(bytes)
    private val tag = "\"skill-zip-v1-${"a".repeat(64)}\""
    private val token = "b".repeat(64)
    private val text = "---\nname: demo\n---\n# 测试"
    private val note = "<p>raw</p> [no](https://example.invalid/) 🧭"
    private val password = "synthetic 🔐"
    private val time = TestTimeSource()
    private var live = true
    private var generation = Any()
    private fun owner(post: ZipPost) = SkillZipOwner("https://127.0.0.1:8444", "identity", "device", { live }, {
        val initial = generation
        val same = { initial === generation }
        same
    }, post)
    private fun new(owner: SkillZipOwner, review: Boolean = false) =
        SkillZipForm(owner, if (review) "demo" else null, if (review) 0 else null, time) { true }

    private fun archive(proof: String = tag, third: Boolean = false) = buildJsonObject {
        put("document", text); put("sha256", sha); put("etag", proof)
        putJsonArray("entries") {
            val files = listOf("SKILL.md" to text, "references/a.txt" to note)
            for ((path, content) in if (third) files + ("references/b.txt" to "third") else files) addJsonObject {
                val data = content.encodeToByteArray()
                put("path", path); put("bytes", data.size); put("sha256", adminSha256(data))
                if (path != "SKILL.md") put("text", content)
            }
        }
    }
    private fun preview(conflict: Boolean = false) = buildJsonObject {
        put("name", "demo"); put("preview_token", if (conflict) "" else token)
        put("valid", true); put("conflict", conflict)
        if (conflict) put("conflict_with", "active") else put("conflict_with", JsonNull)
        putJsonObject("frontmatter") { put("name", "demo") }
        putJsonArray("files") { add("references/a.txt") }
        putJsonArray("missing_tools") { add("tool/read") }
        putJsonArray("missing_sections") {}
        put("zip_review", archive())
    }
    private fun review(proof: String = tag, third: Boolean = false) = buildJsonObject {
        put("name", "demo"); put("pending_revision", 0); put("zip_review", archive(proof, third))
    }
    private suspend fun SkillZipForm.load() {
        assertTrue(startPicking())
        val file = SkillZipSelection.read(bytes.inputStream())
        selected(file)
        preview(file)
    }
    private fun SkillZipForm.allow(choice: ZipChoice): ZipDecision {
        val item = assertNotNull(view)
        item.files.forEach { fileShown(item, it) }
        propose(item, choice, "no")
        assertNull(decision)
        acknowledge(item, true)
        propose(item, choice, "no")
        return assertNotNull(decision)
    }

    @Test fun pickerLimitsDuplicatesAndNoCredentialsInStringRepresentations() {
        assertEquals(1_048_576, SkillZipSelection.read(bytes.copyOf(1_048_576).inputStream()).size)
        assertFails { SkillZipSelection.read(bytes.copyOf(1_048_577).inputStream()) }
        assertFails { SkillZipSelection.read("not an archive".byteInputStream()) }
        assertFails { parseSkillZipReply("""{"a":"foo","\u0061":2}""".encodeToByteArray()) }
        assertFails { parseSkillZipReply(byteArrayOf(-1)) }
        assertEquals(preview(), parseSkillZipReply(preview().toString().encodeToByteArray()))
        val request = SkillZipRequest.review("demo", 0, password)
        assertFalse(request.toString().contains(password))
        assertFails { SkillZipRequest.review("demo/other", 0, password) }
        assertTrue(SkillZipRequest.validPassword("🧭".repeat(256)))
        assertFalse(SkillZipRequest.validPassword("🧭".repeat(257)))
        assertFalse(SkillZipRequest.validPassword("\uD800"))
        assertTrue(possibleZipReview("demo", 0, true, "install", ""))
        assertFalse(possibleZipReview("demo", 0, true, "install", "normal"))
        assertFalse(possibleZipReview("demo", 0, true, "proposal", ""))
    }

    @Test fun rejectAlteredMaterialAndIncorrectRevisionOrManifest() {
        val raw = preview().toString()
        assertEquals(listOf(text, note), projectZip(preview(), sha, null, null).view.files.map { it.text })
        for (wire in listOf(
            raw.replace("测试", "改变"), raw.replace("<p>", "<b>"), raw.replace(sha, token),
            raw.replace("references/a.txt", "../a.txt"), raw.replace("skill-zip-v1-", "skill-zip-v2-"),
            raw.replace("a".repeat(64), sha), raw.replace("\"files\":[\"references/a.txt\"]", "\"files\":[]"),
            raw.replace("\"valid\":true", "\"valid\":\"true\""),
        )) assertFails { projectZip(parseSkillZipReply(wire.encodeToByteArray()), sha, null, null) }
        assertFails { projectZip(review(), null, "other", 0) }
        assertFails { projectZip(review(), null, "demo", 1) }
        assertFails { projectZip(JsonObject(review() + ("pending_revision" to JsonPrimitive("0"))), null, "demo", 0) }
    }

    @Test fun exactRawPreviewAndOneShotPendingOnlyAfterAcknowledgement() = runBlocking {
        var count = 0
        val owner = owner { call, active ->
            assertTrue(active())
            when (++count) {
                1 -> {
                    assertEquals("/admin/api/skills/install/preview", call.path)
                    assertContentEquals(bytes, call.bytes)
                    assertEquals("application/zip", call.type)
                    assertNull(call.tag)
                    SkillZipReply(200, preview())
                }
                2 -> {
                    assertEquals("/admin/api/skills/install", call.path)
                    assertEquals("application/json", call.type)
                    assertEquals(tag, call.tag)
                    assertEquals(buildJsonObject { put("preview_token", token) }, parseSkillZipReply(call.bytes))
                    SkillZipReply(200, buildJsonObject {
                        put("name", "demo"); put("origin", "install"); put("status", "pending"); put("revision", 0)
                    })
                }
                else -> fail("retried")
            }
        }
        val form = new(owner)
        form.load()
        val action = form.allow(ZipChoice.Install)
        assertFalse(action.label.contains(token) || action.label.contains(tag))
        assertEquals(1, count)
        form.confirm(action)
        form.confirm(action)
        assertTrue(form.success)
        assertNull(form.view)
        assertEquals(2, count)
    }

    @Test fun laterReviewNeedsFreshPasswordAndDistinctTagEvenOnSameAccess() = runBlocking {
        var count = 0
        val fresh = "\"skill-zip-v1-${"c".repeat(64)}\""
        val owner = owner { call, active ->
            assertTrue(active())
            when (++count) {
                1 -> SkillZipReply(200, preview())
                2, 3 -> {
                    assertEquals("/admin/api/skills/demo/review", call.path)
                    assertEquals(buildJsonObject { put("revision", 0); put("password", password) },
                        parseSkillZipReply(call.bytes))
                    assertNull(call.tag)
                    SkillZipReply(200, review(if (count == 2) tag else fresh))
                }
                4 -> {
                    assertEquals("/admin/api/skills/demo/reject", call.path)
                    assertEquals(buildJsonObject { put("revision", 0); put("reason", "no") }, parseSkillZipReply(call.bytes))
                    assertEquals(fresh, call.tag)
                    SkillZipReply(200, buildJsonObject { put("ok", true) })
                }
                else -> fail("unexpected repeat")
            }
        }
        val first = new(owner)
        first.load()
        val old = first.allow(ZipChoice.Install)
        val reused = new(owner, true)
        first.confirm(old)
        reused.review(password)
        assertTrue(reused.finished)
        assertNull(reused.view)
        val form = new(owner, true)
        form.review(password)
        form.confirm(form.allow(ZipChoice.Reject))
        assertTrue(form.success)
        assertEquals(4, count)
    }

    @Test fun skippedPageIsNotAcknowledgedAndAnExactNewSnapshotResetsVisits() = runBlocking {
        var requests = 0
        val owner = owner { call, _ ->
            assertTrue(call.path.endsWith("/review"))
            val nonce = if (requests++ == 0) tag else "\"skill-zip-v1-${"d".repeat(64)}\""
            SkillZipReply(200, review(nonce, third = true))
        }
        val first = new(owner, true)
        first.review(password)
        val exact = assertNotNull(first.view)
        assertEquals(3, exact.files.size)
        first.fileShown(exact, exact.files.first())
        first.fileShown(exact, exact.files.last())
        first.fileShown(exact, exact.files.last())
        assertFalse(first.viewedAll(exact))
        first.acknowledge(exact, true)
        first.propose(exact, ZipChoice.Approve)
        assertFalse(first.checked)
        assertNull(first.decision)
        first.fileShown(exact, exact.files[1])
        assertTrue(first.viewedAll(exact))
        first.acknowledge(exact, true)
        first.propose(exact, ZipChoice.Approve)
        val old = assertNotNull(first.decision)
        val next = new(owner, true)
        next.review(password)
        val renewed = assertNotNull(next.view)
        first.confirm(old) // newer generation/panel invalidates an old decision before any POST
        exact.files.forEach { next.fileShown(exact, it); next.fileShown(renewed, it) }
        assertFalse(next.viewedAll(renewed)) // stale objects from identical bytes do not count
        renewed.files.forEach { next.fileShown(renewed, it) }
        assertTrue(next.viewedAll(renewed))
        generation = Any()
        next.tick()
        assertFalse(next.viewedAll(renewed))
        assertEquals(2, requests)
    }

    @Test fun rotationCancellationExpiryAndLostResponseCannotReplay() = runBlocking {
        for (mode in listOf("rotate", "expire", "cancel", "stop", "after-send", "lost", "denied", "conflict")) {
            var count = 0
            val owner = owner { _, active ->
                count++
                if (count == 1) {
                    if (mode == "denied") SkillZipReply(415, null)
                    else SkillZipReply(200, preview(mode == "conflict"))
                } else {
                    if (mode == "after-send") { generation = Any(); assertFalse(active()) }
                    throw java.io.IOException("private $password")
                }
            }
            val form = new(owner)
            form.load()
            if (mode == "denied" || mode == "conflict") {
                form.view?.let { form.acknowledge(it, true); form.propose(it, ZipChoice.Install) }
                assertNull(form.decision)
                assertEquals(1, count)
                continue
            }
            val action = form.allow(ZipChoice.Install)
            when (mode) {
                "rotate" -> generation = Any()
                "expire" -> time += 60.seconds
                "cancel" -> form.cancel()
                "stop" -> owner.stop()
            }
            form.confirm(action); form.confirm(action)
            assertEquals(if (mode == "after-send" || mode == "lost") 2 else 1, count)
            assertFalse(form.success)
            assertNull(form.view)
            assertFalse(form.notice.orEmpty().contains(password))
        }
    }
}
