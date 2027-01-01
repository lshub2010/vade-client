package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class PolicyEditorTest {
    private val address = "https://operator.example"
    private val limitKey = "evolve.daily_token_budget"
    private val tag = "\"limit-v1-${"a".repeat(32)}\""

    private fun row(
        key: String = limitKey, value: JsonPrimitive = JsonPrimitive(5000), etag: String = tag,
        source: String = "default", writable: Boolean = true, mode: String = "hot",
        min: Number? = 0, max: Number? = 1_000_000,
    ) = buildJsonObject {
        put("key", key); put("value", value); put("mode", mode); put("writable", writable)
        put("etag", etag); put("source", source)
        if (min != null) put("min", min)
        if (max != null) put("max", max)
    }
    private fun config(vararg items: JsonObject) = buildJsonObject { put("items", JsonArray(items.toList())) }

    @Test fun operatorBoundsAndExactTagsConstrainEveryWritableControl() {
        for (invalid in listOf(row(etag = "*"), row(etag = tag.trim('"')), row(etag = tag.replace("limit", "inject")),
            row(min = -1), row(max = 200_000_000), row(writable = false), row(source = "env"),
            row(source = "cli"), row(source = "elsewhere"), row(mode = "restart"))) {
            val item = assertNotNull(parseAdminPolicies(config(invalid))).single()
            assertFalse(item.writable)
            assertNull(item.proposal("1"))
        }
        assertNull(parseAdminPolicies(config(row(), row())))
        assertNull(parseAdminPolicies(config(row(value = JsonPrimitive("42")))))
        val future = row(key = "future.budget")
        val ok = assertNotNull(parseAdminPolicies(config(future, row()))).single()
        assertTrue(ok.writable)
        for (text in listOf("-1", "1.5", "1e3", "+1", "", "1000001", "0001", "null", "true"))
            assertNull(ok.proposal(text))
        assertEquals(JsonPrimitive(0), ok.proposal("0"))
        assertEquals(JsonPrimitive(1_000_000), ok.proposal("1000000"))
        assertNull(parseAdminPolicies(config(row(key = "memory.ttl_days")))?.single()?.proposal("4"))
    }

    @Test fun restartRowsAreSeparateReadOnlyAndNeverEchoUnexpectedServerData() = runBlocking {
        val values = listOf(
            row("memory.global_capacity", JsonPrimitive(7000)),
            row("memory.ttl_days", JsonPrimitive(0)),
            row("memory.embedding_model", JsonPrimitive("[redacted]")),
            row("memory.embedding_dim", JsonPrimitive(128), source = "env"),
            row("compaction.tail_mode", JsonPrimitive("full"), source = "core.toml"),
            row("skills.body_max_chars", JsonPrimitive(4096)),
            row("skills.active_limit", JsonPrimitive(32)),
        )
        // Deliberately advertise hot/write/tag on all seven. None grants a write.
        val http = HttpClient(MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/admin/api/config", request.url.encodedPath)
            respond(config(*values.toTypedArray()).toString())
        })
        val client = AdminClient(address, { "signed" }, http, resolveForRequest = { "signed" })
        try {
            val form = PolicyEditor(assertNotNull(client.policyAccess)) { true }
            form.refresh()
            assertEquals(listOf("7000", "0", "已配置（名称已隐藏）", "128", "full", "4096", "32"),
                form.rows.map { it.format() })
            assertTrue(form.rows[3].summary.contains("环境变量"))
            assertTrue(form.rows[4].summary.contains("部署配置"))
            assertTrue(form.sectionNote(form.rows.first().group).orEmpty().contains("模块实际使用的值可能不同"))
            for (item in form.rows) {
                assertTrue(item.summary.contains("只读 · 需重启"))
                assertFalse(item.writable)
                assertNull(item.tag)
                assertNull(item.proposal("3"))
                form.edit(item)
                assertNull(form.selected)
            }
            form.dispose()
        } finally { client.close() }
    }

    @Test fun missingRestartRowsAreNotFabricatedAndInvalidValuesLeaveOtherControlsUsable() {
        val model = "memory.embedding_model"
        val empty = row(model, JsonPrimitive(""), mode = "restart", writable = false)
        assertEquals("未指定", assertNotNull(parseAdminPolicies(config(empty))).single().format())
        for (invalid in listOf(
            row(model, JsonPrimitive("https://example.invalid/private")),
            row("compaction.tail_mode", JsonPrimitive("private")),
            row("skills.active_limit", JsonPrimitive(false)),
            row("skills.body_max_chars", JsonPrimitive(255)),
            row("memory.ttl_days", JsonPrimitive(-1)),
            JsonObject(empty - "value"),
        )) {
            val policies = assertNotNull(parseAdminPolicies(config(row(), invalid)))
            assertEquals(2, policies.size)
            assertTrue(policies.first().writable)
            assertEquals("未能核验", policies.last().value)
            assertFalse(policies.last().summary.contains("private"))
        }
        assertEquals(listOf(limitKey), assertNotNull(parseAdminPolicies(config(row()))).map { it.key })
    }

    @Test fun modelChoicesAndCompressionRatiosComeFromTheManagementSnapshotOnly() {
        val model = row("llm.default_model", JsonPrimitive(""), tag.replace("limit", "model"))
        val choices = JsonObject(model + ("values" to buildJsonArray { add(""); add("valid/id"); add("bad"); add("valid/id") }))
        val rule = assertNotNull(parseAdminPolicies(config(choices))).single()
        assertEquals(listOf("", "valid/id"), rule.choices)
        assertEquals("valid/id", rule.proposal("valid/id")?.content)
        assertNull(rule.proposal("another/model"))
        val threshold = row("compaction.threshold", JsonPrimitive(0.5), tag.replace("limit", "compact"), max = 1)
        val lower = row("compaction.target_ratio", JsonPrimitive(0.35), tag.replace("limit", "compact"), max = 1)
        val compact = assertNotNull(parseAdminPolicies(config(threshold, lower)))
        val t = compact.first()
        assertNotNull(t.proposal("0.31"))
        assertNull(t.proposal("1.0"))
        assertNull(t.proposal("NaN"))
    }

    @Test fun risksFollowTypedValuesEvenWhenTheCurrentSourceIsReadOnly() {
        val rows = assertNotNull(parseAdminPolicies(config(
            row("evolve.enabled", JsonPrimitive(false), source = "env"),
            row("evolve.nudge_interval", JsonPrimitive(5), source = "cli", min = 5, max = 50),
            row(value = JsonPrimitive(0), writable = false),
            row("evolve.daily_budget_skills", JsonPrimitive(0), max = 20),
            row("evolve.flush_min_turns", JsonPrimitive(5), min = 2, max = 20),
        )))
        assertEquals(listOf(PolicyRisk.PauseEvolution, PolicyRisk.FrequentReview, PolicyRisk.NoDailyLimit),
            rows.filterNot { it.writable }.map { it.currentRisk })
        assertEquals(2, rows.count { it.writable && it.currentRisk == null })
        assertNull(parseAdminPolicies(config(row("evolve.enabled", JsonPrimitive("false")))))
        assertNull(parseAdminPolicies(config(row("evolve.nudge_interval", JsonPrimitive("5")))))
        assertNull(parseAdminPolicies(config(row(value = JsonPrimitive("0")))))
    }

    @Test fun riskyProposalsNeedReviewAndOnlyTheirExactWritesCarryConfirmation() = runBlocking {
        val cases = listOf(
            Triple(row("evolve.enabled", JsonPrimitive(true), min = null, max = null),
                JsonPrimitive(false), PolicyRisk.PauseEvolution),
            Triple(row("evolve.nudge_interval", JsonPrimitive(6), min = 5, max = 50),
                JsonPrimitive(5), PolicyRisk.FrequentReview),
            Triple(row(value = JsonPrimitive(1)), JsonPrimitive(0), PolicyRisk.NoDailyLimit),
        )
        for ((initial, risky, risk) in cases) {
            val safe = initial.getValue("value").jsonPrimitive
            var value = safe
            val writes = mutableListOf<JsonObject>()
            val http = HttpClient(MockEngine { req ->
                if (req.method == HttpMethod.Get) {
                    respond(config(JsonObject(initial + ("value" to value))).toString())
                } else {
                    assertEquals(HttpMethod.Put, req.method)
                    assertEquals(tag, req.headers[HttpHeaders.IfMatch])
                    val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                    writes += body
                    value = body.getValue("value").jsonPrimitive
                    respond("""{"applied":true,"needs_restart":false}""")
                }
            })
            val client = AdminClient(address, { "signed" }, http, resolveForRequest = { "signed" })
            try {
                val form = PolicyEditor(assertNotNull(client.policyAccess)) { true }
                form.refresh()
                assertNull(form.rows.single().currentRisk)
                form.edit(form.rows.single())
                form.update(risky.content)
                assertEquals(risk, form.proposedRisk)
                form.confirm()
                form.propose()
                assertTrue(assertNotNull(form.question).contains(risk.explanation))
                assertEquals(risk, form.proposedRisk)
                assertTrue(risk.confirmLabel.startsWith("确认") && risk.confirmLabel != "确认修改")
                form.cancel()
                assertNull(form.proposedRisk)
                form.confirm()
                assertTrue(writes.isEmpty())
                form.edit(form.rows.single())
                form.update(risky.content); form.propose(); form.confirm()
                assertEquals(risk, form.rows.single().currentRisk)
                assertNull(form.proposedRisk)
                form.edit(form.rows.single())
                assertNull(form.proposedRisk) // The unchanged current value is not a proposal.
                form.update(safe.content); form.propose()
                assertNull(form.proposedRisk)
                form.confirm()
                assertNull(form.rows.single().currentRisk)
                val key = initial.getValue("key")
                assertEquals(listOf(
                    buildJsonObject { put("key", key); put("value", risky); put("confirm", true) },
                    buildJsonObject { put("key", key); put("value", safe) },
                ), writes)
                form.dispose()
            } finally { client.close() }
        }
    }

    @Test fun aConfirmedZeroRequiresAnExplicitWarningAndNeverClaimsAnAcknowledgement() = runBlocking {
        var value = 5000
        var puts = 0
        val http = HttpClient(MockEngine { req ->
            assertEquals("/admin/api/config", req.url.encodedPath)
            if (req.method == HttpMethod.Get) {
                respond(config(row(value = JsonPrimitive(value))).toString())
            } else {
                puts++
                assertEquals(HttpMethod.Put, req.method)
                assertEquals(tag, req.headers[HttpHeaders.IfMatch])
                val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                assertEquals(setOf("key", "value", "confirm"), body.keys)
                assertEquals(JsonPrimitive(true), body["confirm"])
                assertEquals(JsonPrimitive(0), body["value"])
                assertEquals(JsonPrimitive(limitKey), body["key"])
                value = 0
                respond("""{"applied":true,"needs_restart":false,"delivery":"sent_unconfirmed","audit_unavailable":true}""")
            }
        })
        val client = AdminClient(address, { "signed" }, http, resolveForRequest = { "signed" })
        try {
            val form = PolicyEditor(assertNotNull(HttpAdminApi(client).policyAccess)) { true }
            form.refresh()
            form.edit(form.rows.single())
            form.update("0")
            form.confirm()
            assertEquals(0, puts)
            form.propose()
            assertTrue(form.question.orEmpty().contains("增加费用"))
            form.update("4")
            form.confirm()
            assertEquals(0, puts)
            form.update("0"); form.propose(); form.confirm(); form.confirm()
            assertEquals(1, puts)
            assertEquals("0", form.rows.single().value)
            assertTrue(form.notice.orEmpty().contains("尚无模块回执"))
            assertTrue(form.notice.orEmpty().contains("审计记录不可用"))
            form.dispose()
            assertTrue(form.rows.isEmpty())
        } finally { client.close() }
    }

    @Test fun staleWritesReloadWithoutRetryAndRetiredLoginsCannotCommit() = runBlocking {
        var current = true
        var reads = 0
        var writes = 0
        val http = HttpClient(MockEngine { request ->
            if (request.method == HttpMethod.Get) {
                reads++
                respond(config(row(value = JsonPrimitive(if (reads == 1) 5000 else 4000))).toString())
            } else {
                writes++
                respond("""{"code":"TOOL_CONFLICT","message":"changed"}""", HttpStatusCode.Conflict)
            }
        })
        val client = AdminClient(address, { "signed" }, http, resolveForRequest = { "signed" })
        try {
            val editor = PolicyEditor(assertNotNull(client.policyAccess)) { current }
            editor.refresh()
            editor.edit(editor.rows.single())
            editor.update("3000"); editor.propose(); editor.confirm()
            assertEquals(2, reads)
            assertEquals(1, writes)
            assertTrue(editor.notice.orEmpty().contains("其他管理员"))
            assertEquals("4000", editor.rows.single().value)
            editor.edit(editor.rows.single()); editor.update("3000"); editor.propose()
            current = false
            editor.confirm()
            assertEquals(1, writes)
        } finally { client.close() }
    }
}
