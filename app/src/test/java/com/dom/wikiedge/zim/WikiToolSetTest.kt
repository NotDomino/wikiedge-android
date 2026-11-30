package com.dom.wikiedge.zim

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WikiToolSetTest {

    private fun buildFixtureRepository(): ZimRepository {
        val repo = ZimRepository()
        val medHtml = loadResourceText("fixtures/hypothermia_plain.html")
        val detailsHtml = loadResourceText("fixtures/water_purification_details.html")
        val longSectionHtml = """
            <html><body>
              <p>Overview of wilderness first aid.</p>
              <h2>Comprehensive Checklist</h2>
              <p>${"Check airway, breathing, circulation, and prevent further heat loss. ".repeat(60)}</p>
            </body></html>
        """.trimIndent()

        repo.addSource(
            FakeZimSource(
                id = "wikimed",
                displayName = "WikiMed",
                sourceLabel = "WikiMed",
                articles = mapOf(
                    "Hypothermia" to FakeZimSource.FakeArticle(
                        title = "Hypothermia",
                        path = "Hypothermia",
                        html = medHtml,
                        snippet = "Core temperature below 35.0 C.",
                        score = 100,
                    ),
                    "Wilderness First Aid" to FakeZimSource.FakeArticle(
                        title = "Wilderness First Aid",
                        path = "Wilderness_First_Aid",
                        html = longSectionHtml,
                        snippet = "Field emergency checklist.",
                        score = 80,
                    ),
                ),
            )
        )
        repo.addSource(
            FakeZimSource(
                id = "wikipedia",
                displayName = "Wikipedia",
                sourceLabel = "Wikipedia",
                articles = mapOf(
                    "Water purification" to FakeZimSource.FakeArticle(
                        title = "Water purification",
                        path = "Water_purification",
                        html = detailsHtml,
                        snippet = "Boiling and chemical disinfection.",
                        score = 90,
                    ),
                    "Hypothermia" to FakeZimSource.FakeArticle(
                        title = "Hypothermia",
                        path = "Hypothermia",
                        html = "<p>Wikipedia hypothermia summary.</p><h2>History</h2><p>Historical accounts.</p>",
                        snippet = "Cold exposure condition.",
                        score = 85,
                    ),
                ),
            )
        )
        return repo
    }

    @Test
    fun searchWiki_mergesSourcesRespectsMaxResultsAndEmitsToolEvent() {
        val repo = buildFixtureRepository()
        val events = mutableListOf<ToolEvent>()
        val tools = WikiToolEngine(repo) { events.add(it) }

        val json = tools.searchWiki(query = "hypothermia", maxResults = 2)
        val groups = JSONObject(json).getJSONArray("results_by_source")
        assertEquals(2, groups.length())
        val sources = (0 until groups.length()).map { groups.getJSONObject(it).getString("source") }.toSet()
        assertEquals(setOf("WikiMed", "Wikipedia"), sources)

        val first = groups.getJSONObject(0).getJSONArray("results").getJSONObject(0)
        assertEquals("Hypothermia", first.getString("title"))
        assertTrue(first.getString("snippet").isNotBlank())

        assertEquals(1, events.size)
        val event = events.single()
        assertEquals("search_wiki", event.toolName)
        assertFalse(event.isError)
        assertTrue(event.sources.contains("WikiMed: Hypothermia"))
        assertTrue(event.sources.contains("Wikipedia: Hypothermia"))
        assertTrue(event.resultPreview.length <= 300)
    }

    @Test
    fun getArticleOutline_returnsIntroHeadingsAndEmitsCitation() {
        val repo = buildFixtureRepository()
        val events = mutableListOf<ToolEvent>()
        val tools = WikiToolEngine(repo) { events.add(it) }

        val json = tools.getArticleOutline("Hypothermia")
        val obj = JSONObject(json)
        assertEquals("Hypothermia", obj.getString("title"))
        assertEquals("WikiMed", obj.getString("source"))
        assertTrue(obj.getString("intro").contains("35.0 °C"))

        val headings = obj.getJSONArray("headings")
        val headingList = (0 until headings.length()).map { headings.getString(it) }
        assertEquals(listOf("Signs and symptoms", "Mild", "Severe", "Management"), headingList)

        assertEquals(1, events.size)
        assertEquals("get_article_outline", events.single().toolName)
        assertFalse(events.single().isError)
        assertEquals(listOf("WikiMed: Hypothermia"), events.single().sources)
    }

    @Test
    fun readArticleSection_extractsSectionAndEnforces2500CharCap() {
        val repo = buildFixtureRepository()
        val events = mutableListOf<ToolEvent>()
        val tools = WikiToolEngine(repo) { events.add(it) }

        val normalJson = tools.readArticleSection("Hypothermia", "management")
        val normalObj = JSONObject(normalJson)
        assertEquals("Management", normalObj.getString("heading"))
        assertFalse(normalObj.getBoolean("truncated"))
        assertTrue(normalObj.getString("content").contains("warm drinks"))

        val longJson = tools.readArticleSection("Wilderness First Aid", "checklist")
        val longObj = JSONObject(longJson)
        assertEquals("Comprehensive Checklist", longObj.getString("heading"))
        assertTrue(longObj.getBoolean("truncated"))
        val content = longObj.getString("content")
        assertTrue("Expected <= 2500 chars, got ${content.length}", content.length <= 2500)
        assertTrue(content.endsWith(ArticleParser.TRUNCATION_MARKER))

        assertEquals(2, events.size)
        assertTrue(events.all { !it.isError && it.toolName == "read_article_section" })
        assertTrue(events.all { it.resultPreview.length <= 300 })
    }

    @Test
    fun missingArticleAndMissingSection_returnErrorJsonAndEmitErrorEventsWithoutThrowing() {
        val repo = buildFixtureRepository()
        val events = mutableListOf<ToolEvent>()
        val tools = WikiToolEngine(repo) { events.add(it) }

        val missingOutline = JSONObject(tools.getArticleOutline("Completely Unknown Article XYZ"))
        assertTrue(missingOutline.has("error"))

        val missingSection = JSONObject(tools.readArticleSection("Hypothermia", "Nonexistent Section"))
        assertTrue(missingSection.has("error"))
        assertTrue(missingSection.getJSONArray("availableHeadings").length() > 0)

        val missingArticleSection = JSONObject(tools.readArticleSection("No Such Page 999", "Intro"))
        assertTrue(missingArticleSection.has("error"))

        assertEquals(3, events.size)
        assertTrue("All three failure calls must emit isError=true", events.all { it.isError })
    }

    @Test
    fun emptyQueryAndNoArchives_returnErrorJsonAndEmitErrorEvents() {
        val emptyRepo = ZimRepository()
        val events = mutableListOf<ToolEvent>()
        val tools = WikiToolEngine(emptyRepo) { events.add(it) }

        val blankRes = JSONObject(tools.searchWiki("   "))
        assertTrue(blankRes.has("error"))

        val noArchiveRes = JSONObject(tools.searchWiki("hypothermia"))
        assertTrue(noArchiveRes.has("error"))

        assertEquals(2, events.size)
        assertTrue(events.all { it.isError })
    }
}
