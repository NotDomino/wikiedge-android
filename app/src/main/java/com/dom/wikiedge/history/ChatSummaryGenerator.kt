package com.dom.wikiedge.history

import com.dom.wikiedge.ui.chat.MessageRole
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure-JVM deterministic human summary generator for WikiEdge chats.
 *
 * Extracts the main topic, subtopics, and referenced local wiki articles from tool calls,
 * inline `[Source: Title]` citations, Markdown subheadings, and user prompts — with zero
 * model latency and zero AICore quota cost.
 */
object ChatSummaryGenerator {

    private val CITATION_REGEX = Regex("""\[([A-Za-z][A-Za-z0-9 _.-]{1,31}):\s+([^\]]+)]""")
    private val HEADING_REGEX = Regex("""(?m)^\s*#{1,3}\s+(.+?)\s*$""")
    private val BOLD_LEAD_REGEX = Regex("""(?m)^\s*(?:[-*]|\d+\.)?\s*\*\*([^*]{3,52})\*\*""")
    private val MULTISPACE_REGEX = Regex("""\s+""")

    private val GENERIC_HEADINGS = setOf(
        "summary",
        "overview",
        "introduction",
        "intro",
        "conclusion",
        "notes",
        "note",
        "references",
        "sources",
        "details",
        "key points",
        "key takeaways",
        "important",
        "warning",
        "disclaimer",
        "answer",
        "response",
        "general",
    )

    private val QUESTION_PREFIXES = listOf(
        "how do you ",
        "how do i ",
        "how can i ",
        "how should i ",
        "how should a ",
        "how should ",
        "how to ",
        "how does ",
        "how is ",
        "how are ",
        "what is the ",
        "what is a ",
        "what is ",
        "what are the ",
        "what are ",
        "can you explain ",
        "can you tell me about ",
        "can you tell me ",
        "tell me about ",
        "explain ",
        "describe ",
        "why does ",
        "why do ",
        "why is ",
        "when should i ",
        "when do you ",
        "where can i ",
        "give me ",
        "list ",
        "please ",
    )

    private val TIME_FORMAT = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val DAY_DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("EEE, MMM d 'at' h:mm a", Locale.US)
    private val SHORT_DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("MMM d · h:mm a", Locale.US)

