package vade.ui.protocol

import kotlinx.serialization.json.*

data class WorkspaceWireRow(val id: String, val title: String)
data class WorkspaceWireIndex(val activeId: String?, val rows: List<WorkspaceWireRow>)
data class WorkspaceWirePage(val rows: List<WorkspaceWireRow>, val hasMore: Boolean)
data class WorkspaceWireDocument(val id: String, val title: String, val content: String)

internal fun opaqueWorkspaceId(id: String) = id.length in 1..128 &&
    id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._:-" }

internal fun workspaceString(obj: JsonObject, key: String): String =
    (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: workspaceMismatch()

internal fun workspaceId(obj: JsonObject, key: String): String = workspaceString(obj, key).also {
    if (!opaqueWorkspaceId(it)) workspaceMismatch()
}
internal fun workspaceMismatch(): Nothing = throw VadeException(VadeErrorCodes.PROTOCOL_MISMATCH, "工作区回执不匹配")

internal fun workspaceRows(obj: JsonObject, key: String, idKey: String, limit: Int): List<WorkspaceWireRow> {
    val rows = obj[key] as? JsonArray ?: workspaceMismatch()
    if (rows.size > limit) workspaceMismatch()
    return rows.map {
        val row = it as? JsonObject ?: workspaceMismatch()
        if (key == "artifacts" && row["kind"] != JsonPrimitive("document")) workspaceMismatch()
        WorkspaceWireRow(workspaceId(row, idKey), workspaceString(row, "title").also { title ->
            if (title.isBlank() || title.length > 200 || title.encodeToByteArray().size > 200 || title.any(Char::isISOControl))
                workspaceMismatch()
        })
    }.also { if (it.distinctBy(WorkspaceWireRow::id).size != it.size) workspaceMismatch() }
}
