package com.dom.wikiedge.zim

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies clinical & factual retrieval fidelity on real Kiwix medical/Wikipedia HTML exports,
 * ensuring critical numbers, severity tiers, and treatment details in multi-paragraph mini ZIM
 * articles are never silently dropped, and verifying abstention cues for nonexistent topics.
 */
class RetrievalAccuracyTest {

    private fun buildRealFixtureEngine(): WikiToolEngine {
        val repo = ZimRepository()
        val wikimed = FakeZimSource(
            id = "wikipedia_en_medicine_mini_2026-10.zim",
            displayName = "WikiMed Medical Encyclopedia",
            sourceLabel = "WikiMed",
            articles = listOf(
                "Hypothermia" to "realzim/hypothermia.html",
                "Burn" to "realzim/burn.html",
                "Dehydration" to "realzim/dehydration.html",
                "Snakebite" to "realzim/snakebite.html",
            ).associate { (title, res) ->
                title to FakeZimSource.FakeArticle(title, title, loadResourceText(res))
            },
        )
        val wikipedia = FakeZimSource(
            id = "wikipedia_en_100_2026-08.zim",
            displayName = "Wikipedia 100",
            sourceLabel = "Wikipedia",
            articles = mapOf(
                "Fungus" to FakeZimSource.FakeArticle("Fungus", "Fungus", loadResourceText("realzim/w100_fungus.html")),
            ),
        )
        repo.addSource(wikimed)
        repo.addSource(wikipedia)
        return WikiToolEngine(repo)
    }

    @Test
    fun miniZimHypothermia_preservesTemperatureThresholdAndTreatmentParagraph() {
        val engine = buildRealFixtureEngine()

        val outline = JSONObject(engine.getArticleOutline("Hypothermia", source = "WikiMed"))
        assertTrue(outline.getString("intro").contains("35.0 °C"))
        assertTrue(outline.getString("intro").contains("95.0 °F"))
        // Mini ZIM has no H2 sections -> full_lead must include treatment from p[2]!
        val fullLead = outline.getString("full_lead")
        assertTrue("Expected mild hypothermia treatment in full_lead", fullLead.contains("warm drinks"))
        assertTrue("Expected moderate hypothermia treatment in full_lead", fullLead.contains("heating blankets"))
        assertTrue("Expected cold water immersion cause in full_lead", fullLead.contains("cold water immersion"))
        assertTrue(fullLead.length <= ArticleParser.MAX_SECTION_CHARS)

        // Reading "Introduction" also returns the full multi-paragraph lead.
        val introSection = JSONObject(engine.readArticleSection("Hypothermia", "Introduction", source = "WikiMed"))
        assertFalse(introSection.has("error"))
        assertTrue(introSection.getString("content").contains("warm drinks"))
        assertTrue(introSection.getString("content").contains("heating blankets"))

        // Even if the model asks for "Treatment" on an intro-only mini article, full_lead is returned alongside the hint.
        val fallback = JSONObject(engine.readArticleSection("Hypothermia", "Treatment", source = "WikiMed"))
        assertTrue(fallback.getString("error").contains("intro-only"))
        assertTrue(fallback.getString("full_lead").contains("warm drinks"))
    }

    @Test
    fun miniZimBurnDehydrationSnakebite_preserveClinicalClassificationAndTreatment() {
        val engine = buildRealFixtureEngine()

        val burn = JSONObject(engine.getArticleOutline("Burn", source = "WikiMed"))
        val burnLead = burn.getString("full_lead")
        assertTrue(burnLead.contains("first-degree burns"))
        assertTrue(burnLead.contains("Treatment depends on the severity"))

        val dehydration = JSONObject(engine.getArticleOutline("Dehydration", source = "WikiMed"))
        val dehydLead = dehydration.getString("full_lead")
        assertTrue(dehydLead.contains("3–4%"))
        assertTrue(dehydLead.contains("5–8%"))
        assertTrue(dehydLead.contains("hypernatremia"))
        assertTrue(dehydLead.contains("hypovolemia"))

        val snakebite = JSONObject(engine.getArticleOutline("Snakebite", source = "WikiMed"))
        val snakeLead = snakebite.getString("full_lead")
        assertTrue(snakeLead.contains("envenomation"))
        assertTrue(snakeLead.contains("venomous"))
        // Should not leak CSS/JS/footer noise
        assertFalse(snakeLead.contains(".mw-parser-output"))
        assertFalse(snakeLead.contains("issued from Wikipedia"))
    }

    @Test
    fun nonexistentTopic_returnsEmptyResultsAndExplicitUnverifiedNote() {
        val engine = buildRealFixtureEngine()
        val result = JSONObject(engine.searchWiki("Zyxelmorian Hyperthermia Syndrome"))
        val groups = result.getJSONArray("results_by_source")
        assertTrue(groups.length() == 2)
        for (i in 0 until groups.length()) {
            assertTrue(groups.getJSONObject(i).getJSONArray("results").length() == 0)
        }
        assertTrue(result.getString("note").contains("unverified"))
    }
}