    fun summarize(messages: List<SavedChatMessage>): ChatSessionSummary {
        val userPrompts = messages
            .filter { it.role == MessageRole.USER && it.text.isNotBlank() }
            .map { it.text.trim() }
        val assistantMessages = messages
            .filter { it.role == MessageRole.ASSISTANT && !it.isError }

        val sourcesUsed = LinkedHashSet<String>()
        val articleTitles = LinkedHashSet<String>()
        val sectionHeadings = LinkedHashSet<String>()
        val assistantSubheadings = LinkedHashSet<String>()

        for (msg in assistantMessages) {
            // 1. Tool-event sources & exact article/section arguments.
            // Ignore `search_wiki` candidate lists so un-opened search hits never pollute subtopics
            // or referenced sources — only articles actually inspected or cited count.
            for (event in msg.toolEvents) {
                val isArticleReadTool = event.toolName == "get_article_outline" ||
                    event.toolName == "read_article_section"
                if (isArticleReadTool && !event.isError) {
                    for (src in event.sources) {
                        val cleanedSrc = src.trim()
                        if (cleanedSrc.isNotEmpty()) {
                            sourcesUsed.add(cleanedSrc)
                            val title = cleanedSrc.substringAfter(':', "").trim()
                            if (title.isNotEmpty()) articleTitles.add(title)
                        }
                    }
                    event.arguments["article_title"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        articleTitles.add(it)
                    }
                    event.arguments["section_heading"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { heading ->
                        if (!isGenericLabel(heading)) {
                            sectionHeadings.add(cleanLabel(heading))
                        }
                    }
                }
            }

            // 2. Inline [Source: Title] citations from the answer text
            for (match in CITATION_REGEX.findAll(msg.text)) {
                val src = match.groupValues[1].trim()
                val title = match.groupValues[2].trim()
                if (src.isNotEmpty() && title.isNotEmpty()) {
                    sourcesUsed.add("$src: $title")
                    articleTitles.add(title)
                }
            }

            // 3. Markdown headings & bold bullet leads from the assistant answer
            for (match in HEADING_REGEX.findAll(msg.text)) {
                val h = cleanLabel(match.groupValues[1])
                if (h.length in 3..48 && !isGenericLabel(h)) {
                    assistantSubheadings.add(h)
                }
            }
            if (assistantSubheadings.size < 3) {
                for (match in BOLD_LEAD_REGEX.findAll(msg.text)) {
                    val h = cleanLabel(match.groupValues[1])
                    if (h.length in 3..42 && !isGenericLabel(h)) {
                        assistantSubheadings.add(h)
                    }
                }
            }
        }

        val cleanedPrompts = userPrompts.mapNotNull { extractPromptTopic(it) }

        // Main topic: prefer the primary grounded wiki article title if present, else the first cleaned prompt.
        val mainTopic = articleTitles.firstOrNull()?.let { cleanLabel(it) }
            ?: cleanedPrompts.firstOrNull()
            ?: "General chat"

        // Subtopics: gather secondary article titles, section headings, assistant subheadings, and follow-up prompts.
        val subtopics = LinkedHashSet<String>()
        val mainLower = mainTopic.lowercase(Locale.ROOT)

        fun tryAddSubtopic(candidate: String) {
            if (subtopics.size >= 4) return
            val cleaned = cleanLabel(candidate)
            if (cleaned.length < 3 || isGenericLabel(cleaned)) return
            val lower = cleaned.lowercase(Locale.ROOT)
            if (lower == mainLower || lower.contains(mainLower) && lower.length <= mainLower.length + 4) return
            if (subtopics.any { it.equals(cleaned, ignoreCase = true) }) return
            subtopics.add(cleaned)
        }

        // Follow-up article titles (great when user pivots from Hypothermia -> Frostbite)
        articleTitles.drop(1).forEach { tryAddSubtopic(it) }
        // Exact wiki sections actually read by the assistant
        sectionHeadings.forEach { tryAddSubtopic(it) }
        // Additional user prompt topics in multi-turn conversations
        cleanedPrompts.drop(1).forEach { tryAddSubtopic(it) }
        // Structured markdown subheadings from the assistant's reply
        assistantSubheadings.forEach { tryAddSubtopic(it) }
        // If still empty and the first prompt adds context beyond the article title (e.g. "recognize and treat mild hypothermia")
        if (subtopics.isEmpty()) {
            cleanedPrompts.firstOrNull()?.let { firstPrompt ->
                if (!firstPrompt.equals(mainTopic, ignoreCase = true)) {
                    tryAddSubtopic(firstPrompt)
                }
            }
        }

        val headline = buildHeadline(mainTopic, subtopics.toList())

        return ChatSessionSummary(
            headline = headline,
            mainTopic = mainTopic,
            subtopics = subtopics.toList(),
            sourcesUsed = sourcesUsed.toList(),
            turnCount = userPrompts.size,
        )
    }

    /**
     * Formats a natural, conversational human recap of when the chat happened and what it covered, e.g.:
     * "Today at 6:15 PM — You generally asked about Portable water purification, covering boiling
     * duration, high altitude, and filtration."
     */
    fun formatHumanDigest(
        session: ChatSessionRecord,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val whenLabel = formatWhenPrefix(session.updatedAtMs, nowMs, zoneId)
        val topic = session.customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: session.summary.mainTopic
        val subtopics = session.summary.subtopics
        val turns = session.summary.turnCount

        val lead = if (turns > 1) {
            "$whenLabel — Across $turns questions, you generally asked about $topic"
        } else {
            "$whenLabel — You generally asked about $topic"
        }

        val detail = when (subtopics.size) {
            0 -> "."
            1 -> ", focusing on ${subtopics[0].replaceFirstChar { it.lowercase(Locale.ROOT) }}."
            2 -> ", covering ${subtopics[0].replaceFirstChar { it.lowercase(Locale.ROOT) }} and ${subtopics[1].replaceFirstChar { it.lowercase(Locale.ROOT) }}."
            else -> {
                val shown = subtopics.take(3).map { it.replaceFirstChar { c -> c.lowercase(Locale.ROOT) } }
                ", covering ${shown[0]}, ${shown[1]}, and ${shown[2]}."
            }
        }
        return lead + detail
    }

    fun formatDateBucket(
        timestampMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val date = Instant.ofEpochMilli(timestampMs).atZone(zoneId).toLocalDate()
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        return when {
            date == today -> "Today"
            date == today.minusDays(1) -> "Yesterday"
            !date.isBefore(today.minusDays(7)) -> "This Week"
            else -> "Earlier"
        }
    }

    fun formatRelativeTimestamp(
        timestampMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val zoned = Instant.ofEpochMilli(timestampMs).atZone(zoneId)
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val date: LocalDate = zoned.toLocalDate()
        return when (date) {
            today -> "Today · ${zoned.format(TIME_FORMAT)}"
            today.minusDays(1) -> "Yesterday · ${zoned.format(TIME_FORMAT)}"
            else -> zoned.format(SHORT_DATE_TIME_FORMAT)
        }
    }

    private fun formatWhenPrefix(
        timestampMs: Long,
        nowMs: Long,
        zoneId: ZoneId,
    ): String {
        val zoned = Instant.ofEpochMilli(timestampMs).atZone(zoneId)
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        return when (zoned.toLocalDate()) {
            today -> "Today at ${zoned.format(TIME_FORMAT)}"
            today.minusDays(1) -> "Yesterday at ${zoned.format(TIME_FORMAT)}"
            else -> "On ${zoned.format(DAY_DATE_TIME_FORMAT)}"
        }
    }

    internal fun extractPromptTopic(rawPrompt: String): String? {
        var text = rawPrompt
            .replace(MULTISPACE_REGEX, " ")
            .trim()
            .trimEnd('?', '.', '!', ':')
            .trim()
        if (text.isEmpty()) return null

        val lower = text.lowercase(Locale.ROOT)
        for (prefix in QUESTION_PREFIXES) {
            if (lower.startsWith(prefix) && text.length > prefix.length + 2) {
                text = text.substring(prefix.length).trim()
                break
            }
        }
        val cleaned = cleanLabel(text)
        if (cleaned.isEmpty()) return null
        return if (cleaned.length <= 54) {
            cleaned
        } else {
            val cut = cleaned.take(54)
            val spaceIdx = cut.lastIndexOf(' ')
            (if (spaceIdx > 24) cut.substring(0, spaceIdx) else cut).trimEnd(',', ';', '-') + "…"
        }
    }

    private fun buildHeadline(mainTopic: String, subtopics: List<String>): String {
        val cleanMain = cleanLabel(mainTopic)
        if (subtopics.isEmpty() || cleanMain.length >= 34) return cleanMain
        val firstSub = subtopics.first()
        val combined = "$cleanMain · $firstSub"
        return if (combined.length <= 54) combined else cleanMain
    }

    private fun cleanLabel(raw: String): String {
        val stripped = raw
            .replace(CITATION_REGEX, "")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace(MULTISPACE_REGEX, " ")
            .trim()
            .trimEnd(':', ';', '.', ',', '-', '–', '—')
            .trim()
        if (stripped.isEmpty()) return ""
        return stripped.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
    }

    private val META_CONVERSATIONAL_PATTERNS = listOf(
        Regex("""^(?:can|could|may|do|will|should)\s+i\b""", RegexOption.IGNORE_CASE),
        Regex("""^(?:continue|keep going|go on|more|yes|no|ok|okay|thanks|thank you|cool|nice|great|test|testing|hello|hi|hey)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:this chat|the chat|this conversation|continue this)\b""", RegexOption.IGNORE_CASE),
    )

    internal fun isMetaConversational(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 3) return true
        return META_CONVERSATIONAL_PATTERNS.any { it.containsMatchIn(trimmed) }
    }

    private fun isGenericLabel(label: String): Boolean {
        val normalized = label.trim().lowercase(Locale.ROOT)
        return normalized in GENERIC_HEADINGS || normalized.length < 3 || isMetaConversational(normalized)
    }
}
