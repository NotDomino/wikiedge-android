package com.dom.wikiedge.zim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZimRepositoryTest {

    @Test
    fun deriveSourceLabel_followsWikiMedWikipediaTitlePrecedence() {
        assertEquals(
            "WikiMed",
            deriveSourceLabel("wikipedia_en_medicine", "WikiMed Medical Encyclopedia", "wikipedia_en_medicine_mini_2026-10.zim"),
        )
        assertEquals(
            "WikiMed",
            deriveSourceLabel("mdwiki_en_all", "MDWiki", "mdwiki.zim"),
        )
        assertEquals(
            "Wikipedia",
            deriveSourceLabel("wikipedia_en_100", "Wikipedia 100", "wikipedia_en_100_2026-08.zim"),
        )
        assertEquals(
            "Wikivoyage",
            deriveSourceLabel("wikivoyage_en", "Wikivoyage", "wikivoyage_en_all.zim"),
        )
        assertEquals(
            "survival_guide",
            deriveSourceLabel(null, null, "/storage/emulated/0/survival_guide.zim"),
        )
    }

    @Test
    fun repository_addToggleRemove_updatesStateFlowAndClosesSource() {
        val repo = ZimRepository()
        val medSource = FakeZimSource(
            id = "med",
            displayName = "WikiMed",
            sourceLabel = "WikiMed",
        )
        val wikiSource = FakeZimSource(
            id = "wiki",
            displayName = "Wikipedia",
            sourceLabel = "Wikipedia",
        )

        assertTrue(repo.archives.value.isEmpty())

        assertTrue(repo.addSource(medSource).isSuccess)
        assertTrue(repo.addSource(wikiSource).isSuccess)
        assertEquals(2, repo.archives.value.size)
        assertTrue(repo.archives.value.all { it.enabled })

        assertTrue(repo.setEnabled("med", false))
        assertFalse(repo.archives.value.first { it.id == "med" }.enabled)
        assertTrue(repo.archives.value.first { it.id == "wiki" }.enabled)

        assertTrue(repo.toggleEnabled("med"))
        assertTrue(repo.archives.value.first { it.id == "med" }.enabled)

        assertTrue(repo.removeSource("med"))
        assertTrue(medSource.closed)
        assertEquals(listOf("wiki"), repo.archives.value.map { it.id })

        repo.close()
        assertTrue(wikiSource.closed)
        assertTrue(repo.archives.value.isEmpty())
    }

    @Test
    fun search_mergesEnabledSourcesRespectsMaxResultsAndExcludesDisabled() {
        val repo = ZimRepository()
        val med = FakeZimSource(
            id = "med",
            displayName = "WikiMed",
            sourceLabel = "WikiMed",
            customSearch = { _, max ->
                listOf(
                    ZimSearchHit("Hypothermia", "Hypothermia", "Med hypothermia", score = 95),
                    ZimSearchHit("Frostbite", "Frostbite", "Med frostbite", score = 80),
                    ZimSearchHit("Trench foot", "Trench_foot", "Med trench foot", score = 70),
                ).take(max)
            },
        )
        val wiki = FakeZimSource(
            id = "wiki",
            displayName = "Wikipedia",
            sourceLabel = "Wikipedia",
            customSearch = { _, max ->
                listOf(
                    ZimSearchHit("Hypothermia", "Hypothermia", "Wiki hypothermia", score = 90),
                    ZimSearchHit("Cold weather", "Cold_weather", "Wiki cold weather", score = 75),
                    ZimSearchHit("Wind chill", "Wind_chill", "Wiki wind chill", score = 65),
                ).take(max)
            },
        )

        repo.addSource(med)
        repo.addSource(wiki)

        val merged = repo.search("cold", maxResults = 4)
        assertTrue(merged.errors.isEmpty())
        assertEquals(4, merged.hits.size)
        assertEquals(setOf("WikiMed", "Wikipedia"), merged.hits.map { it.source }.toSet())
        // Rank 0 hits come first ordered by score, then rank 1 hits.
        assertEquals("WikiMed", merged.hits[0].source)
        assertEquals("Hypothermia", merged.hits[0].title)
        assertEquals("Wikipedia", merged.hits[1].source)
        assertEquals("Hypothermia", merged.hits[1].title)

        // Disabling WikiMed leaves only Wikipedia hits.
        repo.setEnabled("med", false)
        val wikiOnly = repo.search("cold", maxResults = 5)
        assertEquals(3, wikiOnly.hits.size)
        assertTrue(wikiOnly.hits.all { it.source == "Wikipedia" })
    }

    @Test
    fun getArticle_prefersExactOrCaseInsensitiveAcrossSourcesBeforeSearchFallback() {
        val repo = ZimRepository()
        val wiki = FakeZimSource(
            id = "wiki",
            displayName = "Wikipedia",
            sourceLabel = "Wikipedia",
            articles = mapOf(
                "Cold" to FakeZimSource.FakeArticle(
                    title = "Cold",
                    path = "Cold",
                    html = "<p>Cold exposure can lead to hypothermia.</p>",
                )
            ),
        )
        val med = FakeZimSource(
            id = "med",
            displayName = "WikiMed",
            sourceLabel = "WikiMed",
            articles = mapOf(
                "Hypothermia" to FakeZimSource.FakeArticle(
                    title = "Hypothermia",
                    path = "Hypothermia",
                    html = loadResourceText("fixtures/hypothermia_plain.html"),
                )
            ),
        )

        repo.addSource(wiki)
        repo.addSource(med)

        // Even though Wikipedia is first and would match "hypothermia" via search fallback,
        // Pass 1 finds the exact/case-insensitive match in WikiMed.
        val result = repo.getArticle("hypothermia")
        assertNull(result.error)
        assertNotNull(result.article)
        assertEquals("WikiMed", result.sourceLabel)
        assertEquals("Hypothermia", result.article!!.title)
    }

    @Test
    fun repository_catchesUnsatisfiedLinkErrorAndOomWithoutCrashing() {
        val repo = ZimRepository()
        val brokenLinkSource = object : ZimSource {
            override val id = "broken-jni"
            override val displayName = "Broken JNI ZIM"
            override val sourceLabel = "Broken"
            override fun search(query: String, maxResults: Int): List<ZimSearchHit> {
                throw UnsatisfiedLinkError("libzim_wrapper.so not found")
            }
            override fun getArticleHtml(titleOrPath: String): String? {
                throw OutOfMemoryError("native allocation failed")
            }
        }
        val healthySource = FakeZimSource(
            id = "healthy",
            displayName = "WikiMed",
            sourceLabel = "WikiMed",
            articles = mapOf(
                "Hypothermia" to FakeZimSource.FakeArticle(
                    title = "Hypothermia",
                    path = "Hypothermia",
                    html = loadResourceText("fixtures/hypothermia_plain.html"),
                )
            ),
        )

        repo.addSource(brokenLinkSource)
        repo.addSource(healthySource)

        val searchResult = repo.search("hypothermia", maxResults = 5)
        assertEquals(1, searchResult.hits.size)
        assertEquals("WikiMed", searchResult.hits.first().source)
        assertEquals(1, searchResult.errors.size)
        assertTrue(searchResult.errors.first().contains("libzim_wrapper.so"))

        val articleResult = repo.getArticle("Hypothermia")
        assertNull(articleResult.error)
        assertNotNull(articleResult.article)
        assertEquals("WikiMed", articleResult.sourceLabel)
    }
}
