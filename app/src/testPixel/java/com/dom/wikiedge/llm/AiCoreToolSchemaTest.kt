package com.dom.wikiedge.llm

import com.dom.wikiedge.zim.FakeZimSource
import com.dom.wikiedge.zim.ToolEvent
import com.dom.wikiedge.zim.WikiToolEngine
import com.dom.wikiedge.zim.ZimRepository
import com.dom.wikiedge.zim.deriveSourceLabel
import com.dom.wikiedge.zim.loadResourceText
import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.common.FunctionCall
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the ML Kit GenAI Prompt (`genai-prompt:1.0.0-beta5`) native `FunctionDeclaration`
 * schemas and `FunctionCall` dispatch against [SYSTEM_PROMPT] and real Kiwix HTML fixtures.
 */
class AiCoreToolSchemaTest {

    private fun buildRepo(): ZimRepository {
        val repo = ZimRepository()
        val wikipedia = FakeZimSource(
            id = "wikipedia_en_100.zim",
            displayName = "Wikipedia 100",
            sourceLabel = deriveSourceLabel("wikipedia_en_100", "Wikipedia 100", "wikipedia_en_100.zim"),
            articles = mapOf(
                "Fungus" to FakeZimSource.FakeArticle("Fungus", "Fungus", loadResourceText("realzim/w100_fungus.html")),
            ),
        )
        val wikimed = FakeZimSource(
            id = "wikimed.zim",
            displayName = "WikiMed Medical Encyclopedia",
            sourceLabel = deriveSourceLabel("wikipedia_en_medicine", "WikiMed", "wikimed.zim"),
            articles = mapOf(
                "Hypothermia" to FakeZimSource.FakeArticle("Hypothermia", "Hypothermia", loadResourceText("realzim/hypothermia.html")),
            ),
        )
        repo.addSource(wikipedia)
        repo.addSource(wikimed)
        return repo
    }

    @Test
    fun declarationsMatchSystemPromptExactToolAndParamNames() {
        val declarations = AiCoreEngine.buildWikiToolDeclarations()
        assertEquals(3, declarations.size)
        val byName = declarations.associateBy { it.name }

        assertEquals(
            setOf("search_wiki", "get_article_outline", "read_article_section"),
            byName.keys,
        )
        for (decl in declarations) {
            assertTrue("SYSTEM_PROMPT must mention `${decl.name}`", SYSTEM_PROMPT.contains("`${decl.name}`"))
            val props = decl.parameters?.properties.orEmpty()
            for (param in props.keys) {
                assertTrue("SYSTEM_PROMPT must mention `$param`", SYSTEM_PROMPT.contains("`$param`"))
            }
        }

        assertEquals(listOf("query"), byName.getValue("search_wiki").parameters?.required)
        assertEquals(listOf("article_title"), byName.getValue("get_article_outline").parameters?.required)
        assertEquals(
            listOf("article_title", "section_heading"),
            byName.getValue("read_article_section").parameters?.required,
        )
    }

    @Test
    fun executeToolCall_dispatchesAllThreeToolsAndEmitsToolEvents() {
        val events = mutableListOf<ToolEvent>()
        val engine = WikiToolEngine(buildRepo()) { events.add(it) }

        val searchJson = AiCoreEngine.executeToolCall(
            engine,
            FunctionCall(
                name = "search_wiki",
                arguments = mapOf(
                    "query" to FunctionArgValue.StringValue("hypothermia"),
                    "max_results" to FunctionArgValue.IntValue(2),
                ),
                id = "call_1",
            ),
        )
        val searchObj = JSONObject(searchJson)
        assertEquals("hypothermia", searchObj.getString("query"))
        assertEquals(2, searchObj.getJSONArray("results_by_source").length())

        val outlineJson = AiCoreEngine.executeToolCall(
            engine,
            FunctionCall(
                name = "get_article_outline",
                arguments = mapOf(
                    "article_title" to FunctionArgValue.StringValue("Fungus"),
                    "source" to FunctionArgValue.StringValue("Wikipedia"),
                ),
                id = "call_2",
            ),
        )
        val outlineObj = JSONObject(outlineJson)
        assertEquals("[Wikipedia: Fungus]", outlineObj.getString("citation"))
        assertTrue(outlineObj.getJSONArray("headings").length() >= 15)

        val sectionJson = AiCoreEngine.executeToolCall(
            engine,
            FunctionCall(
                name = "read_article_section",
                arguments = mapOf(
                    "article_title" to FunctionArgValue.StringValue("Fungus"),
                    "section_heading" to FunctionArgValue.StringValue("Human use"),
                    "source" to FunctionArgValue.StringValue("Wikipedia"),
                ),
                id = "call_3",
            ),
        )
        val sectionObj = JSONObject(sectionJson)
        assertFalse(sectionObj.has("error"))
        assertEquals("[Wikipedia: Fungus]", sectionObj.getString("citation"))
        assertTrue(sectionObj.getString("content").length <= 2500)
        assertTrue(sectionObj.getBoolean("truncated"))
        assertTrue(sectionObj.getInt("next_start_char") > 0)

        val sectionPage2Json = AiCoreEngine.executeToolCall(
            engine,
            FunctionCall(
                name = "read_article_section",
                arguments = mapOf(
                    "article_title" to FunctionArgValue.StringValue("Fungus"),
                    "section_heading" to FunctionArgValue.StringValue("Human use"),
                    "source" to FunctionArgValue.StringValue("Wikipedia"),
                    "start_char" to FunctionArgValue.IntValue(sectionObj.getInt("next_start_char")),
                ),
                id = "call_3b",
            ),
        )
        val sectionPage2Obj = JSONObject(sectionPage2Json)
        assertFalse(sectionPage2Obj.has("error"))
        assertTrue(sectionPage2Obj.getString("content").isNotBlank())

        val unknownJson = AiCoreEngine.executeToolCall(
            engine,
            FunctionCall(name = "bogus\"tool\n", arguments = emptyMap(), id = "call_4"),
        )
        val unknownObj = JSONObject(unknownJson)
        assertTrue(unknownObj.has("error"))
        assertTrue(unknownObj.getString("error").contains("bogus"))

        assertEquals(4, events.size)
        assertTrue(events.all { !it.isError })
    }
}
