package com.dom.wikiedge.history

import com.dom.wikiedge.ui.chat.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSuggestionEngineTest {

    @Test
    fun offlineSuggestions_usesRelatedZimTitlesAndSubtopicsWithoutRepeatingAskedQuestions() {
        val sessions = listOf(
            ChatSessionRecord(
                id = "s1",
                createdAtMs = 1_000L,
                updatedAtMs = 2_000L,
                summary = ChatSessionSummary(
                    headline = "Portable water purification · Boiling",
                    mainTopic = "Portable water purification",
                    subtopics = listOf("Boiling", "Chemical disinfection"),
                    sourcesUsed = listOf("WikiMed: Portable water purification"),
                    turnCount = 1,
                ),
                messages = listOf(
                    SavedChatMessage(
                        id = "u1",
                        role = MessageRole.USER,
                        text = "How can I purify drinking water in the field?",
                    ),
                ),
            ),
        )

        val suggestions = PromptSuggestionEngine.generateOfflineSuggestions(
            sessions = sessions,
            enabledZimLabels = listOf("WikiMed", "Wikipedia"),
            relatedTitlesProvider = {
                listOf("Portable water purification", "Solar water disinfection", "Waterborne diseases")
            },
        )

        assertEquals(3, suggestions.size)
        assertTrue(
            "Expected related article Solar water disinfection in suggestions: $suggestions",
            suggestions.any { it.contains("Solar water disinfection", ignoreCase = true) },
        )
        assertFalse(
            "Should not repeat already-asked question: $suggestions",
            suggestions.any { it.equals("How can I purify drinking water in the field?", ignoreCase = true) },
        )
    }

    @Test
    fun parseLlmSuggestions_stripsNumberingQuotesAndPreamble() {
        val raw = """
            Here are 3 follow-up questions:
            1. How does solar water disinfection kill viruses?
            - "What is the shelf life of iodine water tablets?"
            3) When should you avoid activated carbon filters
        """.trimIndent()

        val parsed = PromptSuggestionEngine.parseLlmSuggestions(raw)
        assertEquals(
            listOf(
                "How does solar water disinfection kill viruses?",
                "What is the shelf life of iodine water tablets?",
                "When should you avoid activated carbon filters?",
            ),
            parsed,
        )
    }
}
