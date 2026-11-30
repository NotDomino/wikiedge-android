package com.dom.wikiedge.zim

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupedSearchTest {

    private fun article(title: String, snippet: String = "About $title.", score: Int = 50) =
        title to FakeZimSource.FakeArticle(title, title, "<p>$title body text.</p>", snippet, score)

    private fun repo(vararg sources: FakeZimSource) = ZimRepository().apply { sources.forEach { addSource(it) } }

    private fun groups(json: String): List<JSONObject> {
        val arr: JSONArray = JSONObject(json).getJSONArray("results_by_source")
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private val longSnippet = "Cold exposure lowers the core temperature of the body " .repeat(20)

    private fun wikimed() = FakeZimSource(
        id = "/k/wikipedia_en_medicine_maxi.zim", displayName = "wikipedia_en_medicine_maxi.zim", sourceLabel = "WikiMed",
        articles = mapOf(
            article("Hypothermia", longSnippet, 90),
            article("Hypothermia therapy", score = 80),
            article("Hypothermia (cold)", score = 70),
            article("Hypothermia in infants", score = 60),
            article("Hypothermia treatment", score = 55),
            article("Hypothermia signs", score = 54),
            article("Hypothermia stages", score = 53),
        ),
    )

    private fun wikipedia(id: String = "/k/wikipedia_en_all_mini_2026-09.zim", name: String = "wikipedia_en_all_mini_2026-09.zim") =
        FakeZimSource(
            id = id, displayName = name, sourceLabel = "Wikipedia",
            articles = mapOf(article("Hypothermia", score = 95), article("Raccoon")),
        )

    @Test
    fun groupsPerArchive_withPerArchiveCapAndCitations() {
        val tools = WikiToolEngine(repo(wikimed(), wikipedia()))
        val json = tools.searchWiki("hypothermia")
        val obj = JSONObject(json)
        assertEquals("hypothermia", obj.getString("query"))
        assertTrue(obj.has("note"))
        val g = groups(json)
        assertEquals(listOf("WikiMed", "Wikipedia"), g.map { it.getString("source") })
        assertEquals("wikipedia_en_medicine_maxi.zim", g[0].getString("archive"))
        // default cap = 3 per archive (WikiMed has 7 matches)
        assertEquals(3, g[0].getJSONArray("results").length())
        assertEquals(1, g[1].getJSONArray("results").length())
        val medFirst = g[0].getJSONArray("results").getJSONObject(0)
        assertEquals("[WikiMed: Hypothermia]", medFirst.getString("citation"))
        assertEquals(setOf("title", "snippet", "citation"), medFirst.keys().asSequence().toSet())
        assertEquals("[Wikipedia: Hypothermia]", g[1].getJSONArray("results").getJSONObject(0).getString("citation"))
    }

    @Test
    fun maxResults_appliesPerArchive_hardMaxFive() {
        val tools = WikiToolEngine(repo(wikimed(), wikipedia()))
        assertEquals(2, groups(tools.searchWiki("hypothermia", 2))[0].getJSONArray("results").length())
        assertEquals(5, groups(tools.searchWiki("hypothermia", 5))[0].getJSONArray("results").length())
        assertEquals(5, groups(tools.searchWiki("hypothermia", 99))[0].getJSONArray("results").length())
        assertEquals(3, groups(tools.searchWiki("hypothermia", 0))[0].getJSONArray("results").length())
    }

    @Test
    fun archiveWithoutHits_isListedWithEmptyResults() {
        val tools = WikiToolEngine(repo(wikimed(), wikipedia()))
        val json = tools.searchWiki("raccoon")
        val g = groups(json)
        assertEquals(2, g.size)
        val med = g.first { it.getString("source") == "WikiMed" }
        assertEquals(0, med.getJSONArray("results").length())
        assertTrue(JSONObject(json).getString("note").contains("No matches in: WikiMed"))

        val none = JSONObject(tools.searchWiki("zebra"))
        assertEquals(2, none.getJSONArray("results_by_source").length())
        assertTrue(none.getString("note").contains("unverified"))
        assertFalse(none.has("error"))
    }

    @Test
    fun snippets_areTrimmedToAbout200Chars() {
        val tools = WikiToolEngine(repo(wikimed(), wikipedia()))
        val snippet = groups(tools.searchWiki("hypothermia"))[0].getJSONArray("results")
            .getJSONObject(0).getString("snippet")
        assertTrue("snippet ${snippet.length}", snippet.length <= 200)
        assertTrue(snippet.endsWith("…"))
        assertTrue(snippet.startsWith("Cold exposure"))

        assertEquals("short text", WikiToolEngine.trimSnippet("  short   text "))
        val trimmed = WikiToolEngine.trimSnippet("word ".repeat(100))
        assertTrue(trimmed.length <= 200)
        assertFalse(trimmed.contains("wor…")) // cut at a word boundary
    }

    @Test
    fun twoArchivesWithSameLabel_getDistinctGroupLabels_butPlainCitations() {
        val repo = repo(
            wikipedia(),
            wikipedia(id = "/k/wikipedia_en_all_nopic_2025-01.zim", name = "wikipedia_en_all_nopic_2025-01.zim"),
        )
        val g = groups(WikiToolEngine(repo).searchWiki("raccoon"))
        val labels = g.map { it.getString("source") }
        assertEquals(2, labels.toSet().size)
        assertTrue(labels.all { it.startsWith("Wikipedia (") })
        assertTrue(labels.contains("Wikipedia (wikipedia_en_all_nopic_2025-01)"))
        for (group in g) {
            assertEquals("[Wikipedia: Raccoon]", group.getJSONArray("results").getJSONObject(0).getString("citation"))
        }
    }

    @Test
    fun sourceParam_targetsArchive_forOutlineAndSection() {
        val wikimedSrc = FakeZimSource(
            id = "med", displayName = "med.zim", sourceLabel = "WikiMed",
            articles = mapOf("Hypothermia" to FakeZimSource.FakeArticle("Hypothermia", "Hypothermia", "<p>Med intro.</p><h2>Treatment</h2><p>Med treatment.</p>")),
        )
        val wikiSrc = FakeZimSource(
            id = "wp", displayName = "wp.zim", sourceLabel = "Wikipedia",
            articles = mapOf("Hypothermia" to FakeZimSource.FakeArticle("Hypothermia", "Hypothermia", "<p>Wiki intro.</p><h2>Treatment</h2><p>Wiki treatment.</p>")),
        )
        val tools = WikiToolEngine(repo(wikimedSrc, wikiSrc))
        assertEquals("WikiMed", JSONObject(tools.getArticleOutline("Hypothermia")).getString("source"))
        val wp = JSONObject(tools.getArticleOutline("Hypothermia", source = "Wikipedia"))
        assertEquals("[Wikipedia: Hypothermia]", wp.getString("citation"))
        val sec = JSONObject(tools.readArticleSection("Hypothermia", "Treatment", source = "wikipedia"))
        assertTrue(sec.getString("content").contains("Wiki treatment"))
        // Unknown source falls back to all archives instead of failing.
        assertEquals("WikiMed", JSONObject(tools.getArticleOutline("Hypothermia", source = "Britannica")).getString("source"))
    }
}
