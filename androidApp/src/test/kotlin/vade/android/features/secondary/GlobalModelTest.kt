package vade.android.features.secondary

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import vade.ui.protocol.ModelEntry
import vade.ui.protocol.ModelSource

class GlobalModelTest {
    private fun config(
        tag: String? = "\"model-3\"", source: String = "overrides",
        permitted: JsonPrimitive? = JsonPrimitive(true), mode: String = "hot",
    ) = buildJsonObject {
        putJsonArray("items") {
            addJsonObject { put("key", "some.other.setting"); put("value", "not a model") }
            addJsonObject {
                put("key", "llm.default_model")
                put("value", "test/current")
                put("source", source)
                put("mode", mode)
                if (tag != null) put("etag", tag)
                if (permitted != null) put("writable", permitted)
                putJsonArray("values") {
                    add(""); add("test/current"); add("test/other"); add("test/other")
                    add("no-provider"); add("bad/"); add("bad/\n"); add(7)
                }
            }
        }
    }

    @Test fun onlyAcceptsChoicesFromTheAuthorizedAdminTarget() {
        val entry = parseDefaultSelection(config())
        assertEquals("\"model-3\"", entry.tag)
        assertEquals(listOf("", "test/current", "test/other"), entry.choices)
        assertTrue(entry.canSet(""))
        assertTrue(entry.canSet("test/other"))
        assertFalse(entry.canSet("test/current"))
        assertFalse(entry.canSet("another/chat-model"))
    }

    @Test fun staleOrNonWritableBindingsStayReadOnly() {
        for (config in listOf(config(tag = null), config(tag = "*"), config(tag = "W/\"old\""),
                config(source = "env"), config(source = "cli"), config(mode = "restart"), config(permitted = null),
                config(permitted = JsonPrimitive("true")), config(permitted = JsonPrimitive(false)))) {
            assertFalse(parseDefaultSelection(config).canSet("test/other"))
        }
        assertTrue(runCatching { parseDefaultSelection(buildJsonObject { putJsonArray("items") {} }) }
            .exceptionOrNull() is UserIssue)
    }

    @Test fun modelFilteringNeverAssumesUnknownCapabilitiesOrAvailability() {
        val unknown = ModelEntry.fromJson(buildJsonObject { put("id", "test/current") })
        assertTrue(ModelFilter.All.matches(unknown))
        for (filter in listOf(ModelFilter.Available, ModelFilter.Tools, ModelFilter.Vision))
            assertFalse(filter.matches(unknown))
        assertTrue(ModelFilter.Vision.matches(unknown.copy(inputModalities = listOf("text", "image"))))
        assertTrue(ModelFilter.Tools.matches(unknown.copy(supportsTools = true)))
        assertTrue(ModelFilter.Available.matches(unknown.copy(available = true)))
        assertNotEquals(modelSourceLabel(ModelSource.PRIORITY), modelSourceLabel(ModelSource.GLOBAL))
    }
}
