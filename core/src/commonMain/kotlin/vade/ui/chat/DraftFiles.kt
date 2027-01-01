package vade.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import vade.ui.platform.PreferenceStore

/**
 * A picker grant expires with its owner. Retain only an ordered display leaf and, when
 * available, the confirmed blob ID. A receipt is never permission to reuse local bytes
 * or put a stale blob into a message. No paths, URIs, digests, progress or error strings.
 *
 * Only a verified pairing supplies [sealedRows]. In particular this must not fall back
 * to UI preferences, including browser localStorage, even when text drafts use them.
 */
internal class DraftFiles(private val sealedRows: PreferenceStore?) {
    private val memory = mutableMapOf<String, List<Receipt>>()

    fun restore(session: String): List<StagedAttachment> {
        val refs = memory.getOrPut(session) {
            runCatching { sealedRows?.read(DraftStore.filesKey(session))?.let(::decode) }.getOrNull().orEmpty()
        }
        return refs.mapIndexed { index, ref ->
            val local = "reselect-$index"
            val mime = "application/octet-stream"
            StagedAttachment(
                attachment = AttachmentView(local, ref.name, mime, AttachmentState.Failed,
                    detail = "需重新上传，请移除后重新选择"),
                part = ContentPart.File(ref.blob ?: local, ref.name, 0L, mime),
                uploadedDetail = "",
                requiresSelection = true,
            )
        }
    }

    fun save(session: String, staged: List<StagedAttachment>) {
        val refs = staged.mapNotNull { chip ->
            if (chip.pending == null && !chip.requiresSelection) return@mapNotNull null
            val id = when {
                chip.requiresSelection -> (chip.part as? ContentPart.File)?.fileId
                chip.attachment.state == AttachmentState.Uploaded -> chip.attachment.fileId
                else -> null
            }
            Receipt(displayName(chip.attachment.fileName), id?.takeIf(blob::matches))
        }
        if (refs == memory[session].orEmpty()) return
        memory[session] = refs
        val target = sealedRows ?: return
        val encoded = if (refs.isEmpty()) null else buildJsonArray {
            refs.forEach { ref ->
                add(buildJsonObject {
                    put("name", ref.name)
                    ref.blob?.let { put("blob", it) }
                })
            }
        }.toString()
        runCatching { target.write(DraftStore.filesKey(session), encoded) }
    }

    fun forget() = memory.clear()

    fun clear(session: String) {
        memory.remove(session)
        runCatching { sealedRows?.write(DraftStore.filesKey(session), null) }
    }

    private data class Receipt(val name: String, val blob: String?)

    private fun decode(record: String): List<Receipt> {
        require(record.length <= 16_384)
        val rows = Json.parseToJsonElement(record) as JsonArray
        require(rows.size <= ChatState.MAX_PER_TURN)
        return rows.map { raw ->
            val row = raw as JsonObject
            require(row.keys.all { it == "name" || it == "blob" })
            val name = (row.getValue("name") as JsonPrimitive).also { require(it.isString) }.content
            require(name == displayName(name))
            val id = row["blob"]?.let {
                require(it is JsonPrimitive && it.isString && blob.matches(it.content))
                it.content
            }
            Receipt(name, id)
        }
    }

    private fun displayName(name: String): String {
        val leaf = name.substringAfterLast('/').substringAfterLast('\\').trim()
        return leaf.takeIf {
            it.length in 1..255 && it != "." && it != ".." && it.none { c ->
                c.isISOControl() || c == ':' || c == '?' || c == '#' || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069'
            }
        } ?: "待重新选择的文件"
    }

    private companion object {
        val blob = Regex("blb_[0-9a-z]{26}")
    }
}
