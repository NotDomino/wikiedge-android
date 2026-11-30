package com.dom.wikiedge.zim

import com.dom.wikiedge.llm.SYSTEM_PROMPT
import com.google.ai.edge.litertlm.ToolManager
import com.google.ai.edge.litertlm.tool
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drives [WikiToolSet] through the REAL LiteRT-LM 0.20.0 Kotlin tool plumbing
 * (`tool(ToolSet)` -> `ToolManager` -> `ReflectionTool.callBy`), i.e. exactly the code path that
 * `Conversation` uses for automatic tool calling, minus the native model.
 *
 * Requires the unit-test JVM to be JDK 25 (litertlm classes are class file version 69); see
 * `tasks.withType<Test>` in app/build.gradle.kts.
 */
class LiteRtToolManagerTest {

    private fun buildRepo(): ZimRepository {
        val repo = ZimRepository()
        val wikipedia = FakeZimSource(
            id = "wikipedia_en_100_2026-08.zim",
            displayName = "Wikipedia 100",
            sourceLabel = deriveSourceLabel("wikipedia_en_100", "Wikipedia 100", "wikipedia_en_100_2026-08.zim"),
            articles = listOf(
                Triple("Fungus", "Fungus", "w100_fungus.html"),
                Triple("Human", "Human", "w100_human.html"),
                Triple("Raccoon", "Raccoon", "w100_raccoon.html"),
            ).associate { (title, path, file) ->
                path to FakeZimSource.FakeArticle(title, path, loadResourceText("realzim/$file"))
            },
        )
        val wikimed = FakeZimSource(
            id = "wikipedia_en_medicine_mini_2026-10.zim",
            displayName = "WikiMed Medical Encyclopedia",
            sourceLabel = deriveSourceLabel(
                "wikipedia_en_medicine", "WikiMed Medical Encyclopedia", "wikipedia_en_medicine_mini_2026-10.zim",
            ),
            articles = mapOf(
                "Hypothermia" to FakeZimSource.FakeArticle(
                    "Hypothermia", "Hypothermia", loadResourceText("realzim/hypothermia.html"),
                ),
            ),
        )
        repo.addSource(wikipedia)
        repo.addSource(wikimed)
        return repo
    }

    private fun args(vararg pairs: Pair<String, Any>): JsonObject = JsonObject().apply {
        for ((k, v) in pairs) when (v) {
            is Number -> addProperty(k, v)
            else -> addProperty(k, v.toString())
        }
    }

    private fun JSONArray.group(source: String): JSONObject =
        (0 until length()).map { getJSONObject(it) }.first { it.getString("source") == source }

    /** ReflectionTool wraps a String return value as a JSON primitive; unwrap it. */
    private fun JsonElement.text(): String =
        if (isJsonPrimitive) asString else toString()

    @Test
    fun toolsDescription_listsAllThreeToolsWithParams() {
        val manager = ToolManager(listOf(tool(WikiToolSet(buildRepo()))))
        val desc = manager.getToolsDescription().toString()
        println("LiteRT-LM tools description: $desc")

        for (name in listOf("search_wiki", "get_article_outline", "read_article_section")) {
            assertTrue("missing tool $name in $desc", desc.contains("\"$name\""))
        }
        // Parameters (snake_case conversion applies to param names as well).
        for (param in listOf("query", "max_results", "article_title", "section_heading", "source")) {
            assertTrue("missing param $param in $desc", desc.contains("\"$param\""))
        }
        // query is required, max_results is optional (has a Kotlin default).
        val search = manager.getToolsDescription().map { it.asJsonObject }
            .first { it.toString().contains("\"search_wiki\"") }
        val required = search.toString()
        assertTrue(required.contains("required"))
        assertFalse(
            "max_results must not be required: $required",
            Regex("\"required\":\\[[^]]*\"max_results\"").containsMatchIn(required),
        )
        // `source` (outline/section) is optional too.
        for (fn in listOf("get_article_outline", "read_article_section")) {
            val d = manager.getToolsDescription().map { it.asJsonObject }.first { it.toString().contains("\"$fn\"") }
            assertFalse(
                "source must not be required: $d",
                Regex("\"required\":\\[[^]]*\"source\"").containsMatchIn(d.toString()),
            )
        }
    }

