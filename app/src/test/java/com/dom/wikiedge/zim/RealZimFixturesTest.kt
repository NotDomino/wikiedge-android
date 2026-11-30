package com.dom.wikiedge.zim

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests exercising [ArticleParser], [ZimRepository], and [WikiToolSet] against real
 * HTML articles and Xapian snippets exported from real Kiwix `.zim` archives under
 * `app/src/test/resources/realzim/`.
 */
class RealZimFixturesTest {

    @Test
    fun realWikiMedMiniArticles_parseCleanIntroWithoutInfoboxOrFooter() {
        val expectedKeywords = mapOf(
            "realzim/hypothermia.html" to "core temperature below 35.0",
            "realzim/burn.html" to "burn",
            "realzim/dehydration.html" to "dehydration",
            "realzim/snakebite.html" to "snake",
        )

        for ((resource, keyword) in expectedKeywords) {
            val html = loadResourceText(resource)
            val outline = ArticleParser.extractOutline(html)

            assertTrue("Expected non-blank intro for $resource", outline.intro.isNotBlank())
            assertTrue(
                "Expected intro for $resource to mention '$keyword', got: ${outline.intro}",
                outline.intro.lowercase().contains(keyword),
            )
            assertTrue(
                "Expected intro length <= ${ArticleParser.MAX_INTRO_CHARS} for $resource, got ${outline.intro.length}",
                outline.intro.length <= ArticleParser.MAX_INTRO_CHARS,
            )
            assertFalse("Should strip CSS from $resource", outline.intro.contains(".mw-parser-output"))
            assertFalse("Should strip JS from $resource", outline.intro.contains("RLCONF"))
            assertFalse("Should strip zim-footer from $resource", outline.intro.contains("issued from Wikipedia"))
        }
    }

    @Test
    fun realWikipedia100Articles_extractOutlineSectionsAndTruncation() {
        val fungusHtml = loadResourceText("realzim/w100_fungus.html")
        val fungusOutline = ArticleParser.extractOutline(fungusHtml)

        assertTrue(fungusOutline.intro.startsWith("A fungus"))
        assertFalse("Should drop reference markers in Fungus intro", fungusOutline.intro.contains("[6]"))
        assertTrue("Expected many H2/H3 headings in Fungus", fungusOutline.headings.size >= 15)
        assertTrue(fungusOutline.headings.contains("Etymology"))
        assertTrue(fungusOutline.headings.contains("Morphology"))
        assertTrue(fungusOutline.headings.contains("Microscopic structures"))
        assertTrue(fungusOutline.headings.contains("Human use"))

        // Read a concise section
        val etymology = ArticleParser.extractSection(fungusHtml, "etymology")
        assertNotNull(etymology)
        assertEquals("Etymology", etymology!!.heading)
        assertTrue(etymology.content.isNotBlank())
        assertTrue(etymology.content.length <= ArticleParser.MAX_SECTION_CHARS)
        assertFalse("Should not leak references [1]", etymology.content.contains("[1]"))

        // Read a very long H2 section ("Evolution" or "Human use") and verify hard 2500-char cap
        val humanUse = ArticleParser.extractSection(fungusHtml, "Human use")
        assertNotNull(humanUse)
        assertTrue("Expected Human use section to be truncated", humanUse!!.truncated)
        assertTrue(
            "Expected Human use <= 2500 chars, got ${humanUse.content.length}",
            humanUse.content.length <= ArticleParser.MAX_SECTION_CHARS,
        )
        assertTrue(humanUse.content.endsWith(ArticleParser.TRUNCATION_MARKER))
        assertTrue(humanUse.content.lowercase().contains("penicillin") || humanUse.content.lowercase().contains("antibiotic"))

        // Verify Human and Raccoon full articles parse cleanly too
        val humanHtml = loadResourceText("realzim/w100_human.html")
        val humanOutline = ArticleParser.extractOutline(humanHtml)
        assertTrue(humanOutline.intro.lowercase().contains("human"))
        assertTrue(humanOutline.headings.size >= 10)

        val raccoonHtml = loadResourceText("realzim/w100_raccoon.html")
        val raccoonOutline = ArticleParser.extractOutline(raccoonHtml)
        assertTrue(raccoonOutline.intro.lowercase().contains("raccoon"))
        assertTrue(raccoonOutline.headings.size >= 5)
    }

