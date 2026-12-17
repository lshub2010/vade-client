package vade.ui.admin

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.json.*

private const val ROOT = "/admin/api/skills/"
private const val ZIP_MAX = 1_048_576
private val namePattern = Regex("[a-z][a-z0-9-]{1,31}") // C-11 subset of C-08 path components
private val digest = Regex("[a-f0-9]{64}")
private val tagPattern = Regex("\"skill-zip-v1-[a-f0-9]{64}\"")
private val reference = Regex("references/[A-Za-z0-9][A-Za-z0-9_-]{0,63}\\.(md|txt)")

/** A hint for rendering an optional native action, never evidence that this row is a ZIP. */
fun possibleZipReview(name: String, revision: Int, pending: Boolean, origin: String, description: String) =
    pending && revision >= 0 && origin == "install" && description.isEmpty() && namePattern.matches(name)

/** One user selection. No unzip, file paths, remote downloads, persistence, or implicit upload. */
class SkillZipSelection private constructor(private var data: ByteArray?) {
    val size = checkNotNull(data).size
    val sha256 = adminSha256(checkNotNull(data))
    internal fun take(): ByteArray = checkNotNull(data).also { data = null }
    fun clear() { data?.fill(0); data = null }

    companion object {
        fun read(input: InputStream): SkillZipSelection {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            try {
                while (true) {
                    val n = input.read(buf, 0, minOf(buf.size, ZIP_MAX - out.size() + 1))
                    if (n < 0) break
                    require(n > 0 && n + out.size() <= ZIP_MAX)
                    out.write(buf, 0, n)
                }
                val data = out.toByteArray()
                require(data.size > 4 && data[0] == 80.toByte() && data[1] == 75.toByte() &&
                    data[2] == 3.toByte() && data[3] == 4.toByte())
                return SkillZipSelection(data)
            } finally { buf.fill(0) }
        }
    }
}

internal class SkillZipRequest private constructor(
    val path: String, val bytes: ByteArray, val tag: String?, val largeReply: Boolean, val type: String,
) {
    companion object {
        fun preview(input: SkillZipSelection) = SkillZipRequest(
            ROOT + "install/preview", input.take(), null, true, "application/zip",
        )
        fun review(name: String, revision: Int, password: String): SkillZipRequest {
            require(namePattern.matches(name) && revision >= 0 && validPassword(password))
            val body = buildJsonObject { put("revision", revision); put("password", password) }
            val bytes = body.toString().encodeToByteArray(throwOnInvalidSequence = true)
            require(bytes.size <= 4096)
            return SkillZipRequest("$ROOT$name/review", bytes, null, true, "application/json")
        }
        fun validPassword(value: String) = value.length in 1..512 &&
            value.codePointCount(0, value.length) in 1..256 &&
            runCatching { value.encodeToByteArray(throwOnInvalidSequence = true).size <= 1024 }.getOrDefault(false)

        fun commit(snapshot: ZipSnapshot, choice: ZipChoice, note: String): SkillZipRequest {
            val view = snapshot.view
            val revision = view.revision
            val path = when (choice) {
                ZipChoice.Install -> {
                    require(revision == null && !view.conflict && snapshot.token?.matches(digest) == true)
                    ROOT + "install"
                }
                ZipChoice.Approve, ZipChoice.Reject -> {
                    require(revision != null && revision >= 0 && namePattern.matches(view.name) && snapshot.token == null)
                    ROOT + view.name + if (choice == ZipChoice.Approve) "/approve" else "/reject"
                }
            }
            require(tagPattern.matches(snapshot.tag))
            val payload = buildJsonObject {
                if (revision == null) put("preview_token", checkNotNull(snapshot.token))
                else {
                    put("revision", revision)
                    if (choice == ZipChoice.Reject) {
                        require(note.isNotBlank() && note.length <= 300 && note.isDocumentText())
                        put("reason", note)
                    }
                }
            }
            return SkillZipRequest(path, payload.toString().encodeToByteArray(), snapshot.tag, false, "application/json")
        }
    }
}

internal class SkillZipReply(val code: Int, val body: JsonObject?)

/** The generic JSON reader is last-key-wins. Do not let ambiguous keys authorize a review. */
internal fun parseSkillZipReply(bytes: ByteArray): JsonObject {
    require(bytes.size <= 5 * 1024 * 1024)
    val wire = bytes.decodeToString(throwOnInvalidSequence = true)
    var quoted = false
    var escape = false
    var depth = 0
    var keys = 0
    var elements = 1
    for (c in wire) {
        if (escape) { escape = false; continue }
        if (quoted && c == '\\') { escape = true; continue }
        if (c == '"') { quoted = !quoted; continue }
        if (!quoted) when (c) {
            '{', '[' -> require(++depth <= 8)
            '}', ']' -> require(--depth >= 0)
            ':' -> keys++
            ',' -> require(++elements <= 32_768)
        }
    }
    require(depth == 0 && !quoted)
    fun fields(node: JsonElement): Int = when (node) {
        is JsonObject -> node.size + node.values.sumOf { fields(it) }
        is JsonArray -> node.sumOf { fields(it) }
        else -> 0
    }
    return AdminJson.parseToJsonElement(wire).jsonObject.also { require(fields(it) == keys) }
}

