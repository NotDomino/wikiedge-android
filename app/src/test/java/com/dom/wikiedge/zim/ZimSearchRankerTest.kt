package com.dom.wikiedge.zim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZimSearchRankerTest {

    @Test
    fun hybridFusion_promotesCanonicalBurnAheadOfNicheBurnAndListPages() {
        val exactHits = listOf(
            ZimSearchHit(title = "Burn", path = "A/Burn", snippet = "", score = 100),
        )
        val suggestionHits = listOf(
            ZimSearchHit(title = "Burn", path = "A/Burn", snippet = "", score = 0),
            ZimSearchHit(title = "Burn center", path = "A/Burn_center", snippet = "", score = 0),
        )
        val fulltextHits = listOf(
            ZimSearchHit(
                title = "List of first response mnemonics",
                path = "A/List_of_first_response_mnemonics",
                snippet = "First aid steps for a burn...",
                score = 99,
            ),
            ZimSearchHit(
                title = "Low-temperature burn",
                path = "A/Low-temperature_burn",
                snippet = "Cool the burn with running water...",
                score = 95,
            ),
            ZimSearchHit(
                title = "Burn",
                path = "A/Burn",
                snippet = "A burn is an injury to skin or other organic tissue...",
                score = 80,
            ),
        )

        val fused = ZimSearchRanker.fuseHybridHits(
            query = "first aid steps for a burn",
            exactHits = exactHits,
            suggestionHits = suggestionHits,
            fulltextHits = fulltextHits,
            maxResults = 3,
        )

        assertEquals(3, fused.size)
        assertEquals("Burn", fused[0].title)
        // Must preserve the full-text snippet when deduplicating with exact/suggestion hits.
        assertTrue(fused[0].snippet.contains("injury to skin"))
        // List page should be demoted out of top results (below burn articles).
        assertTrue(
            "expected List page demoted below burn articles: ${fused.map { it.title }}",
            fused.none { it.title.startsWith("List of") },
        )
    }

    @Test
    fun extractCoreTitleCandidates_findsCoreEncyclopedicTopic() {
        val candidates = ZimSearchRanker.extractCoreTitleCandidates("What are the first aid steps for a burn?")
        assertTrue("expected 'burn' in $candidates", candidates.any { it.equals("burn", ignoreCase = true) })
        assertTrue("expected 'first aid burn' in $candidates", candidates.any { it.contains("first aid") })
    }

    @Test
    fun buildRelaxedQuery_stripsFillerWordsAndReturnsNullWhenUnchanged() {
        assertEquals("venomous snakebite", ZimSearchRanker.buildRelaxedQuery("how should i treat a venomous snakebite?"))
        assertNull(ZimSearchRanker.buildRelaxedQuery("hypothermia"))
    }
}