    @Test
    fun realZimIndexJson_endToEndWithWikiToolSet() {
        val index = JSONObject(loadResourceText("realzim/index.json"))
        val archivesJson = index.getJSONArray("archives")
        val repo = ZimRepository()

        for (i in 0 until archivesJson.length()) {
            val entry = archivesJson.getJSONObject(i)
            val meta = entry.getJSONObject("archive")
            val sourceLabel = deriveSourceLabel(
                name = meta.optString("Name"),
                title = meta.optString("Title"),
                fileName = meta.optString("file"),
            )

            val articlesMap = LinkedHashMap<String, FakeZimSource.FakeArticle>()
            val articlesArr = entry.getJSONArray("articles")
            for (j in 0 until articlesArr.length()) {
                val art = articlesArr.getJSONObject(j)
                val title = art.getString("title")
                val path = art.getString("path")
                val file = art.getString("file")
                articlesMap[path] = FakeZimSource.FakeArticle(
                    title = title,
                    path = path,
                    html = loadResourceText("realzim/$file"),
                )
            }

            val searchObj = entry.getJSONObject("search")
            val source = FakeZimSource(
                id = meta.getString("file"),
                displayName = meta.getString("Title"),
                sourceLabel = sourceLabel,
                articles = articlesMap,
                customSearch = { q, max ->
                    val matchedKey = searchObj.keys().asSequence().firstOrNull {
                        it.equals(q, ignoreCase = true) || q.lowercase().contains(it.lowercase())
                    }
                    if (matchedKey != null) {
                        val hitsArr = searchObj.getJSONArray(matchedKey)
                        (0 until hitsArr.length()).take(max).map { idx ->
                            val h = hitsArr.getJSONObject(idx)
                            ZimSearchHit(
                                title = h.getString("title"),
                                path = h.getString("path"),
                                snippet = ArticleParser.cleanSnippet(h.getString("snippet")),
                                score = 100 - idx,
                            )
                        }
                    } else {
                        emptyList()
                    }
                },
            )
            repo.addSource(source)
        }

        // Verify source labels derived from real Kiwix metadata
        assertEquals(setOf("WikiMed", "Wikipedia"), repo.archives.value.map { it.sourceLabel }.toSet())

        val events = mutableListOf<ToolEvent>()
        val tools = WikiToolEngine(repo) { events.add(it) }

        // Search real Xapian snippets (should strip <b> tags)
        val groups = JSONObject(tools.searchWiki("penicillin", maxResults = 3)).getJSONArray("results_by_source")
        val wikiGroup = (0 until groups.length()).map { groups.getJSONObject(it) }
            .first { it.getString("source") == "Wikipedia" }
        val searchHits = wikiGroup.getJSONArray("results")
        assertTrue(searchHits.length() in 1..3)
        val firstHit = searchHits.getJSONObject(0)
        assertEquals("Fungus", firstHit.getString("title"))
        assertEquals("[Wikipedia: Fungus]", firstHit.getString("citation"))
        assertFalse("Snippet must have <b> stripped", firstHit.getString("snippet").contains("<b>"))

        // Read outline & section on real Fungus HTML via WikiToolSet
        val outline = JSONObject(tools.getArticleOutline("Fungus"))
        assertEquals("Wikipedia", outline.getString("source"))
        assertTrue(outline.getJSONArray("headings").length() > 10)

        val section = JSONObject(tools.readArticleSection("Fungus", "Therapeutic uses"))
        assertEquals("Therapeutic uses", section.getString("heading"))
        assertTrue(section.getString("content").length <= 2500)
        assertTrue(section.getString("content").lowercase().contains("penicillin"))

        assertEquals(3, events.size)
        assertTrue(events.all { !it.isError })
    }
}