internal class ZipSnapshot(val view: ZipView, val tag: String, val token: String?)
class ZipView internal constructor(
    val name: String, val revision: Int?, val sha256: String, files: List<ZipText>,
    missingTools: List<String>, val conflict: Boolean,
) {
    val files: List<ZipText> = java.util.Collections.unmodifiableList(files)
    val missingTools: List<String> = java.util.Collections.unmodifiableList(missingTools)
}
class ZipText internal constructor(val path: String, val size: Int, val sha256: String, val text: String)

private fun JsonElement.string() = jsonPrimitive.let { require(it.isString); it.content }
private fun JsonObject.str(key: String) = getValue(key).string()
private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.let {
    require(!it.isString && it.content.matches(Regex("0|[1-9][0-9]*")))
    it.content.toInt()
}
private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.string() }

/** Verify typed, complete review material before any text or action is disclosed to the screen. */
internal fun projectZip(
    raw: JsonObject, selectionSha: String?, expectedName: String?, revision: Int?,
): ZipSnapshot {
    val name = raw.str("name")
    require(namePattern.matches(name))
    val archive = raw.getValue("zip_review").jsonObject
    require(archive.keys == setOf("sha256", "etag", "document", "entries"))
    val sha = archive.str("sha256")
    val tag = archive.str("etag")
    require(digest.matches(sha) && tagPattern.matches(tag) && !tag.contains(sha))
    val entries = archive.getValue("entries").jsonArray
    require(entries.size in 1..32)
    val seen = mutableSetOf<String>()
    val files = entries.mapIndexed { index, item ->
        val file = item.jsonObject
        val path = file.str("path")
        require(seen.add(path.lowercase()))
        val text = if (index == 0) {
            require(file.keys == setOf("path", "bytes", "sha256") && path == "SKILL.md")
            archive.str("document").also { require(it.isNotBlank()) }
        } else {
            require(file.keys == setOf("path", "bytes", "sha256", "text") && reference.matches(path))
            file.str("text")
        }
        val count = file.number("bytes")
        val hash = file.str("sha256")
        require(count in 0..65_536 && text.length <= count && text.isDocumentText())
        val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
        require(bytes.size == count && adminSha256(bytes) == hash)
        ZipText(path, count, hash, text)
    }
    require(files.zipWithNext().all { (a, b) -> a.path < b.path })
    if (revision != null) {
        require(selectionSha == null && name == expectedName && raw.number("pending_revision") == revision &&
            raw.keys == setOf("name", "pending_revision", "zip_review"))
        return ZipSnapshot(ZipView(name, revision, sha, files, emptyList(), false), tag, null)
    }
    require(expectedName == null && sha == selectionSha && raw["valid"] == JsonPrimitive(true))
    require(raw.getValue("frontmatter").jsonObject.str("name") == name)
    require(raw.strings("files") == files.drop(1).map { it.path } && raw.strings("missing_sections").isEmpty())
    val missing = raw.strings("missing_tools")
    require(missing.sumOf { it.length } <= 8192)
    val token = raw.str("preview_token")
    val conflict = raw["conflict"] == JsonPrimitive(true)
    if (conflict) require(raw.str("conflict_with") in setOf("active", "pending", "history") && token.isEmpty())
    else require(raw["conflict"] == JsonPrimitive(false) && raw["conflict_with"] == JsonNull &&
        digest.matches(token) && token != sha && !tag.contains(token))
    return ZipSnapshot(ZipView(name, null, sha, files, missing, conflict), tag, token)
}

internal fun verifyZipReceipt(raw: JsonObject, view: ZipView, choice: ZipChoice): Boolean = when (choice) {
    ZipChoice.Reject -> raw.keys == setOf("ok") && raw["ok"] == JsonPrimitive(true)
    ZipChoice.Install, ZipChoice.Approve -> {
        val install = choice == ZipChoice.Install
        raw.str("name") == view.name && raw.str("origin") == "install" &&
            raw.str("status") == (if (install) "pending" else "active") &&
            raw.number("revision") == (if (install) 0 else maxOf(checkNotNull(view.revision), 1))
    }
}
