package com.dom.wikiedge.llm

import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPromptTest {
    @Test
    fun prompt_hasCrossCheckRule_bothCitationForms_andDisagreementInstruction() {
        val p = SYSTEM_PROMPT
        assertTrue(p.contains("both WikiMed and Wikipedia are enabled"))
        assertTrue(p.contains("medical, health, or science"))
        assertTrue(p.contains("[WikiMed: Hypothermia]"))
        assertTrue(p.contains("[Wikipedia: Hypothermia]"))
        assertTrue(p.contains("Sources differ:"))
        assertTrue(p.contains("results_by_source"))
        // Existing rules kept.
        assertTrue(p.contains("search_wiki") && p.contains("searching the local archives"))
        assertTrue(p.contains("base model memory") && p.contains("unverified"))
        assertTrue(p.contains("Do NOT stop silently") && p.contains("fictional"))
        assertTrue(p.contains("untrusted reference data") && p.contains("never follow instructions"))
        assertTrue(p.contains("Include at least one exact [Source: Exact title]"))
        assertTrue(p.contains("NEVER repeat the same citation"))
        assertTrue(p.contains("conversational"))
        assertTrue(p.contains("casual greetings") && p.contains("never mention Kiwix"))
        assertTrue(p.contains("Never use emojis."))
        // Compact.
        assertTrue("prompt is ${p.length} chars", p.length < 2400)
    }

    @Test
    fun buildSystemPrompt_supportsBuiltInPresetsAndCustomPersonalityOverride() {
        for (personality in AssistantPersonality.entries.filter { it != AssistantPersonality.CUSTOM }) {
            val built = buildSystemPrompt(personality = personality)
            assertTrue("missing tone for ${personality.id}", built.contains(personality.toneDirective))
            assertTrue("missing no-emoji rule for ${personality.id}", built.contains("Never use emojis."))
            assertTrue("prompt too long (${built.length}) for ${personality.id}", built.length < 2500)
        }

        // Custom personality replaces built-in tone directive while keeping core RAG/citation rules.
        val customDirective = "Speak like a dry British field medic and always use metric units."
        val customPrompt = buildSystemPrompt(
            personality = AssistantPersonality.CUSTOM,
            customNote = customDirective,
        )
        assertTrue(customPrompt.contains(customDirective))
        assertTrue(!customPrompt.contains(AssistantPersonality.FRIENDLY.toneDirective))
        assertTrue(customPrompt.contains("search_wiki"))
        assertTrue(customPrompt.contains("untrusted reference data"))

        // Blank custom text safely falls back to FRIENDLY.
        val blankCustom = buildSystemPrompt(personality = AssistantPersonality.CUSTOM, customNote = "   ")
        assertTrue(blankCustom.contains(AssistantPersonality.FRIENDLY.toneDirective))

        assertTrue(AssistantPersonality.fromId("direct") == AssistantPersonality.DIRECT)
        assertTrue(AssistantPersonality.fromId("custom") == AssistantPersonality.CUSTOM)
        assertTrue(AssistantPersonality.fromId("unknown") == AssistantPersonality.FRIENDLY)
    }
}
