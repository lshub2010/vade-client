package vade.ui.admin

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull

/**
 * A decision on the installed skill, NOT a decision on an incoming proposal.
 * Legacy C-08 changes are by name, not by revision. Re-read the reviewed
 * snapshot and the final state, but never claim this is a transactional CAS.
 */
class SkillMaintenance private constructor(
    private val access: SkillInstallAccess,
    private val snapshot: SkillDetail,
    private val revision: Int?,
    private val current: () -> Boolean,
) {
    class Receipt internal constructor(val verified: Boolean, val message: String)
    private val used = MutableStateFlow(false)
    private val name get() = snapshot.name
    private val api = HttpAdminApi(access.client)
    val confirmLabel = if (revision == null) "确认卸载" else "确认回滚"
    val description: String = if (revision == null)
        "从 ${access.target} 卸载「$name」（当前 r${snapshot.revision}）？\n" +
            "按名称处理，同名待审提案也会一起移入服务端回收区。此处不能一键还原；只想暂停时请改用停用。"
    else "在 ${access.target} 用「$name」的 r$revision 生成下一版（当前 r${snapshot.revision}）？\n" +
        "历史条目只提供版本号和大小，无法在这里核对旧正文。回滚会立即改动当前版本，不会先进入待审。"

    override fun toString(): String = "SkillMaintenance(<reviewed>)"

    suspend fun confirm(): Receipt {
        if (!used.compareAndSet(false, true) || !current()) return changed()
        var submitted = false
        return try {
            val raw = (access.client.get("/admin/api/skills/${name.encodeURLPathPart()}",
                JsonObject.serializer()) as? AdminResult.Ok)?.value ?: return changed()
            // Older servers omitting proposal fields cannot prove there is no pending update.
            if (raw["pending_revision"] != JsonNull || raw["pending_diff"] != JsonNull ||
                raw["revision"] != JsonPrimitive(snapshot.revision) ||
                raw["body"] != JsonPrimitive(snapshot.body)) return changed()
            val checked = AdminJson.decodeFromJsonElement(SkillDetail.wireSerializer, raw)
            if (!current() || checked != snapshot || !eligible(checked)) return changed()
            submitted = true
            if (revision == null) remove() else restore(revision)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (submitted) unknown() else changed() }
    }

    private suspend fun remove(): Receipt {
        val reply = access.client.send(HttpMethod.Delete, "/admin/api/skills/${name.encodeURLPathPart()}",
            JsonObject.serializer())
        if (!current() || (reply as? AdminResult.Ok)?.value?.get("ok") != JsonPrimitive(true)) return unknown()
        // A malformed "empty" list must not validate removal.
        val list = (access.client.get("/admin/api/skills", JsonObject.serializer()) as? AdminResult.Ok)?.value
        val items = list?.get("items") as? JsonArray ?: return unknown()
        if (!current() || items.any { entry ->
                val id = ((entry as? JsonObject)?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content
                id.isNullOrBlank() || id == name
            }) return unknown()
        return Receipt(true, "已卸载「$name」。已核对列表，文件由管理面保留在回收区。")
    }

    private suspend fun restore(old: Int): Receipt {
        val receipt = (api.rollbackSkill(name, old) as? AdminResult.Ok)?.value ?: return unknown()
        if (!current() || receipt.name != name || receipt.status != snapshot.status ||
            receipt.revision != snapshot.revision + 1) return unknown()
        val result = (api.getSkill(name) as? AdminResult.Ok)?.value ?: return unknown()
        val expected = snapshot.history.single { it.revision == old }.bytes
        // The history index counts entire SKILL.md files, including YAML. Detail.body
        // is only the parsed (possibly truncated) body. Verify append semantics,
        // not an invalid byte comparison between two different projections.
        val appended = SkillHistoryEntry(receipt.revision, expected)
        if (!current() || !eligible(result) || result.name != name || result.status != snapshot.status ||
            result.revision != receipt.revision || result.history != snapshot.history + appended) return unknown()
        return Receipt(true, "已回滚「$name」。服务端按 r$old 新建了 r${receipt.revision}，已核对历史索引。")
    }

    private fun changed() = Receipt(false, "未能核对原绑定和技能版本，未提交。请从列表重新查看。")
    private fun unknown() = Receipt(false, "操作结果未确认。请刷新列表，不要重复提交。")

    companion object {
        fun eligible(row: SkillDetail): Boolean = row.status in setOf("active", "disabled") &&
            validReviewName(row.name) && row.revision in 0 until Int.MAX_VALUE &&
            row.body.isNotBlank() && row.pending_revision == null && row.pending_diff == null

        fun canRollback(row: SkillDetail, entry: SkillHistoryEntry): Boolean =
            eligible(row) && entry.revision in 1 until row.revision && entry.bytes > 0 &&
                row.history.singleOrNull { it.revision == entry.revision } == entry

        fun rollback(access: SkillInstallAccess, row: SkillDetail, entry: SkillHistoryEntry,
                     current: () -> Boolean): SkillMaintenance? =
            if (current() && canRollback(row, entry)) SkillMaintenance(access, row, entry.revision, current) else null

        fun uninstall(access: SkillInstallAccess, row: SkillDetail, typed: String,
                      current: () -> Boolean): SkillMaintenance? =
            if (current() && eligible(row) && typed == row.name) SkillMaintenance(access, row, null, current) else null
    }
}