    @Test
    fun execute_allThreeTools_throughRealToolManager() {
        val events = mutableListOf<ToolEvent>()
        val manager = ToolManager(listOf(tool(WikiToolSet(buildRepo()) { events.add(it) })))

        // 1. search_wiki with maxResults omitted -> Kotlin default (3 per archive) via callBy.
        val searchRaw = manager.execute("search_wiki", args("query" to "raccoon")).text()
        val search = JSONObject(searchRaw)
        assertEquals("raccoon", search.getString("query"))
        val groups = search.getJSONArray("results_by_source")
        assertEquals("both archives are listed, even the one without hits: $searchRaw", 2, groups.length())
        val wikiGroup = groups.group("Wikipedia")
        val hits = wikiGroup.getJSONArray("results")
        assertTrue("expected hits: $searchRaw", hits.length() in 1..3)
        assertEquals("Raccoon", hits.getJSONObject(0).getString("title"))
        assertEquals("[Wikipedia: Raccoon]", hits.getJSONObject(0).getString("citation"))
        assertEquals(0, groups.group("WikiMed").getJSONArray("results").length())
        assertTrue(search.getString("note").contains("WikiMed"))
        assertEquals(3, events.last().arguments["maxResults"])

        // explicit max_results honoured (per archive)
        val one = JSONObject(manager.execute("search_wiki", args("query" to "human", "max_results" to 1)).text())
        assertEquals(1, one.getJSONArray("results_by_source").group("Wikipedia").getJSONArray("results").length())
        assertEquals(1, events.last().arguments["maxResults"])
        // hard max 5
        manager.execute("search_wiki", args("query" to "human", "max_results" to 50))
        assertEquals(5, events.last().arguments["maxResults"])

        // WikiMed search
        val med = JSONObject(manager.execute("search_wiki", args("query" to "hypothermia")).text())
        val medHit = med.getJSONArray("results_by_source").group("WikiMed").getJSONArray("results").getJSONObject(0)
        assertEquals("Hypothermia", medHit.getString("title"))
        assertEquals("[WikiMed: Hypothermia]", medHit.getString("citation"))
        assertTrue(medHit.getString("snippet").length <= WikiToolEngine.MAX_SNIPPET_CHARS)

        // source-targeted outline through the real schema (optional `source` param)
        val targeted = JSONObject(
            manager.execute("get_article_outline", args("article_title" to "Hypothermia", "source" to "WikiMed")).text(),
        )
        assertEquals("WikiMed", targeted.getString("source"))

        // 2. get_article_outline on a full Wikipedia article
        val outline = JSONObject(manager.execute("get_article_outline", args("article_title" to "Fungus")).text())
        assertEquals("Wikipedia", outline.getString("source"))
        assertTrue(outline.getJSONArray("headings").length() >= 15)
        assertTrue(outline.getString("citation") == "[Wikipedia: Fungus]")

        // WikiMed mini: intro only, no sections
        val medOutline = JSONObject(
            manager.execute("get_article_outline", args("article_title" to "Hypothermia")).text(),
        )
        assertEquals("WikiMed", medOutline.getString("source"))
        assertTrue(medOutline.getString("citation") == "[WikiMed: Hypothermia]")
        assertTrue(medOutline.toString().lowercase().contains("35.0"))

        // 3. read_article_section, long section is hard-capped at 2500 chars
        for ((title, heading) in listOf("Fungus" to "Human use", "Human" to "History", "Raccoon" to "Behavior")) {
            val raw = manager.execute(
                "read_article_section",
                args("article_title" to title, "section_heading" to heading),
            ).text()
            val section = JSONObject(raw)
            assertFalse("unexpected error for $title/$heading: $raw", section.has("error"))
            val content = section.getString("content")
            assertTrue("$title/$heading content ${content.length} > 2500", content.length <= 2500)
            assertTrue(content.isNotBlank())
            assertEquals("Wikipedia", section.getString("source"))
            assertEquals("[Wikipedia: $title]", section.getString("citation"))
            assertTrue(events.last().sources.contains("Wikipedia: $title"))
        }

        // Section on an intro-only WikiMed mini article must not crash; returns error or intro JSON.
        val miniRaw = manager.execute(
            "read_article_section",
            args("article_title" to "Hypothermia", "section_heading" to "Treatment"),
        ).text()
        println("WikiMed mini read_article_section -> $miniRaw")
        val mini = JSONObject(miniRaw)
        assertTrue(mini.getString("error").contains("intro-only"))
        assertEquals("[WikiMed: Hypothermia]", mini.getString("citation"))
        assertTrue(miniRaw.length <= 4000)

        assertTrue(events.size >= 9)
        assertTrue(events.filter { it.toolName == "read_article_section" }.take(3).all { !it.isError })
    }

    @Test
    fun malformedModelArguments_doNotThrow() {
        val manager = ToolManager(listOf(tool(WikiToolSet(buildRepo()))))
        // Missing required param, wrong type, unknown tool: ToolManager must return an error
        // payload to the model rather than throwing on LiteRT's native callback thread.
        val missing = manager.execute("search_wiki", JsonObject()).toString()
        assertTrue(missing, missing.isNotBlank())
        val wrongType = manager.execute("search_wiki", args("query" to "raccoon", "max_results" to "three"))
        assertTrue(wrongType.toString().isNotBlank())
        val unknown = manager.execute("delete_everything", JsonObject()).toString()
        assertTrue(unknown, unknown.isNotBlank())
        // Empty query is handled by WikiToolEngine itself.
        val empty = JSONObject(manager.execute("search_wiki", args("query" to " ")).text())
        assertTrue(empty.has("error"))
    }

    @Test
    fun systemPrompt_usesTheExactToolAndParamNamesFromTheRealSchema() {
        val manager = ToolManager(listOf(tool(WikiToolSet(buildRepo()))))
        for (fn in manager.getToolsDescription().map { it.asJsonObject.getAsJsonObject("function") }) {
            val name = fn.get("name").asString
            assertTrue("prompt must mention tool $name", SYSTEM_PROMPT.contains("`$name`"))
            for (param in fn.getAsJsonObject("parameters").getAsJsonObject("properties").keySet()) {
                assertTrue("prompt must mention param `$param` of $name", SYSTEM_PROMPT.contains("`$param`"))
            }
        }
        // camelCase Kotlin names are NOT what the model must send.
        for (stale in listOf("articleTitle", "sectionHeading", "maxResults")) {
            assertFalse("prompt still references $stale", SYSTEM_PROMPT.contains(stale))
        }
    }
}
