package vade.ui.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Optional server capability for an effective model, never inferred from its name. */
data class SessionReasoning(val modelId: String?, val options: List<String>, val effort: String?) {
    companion object {
        fun fromJson(obj: JsonObject, sessionId: String): SessionReasoning {
            fun invalid(): Nothing = throw PayloadDecodeException("invalid reasoning settings receipt")
            fun nullable(key: String): String? = when (val value = obj[key]) {
                JsonNull -> null
                is JsonPrimitive -> value.takeIf { it.isString && it.content.isNotBlank() }?.content ?: invalid()
                else -> invalid()
            }
            if (nullable("session_id") != sessionId || nullable("effective_at") != "next_turn") invalid()
            val model = nullable("model_id")
            val array = obj["options"] as? JsonArray ?: invalid()
            if (array.size > 32) invalid()
            val levels = array.map {
                val v = it as? JsonPrimitive ?: invalid()
                v.content.takeIf { s -> v.isString && s.length in 1..48 &&
                    s.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "_-" } } ?: invalid()
            }
            val effort = nullable("effort")
            if (levels.toSet().size != levels.size || (model == null && levels.isNotEmpty()) ||
                (effort != null && effort !in levels)) invalid()
            return SessionReasoning(model, levels, effort)
        }
    }
}
