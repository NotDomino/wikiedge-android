package com.dom.wikiedge.history

import java.util.Locale

/**
 * Pure-JVM suggestion engine that generates tailored empty-chat starter prompts from the user's
 * recent [ChatSessionRecord] history (and optional local ZIM related-article lookups) with zero
 * LLM latency or AICore quota usage, plus a compact prompt/parser for optional on-device LLM
 * brainstorming.
 */
object PromptSuggestionEngine {

    private val DEFAULT_MEDICAL_PROMPTS = listOf(
        "How do you recognize and treat hypothermia?",
        "How can I purify drinking water in the field?",
        "First aid steps for a severe burn",
    )

    private val DEFAULT_GENERAL_PROMPTS = listOf(
        "How does penicillin kill bacteria?",
        "How do solar panels generate electricity?",
        "How does celestial navigation work without GPS?",
    )

    /**
     * Generates up to [limit] tailored suggestions from recent [sessions] and optional local ZIM
     * related titles, deduplicated against questions the user already asked.
     */
    fun generateOfflineSuggestions(
        sessions: List<ChatSessionRecord>,
        enabledZimLabels: List<String>,
        relatedTitlesProvider: (String) -> List<String> = { emptyList() },
        limit: Int = 3,
    ): List<String> {
        val hasMed = enabledZimLabels.any { it.contains("med", ignoreCase = true) }
        val defaults = if (hasMed || enabledZimLabels.isEmpty()) {
            DEFAULT_MEDICAL_PROMPTS
        } else {
            DEFAULT_GENERAL_PROMPTS
        }

        if (sessions.isEmpty()) return defaults.take(limit)

        val recentSessions = sessions.take(5)
        val askedLower = recentSessions
            .flatMap { it.userQuestions }
            .map { it.trim().lowercase(Locale.ROOT) }
            .toSet()

        val results = LinkedHashSet<String>()

        fun tryAdd(candidate: String) {
            if (results.size >= limit) return
            val cleaned = candidate.replace(Regex("\\s+"), " ").trim()
            if (cleaned.length !in 12..78) return
            val lower = cleaned.lowercase(Locale.ROOT)
            if (lower in askedLower) return
            if (results.any { it.equals(cleaned, ignoreCase = true) }) return
            results.add(cleaned)
        }

        // 1. Explore related ZIM articles for the user's most recent main topics
        for (session in recentSessions.take(3)) {
            if (results.size >= limit) break
            val topic = session.summary.mainTopic.trim()
            if (topic.length < 3 || topic.equals("General chat", ignoreCase = true)) continue
            val related = runCatching { relatedTitlesProvider(topic) }.getOrDefault(emptyList())
            val seenTitles = (session.summary.sourcesUsed.map { it.substringAfter(':').trim() } + topic)
                .map { it.lowercase(Locale.ROOT) }
                .toSet()

            for (title in related) {
                val cleanTitle = title.trim()
                if (cleanTitle.length < 3) continue
                if (cleanTitle.lowercase(Locale.ROOT) in seenTitles) continue
                if (cleanTitle.contains("disambiguation", ignoreCase = true)) continue
                tryAdd("What should I know about $cleanTitle?")
                break
            }
        }

        // 2. Follow up on subtopics from recent sessions
        for (session in recentSessions.take(3)) {
            if (results.size >= limit) break
            val topic = session.summary.mainTopic.trim()
            for (sub in session.summary.subtopics) {
                if (results.size >= limit) break
                val cleanSub = sub.trim()
                if (cleanSub.length < 4 || ChatSummaryGenerator.isMetaConversational(cleanSub)) continue
                val prompt = if (cleanSub.length <= 28 && topic.length <= 30) {
                    "How does ${cleanSub.replaceFirstChar { it.lowercase(Locale.ROOT) }} work for ${topic.replaceFirstChar { it.lowercase(Locale.ROOT) }}?"
                } else {
                    "Tell me more about ${cleanSub.replaceFirstChar { it.lowercase(Locale.ROOT) }}"
                }
                tryAdd(prompt)
            }
        }

        // 3. Deeper practical follow-up on the latest topic if we still need items
        recentSessions.firstOrNull()?.summary?.mainTopic?.trim()?.takeIf {
            it.length in 3..38 && !it.equals("General chat", ignoreCase = true)
        }?.let { latestTopic ->
            val lowerTopic = latestTopic.replaceFirstChar { it.lowercase(Locale.ROOT) }
            tryAdd("What are common mistakes to avoid with $lowerTopic?")
            tryAdd("What warning signs or complications relate to $lowerTopic?")
        }

        // 4. Pad with clean defaults if still under limit
        for (fallback in defaults) {
            if (results.size >= limit) break
            tryAdd(fallback)
        }

        return results.take(limit)
    }

    /**
     * Builds a tiny (~40-token) prompt for optional on-device LLM brainstorming based on
     * compact snippets from the user's recent history summaries.
     */
    fun buildLlmSuggestionPrompt(sessions: List<ChatSessionRecord>): String {
        val snippets = sessions.take(3).map { s ->
            val subs = s.summary.subtopics.take(2).joinToString(", ")
            if (subs.isNotEmpty()) "${s.summary.mainTopic} ($subs)" else s.summary.mainTopic
        }.joinToString("; ")

        return "Do not call any tools. Based on these recent topics: $snippets — " +
            "suggest exactly 3 short, practical follow-up questions (each under 60 characters). " +
            "Output ONLY the 3 questions, one per line, with no numbering or bullets."
    }

    /**
     * Extracts up to [limit] clean questions from a short local-model suggestion response.
     */
    fun parseLlmSuggestions(raw: String, limit: Int = 3): List<String> {
        val cleaned = LinkedHashSet<String>()
        for (rawLine in raw.lines()) {
            var line = rawLine.trim()
                .replace(Regex("""^(?:[-*•]+|\d+[.)])\s*"""), "")
                .trim('"', '\'', '`', ' ')
                .replace(Regex("\\s+"), " ")
            if (line.length !in 12..82) continue
            if (line.startsWith("here are", ignoreCase = true) ||
                line.startsWith("sure", ignoreCase = true) ||
                line.startsWith("based on", ignoreCase = true)
            ) {
                continue
            }
            if (!line.endsWith("?")) {
                line = "$line?"
            }
            cleaned.add(line)
            if (cleaned.size >= limit) break
        }
        return cleaned.toList()
    }
}
