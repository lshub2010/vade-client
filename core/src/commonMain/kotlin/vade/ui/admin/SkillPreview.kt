package vade.ui.admin

import io.ktor.http.HttpMethod
import kotlinx.serialization.json.*

/**
 * Read-only projection of Core's skills.preview_install. In particular no preview_token
 * survives response decoding, and neither the raw YAML nor arbitrary frontmatter is retained.
 * A valid document is not proof of safety or approval.
 */
class SkillPreview(
    val name: String,
    val description: String,
    val excerpt: String,
    val valid: Boolean?,
    val conflict: Boolean,
    val conflictWith: String?,
    val requiredTools: List<String>,
    val missingTools: List<String>,
    val missingSections: List<String>,
) {
    companion object {
        const val MAX_BYTES = 1_000_000 // Core's MAX_SKILL_FILE_BYTES for plain text.
    }
}

private fun JsonObject.text(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.flag(key: String): Boolean? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

private fun JsonObject.textList(key: String): List<String> {
    val values = get(key) ?: return emptyList()
    require(values is JsonArray)
    return values.map {
        require(it is JsonPrimitive && it.isString)
        it.content
    }
}

internal fun projectPreview(obj: JsonObject): SkillPreview {
    // "valid" is present in the current loader but optional in the original schema.
    val valid = obj.flag("valid")
    require(valid != null || "valid" !in obj)
    val name = obj.text("name").orEmpty()
    require(valid != true || name.isNotBlank())
    val meta = obj["frontmatter"] as? JsonObject
    return SkillPreview(
        name = name,
        description = meta?.text("description").orEmpty(),
        excerpt = obj.text("excerpt").orEmpty(),
        valid = valid,
        conflict = requireNotNull(obj.flag("conflict")),
        conflictWith = obj.text("conflict_with"),
        // Invalid documents can have non-list metadata. Only show conforming tool names.
        requiredTools = (meta?.get("requires_tools") as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.takeIf { v -> v.isString }?.content
        },
        missingTools = obj.textList("missing_tools"),
        missingSections = obj.textList("missing_sections"),
    )
}

/** Do not infer the recipient from the chat connection or read address preferences at send time. */
internal fun AdminClient.previewTarget(): String? {
    val target = baseUrl.trimEnd('/')
    if (!target.startsWith("https://") && !target.startsWith("http://")) return null
    val bound = parseAdminEndpoint(target) ?: return null
    // Match admin binding: only loopback addresses may carry plain HTTP.
    val host = bound.host.lowercase()
    val loopback = host == "localhost" || host == "[::1]" || host == "[0:0:0:0:0:0:0:1]" ||
        (host.startsWith("127.") && host.split('.').let { parts ->
            parts.size == 4 && parts.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }
        })
    return target.takeIf { bound.isSecure || loopback }
}

private val previewErrors = setOf(
    "INVALID_ARGUMENT", "PAYLOAD_TOO_LARGE", "PROTOCOL_MISMATCH", "UNSUPPORTED", "NOT_FOUND", "-32601",
)

// Never silently replace malformed pasted UTF-16 with '?' on the way to the server.
internal fun String.isDocumentText(): Boolean = indices.none { index ->
    val ch = this[index]
    ch == '\u0000' ||
        ch.isLowSurrogate() && getOrNull(index - 1)?.isHighSurrogate() != true ||
        ch.isHighSurrogate() && getOrNull(index + 1)?.isLowSurrogate() != true
}

internal suspend fun AdminClient.previewSkillText(content: String): AdminResult<SkillPreview> {
    if (!hasToken) return AdminResult.Unauthorized
    if (previewTarget() == null) return AdminResult.Failure("INVALID_ARGUMENT", "请核对管理面地址。")
    if (content.length > SkillPreview.MAX_BYTES)
        return AdminResult.Failure("PAYLOAD_TOO_LARGE", "技能文件超过了内核限制。")
    if (content.isBlank() || !content.isDocumentText())
        return AdminResult.Failure("INVALID_ARGUMENT", "请提供有效的 SKILL.md 正文。")
    if (content.encodeToByteArray().size > SkillPreview.MAX_BYTES)
        return AdminResult.Failure("PAYLOAD_TOO_LARGE", "技能文件超过了内核限制。")
    val body = buildJsonObject {
        put("source", "upload")
        put("content", content)
    }
    // The admin JSON envelope has its own 1 MiB limit, including escaped characters.
    if (body.toString().encodeToByteArray().size > 1_048_576)
        return AdminResult.Failure("PAYLOAD_TOO_LARGE", "预检请求过大。")
    return when (val result = send(HttpMethod.Post, "/admin/api/skills/install/preview", JsonObject.serializer(), body)) {
        is AdminResult.Ok -> try {
            AdminResult.Ok(projectPreview(result.value))
        } catch (_: IllegalArgumentException) {
            AdminResult.Failure("PROTOCOL_MISMATCH", "预检结果格式无效。")
        }
        // A parser or a server error can contain source text. Do not re-emit it.
        is AdminResult.Failure -> AdminResult.Failure(result.code?.takeIf { it in previewErrors }, "未能完成技能预检。")
        AdminResult.NotImplemented -> AdminResult.NotImplemented
        AdminResult.Unauthorized -> AdminResult.Unauthorized
        AdminResult.Forbidden -> AdminResult.Forbidden
    }
}
