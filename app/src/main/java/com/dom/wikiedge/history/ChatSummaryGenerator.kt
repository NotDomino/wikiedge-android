package com.dom.wikiedge.history

import com.dom.wikiedge.ui.chat.ChatMessage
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
    private val PAREN_DISAMBIG_REGEX = Regex("""\s*\([^)]*\)\s*$""")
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
        "what is an ",
        "what is ",
        "what are the ",
        "what are ",
        "what causes ",
        "what makes ",
        "what happens when ",
        "what happens if ",
        "what does ",
        "can you explain ",
        "can you tell me about ",
        "can you tell me ",
        "tell me about ",
        "explain ",
        "describe ",
        "define ",
        "why does ",
        "why do ",
        "why is ",
        "why are ",
        "why can ",
        "why would ",
        "when should i ",
        "when do you ",
        "when is ",
        "where can i ",
        "where is ",
        "who is ",
        "who was ",
        "give me ",
        "list ",
        "please ",
    )

    private val LEADING_FILLER_WORDS = setOf(
        "a", "an", "the", "my", "your", "our", "their", "this", "that", "these", "those",
        "some", "any", "really", "actually", "basically", "generally", "severely", "very",
    )

    private val CLAUSE_BREAK_WORDS = setOf(
        "get", "gets", "got", "become", "becomes", "became",
        "snap", "snaps", "make", "makes", "made",
        "work", "works", "happen", "happens",
        "trigger", "triggers", "cause", "causes",
        "while", "when", "where", "because", "although", "though", "if", "unless",
        "that", "which", "who", "whose", "whom",
        "in", "on", "at", "for", "with", "without", "to", "from", "into", "onto",
        "about", "over", "under", "during", "after", "before", "between", "through",
        "too", "so", "than", "as", "is", "are", "was", "were", "can", "could", "would", "should",
    )

    private val TRAILING_STOP_WORDS = setOf(
        "a", "an", "the", "of", "in", "on", "at", "to", "for", "with", "by", "and", "or", "but", "vs", "versus",
    )

    private val SMALL_TITLE_WORDS = setOf(
        "of", "and", "or", "the", "in", "on", "to", "for", "a", "an",
    )

    private val TIME_FORMAT = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val WEEKDAY_FORMAT = DateTimeFormatter.ofPattern("EEE", Locale.US)
    private val SHORT_DATE_FORMAT = DateTimeFormatter.ofPattern("MMM d", Locale.US)
    private val SHORT_DATE_YEAR_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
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

    /**
     * Bucket-aware compact timestamp for slim History list rows so date bucket headers
     * ("Today", "Yesterday", "This Week", "Earlier") are never duplicated inside rows.
     */
    fun formatCompactTimestamp(
        timestampMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val zoned = Instant.ofEpochMilli(timestampMs).atZone(zoneId)
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val date: LocalDate = zoned.toLocalDate()
        return when {
            date == today || date == today.minusDays(1) -> zoned.format(TIME_FORMAT)
            !date.isBefore(today.minusDays(7)) -> zoned.format(WEEKDAY_FORMAT)
            date.year == today.year -> zoned.format(SHORT_DATE_FORMAT)
            else -> zoned.format(SHORT_DATE_YEAR_FORMAT)
        }
    }

    /**
     * Concise, single-line secondary preview for slim History rows with zero repeated dates
     * and zero boilerplate prose.
     */
    fun formatCompactPreview(
        session: ChatSessionRecord,
        folderName: String? = null,
    ): String {
        val parts = mutableListOf<String>()
        folderName?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }

        val detail = when {
            session.summary.subtopics.isNotEmpty() -> {
                session.summary.subtopics
                    .take(2)
                    .joinToString(", ") { it.trim() }
            }
            else -> {
                val firstQ = session.userQuestions.firstOrNull()?.replace(MULTISPACE_REGEX, " ")?.trim()
                val title = formatSessionRowTitle(session)
                if (!firstQ.isNullOrBlank() && !firstQ.equals(title, ignoreCase = true)) {
                    firstQ
                } else {
                    null
                }
            }
        }
        detail?.takeIf { it.isNotBlank() }?.let { parts.add(it) }

        val srcCount = session.summary.sourcesUsed.size
        if (srcCount > 0) {
            parts.add("$srcCount source${if (srcCount == 1) "" else "s"}")
        } else if (parts.isEmpty() && session.summary.turnCount > 0) {
            val turns = session.summary.turnCount
            parts.add("$turns message${if (turns == 1) "" else "s"}")
        }

        return parts.joinToString(" · ")
    }

    /**
     * Concise, single-line secondary preview for stacked History topic rows.
     */
    fun formatStackCompactPreview(
        stack: HistoryTopicStack,
        folderName: String? = null,
    ): String {
        val parts = mutableListOf<String>()
        folderName?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }

        val subtopics = stack.combinedSubtopics
        if (subtopics.isNotEmpty()) {
            parts.add(subtopics.take(2).joinToString(", "))
        } else {
            parts.add("${stack.sessions.size} conversations")
        }

        val srcCount = stack.combinedSources.size
        if (srcCount > 0) {
            parts.add("$srcCount source${if (srcCount == 1) "" else "s"}")
        }
        return parts.joinToString(" · ")
    }

    /**
     * Clean, concise title for a History row: respects any explicit user custom title,
     * otherwise condenses the primary topic into a crisp 1–3 word subject label.
     */
    fun formatSessionRowTitle(session: ChatSessionRecord): String {
        session.customTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return condenseToShortTitle(session.summary.mainTopic) ?: session.displayHeadline
    }

    /**
     * Derives a punchy 1–3 word subject title for the Chat top bar from the live messages
     * (returns `null` on a blank chat so the top bar shows "WikiEdge").
     *
     * Priority: explicit [customTitle] → grounded wiki article title from tool reads/citations
     * → condensed first user prompt.
     */
    fun extractShortTitleFromChat(
        messages: List<ChatMessage>,
        customTitle: String? = null,
    ): String? {
        if (messages.none { it.role == MessageRole.USER && it.text.isNotBlank() }) return null
        return extractShortTitle(
            messages = messages.map { SavedChatMessage.fromChatMessage(it) },
            customTitle = customTitle,
        )
    }

    fun extractShortTitle(
        messages: List<SavedChatMessage>,
        customTitle: String? = null,
    ): String? {
        customTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }

        val firstUserPrompt = messages
            .firstOrNull { it.role == MessageRole.USER && it.text.isNotBlank() }
            ?.text
            ?.trim()
            ?: return null

        // Prefer a grounded article title when the assistant has inspected or cited one.
        val groundedArticle = findPrimaryArticleTitle(messages)
        if (groundedArticle != null) {
            condenseToShortTitle(groundedArticle)?.let { return it }
        }

        return condenseToShortTitle(firstUserPrompt) ?: "New Chat"
    }

    private fun findPrimaryArticleTitle(messages: List<SavedChatMessage>): String? {
        for (msg in messages) {
            if (msg.role != MessageRole.ASSISTANT || msg.isError) continue
            for (event in msg.toolEvents) {
                val isArticleReadTool = event.toolName == "get_article_outline" ||
                    event.toolName == "read_article_section"
                if (isArticleReadTool && !event.isError) {
                    event.sources.firstOrNull()?.let { src ->
                        val title = src.substringAfter(':', "").trim()
                        if (title.isNotEmpty()) return title
                    }
                    event.arguments["article_title"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        return it
                    }
                }
            }
            CITATION_REGEX.find(msg.text)?.let { match ->
                val title = match.groupValues[2].trim()
                if (title.isNotEmpty()) return title
            }
        }
        return null
    }

    /**
     * Condenses a raw article title or user prompt into a clean 1–3 word Title-Cased subject label.
     */
    internal fun condenseToShortTitle(raw: String): String? {
        var text = raw
            .replace(CITATION_REGEX, "")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace(PAREN_DISAMBIG_REGEX, "")
            .replace(MULTISPACE_REGEX, " ")
            .trim()
            .trimEnd('?', '.', '!', ':', ';', ',', '-', '–', '—')
            .trim()
        if (text.isEmpty()) return null

        val lower = text.lowercase(Locale.ROOT)
        for (prefix in QUESTION_PREFIXES) {
            if (lower.startsWith(prefix) && text.length > prefix.length + 1) {
                text = text.substring(prefix.length).trim()
                break
            }
        }

        // Split on clause punctuation first (keep the main clause).
        text = text.substringBefore('?')
            .substringBefore(';')
            .substringBefore(" — ")
            .substringBefore(" - ")
            .trim()

        val rawTokens = text
            .split(MULTISPACE_REGEX)
            .map { tok -> tok.trim(',', '.', '?', '!', ':', ';', '"', '\'', '(', ')', '[', ']') }
            .filter { it.isNotEmpty() }
        if (rawTokens.isEmpty()) return null

        // Strip leading articles/fillers.
        var startIdx = 0
        while (startIdx < rawTokens.size - 1 && rawTokens[startIdx].lowercase(Locale.ROOT) in LEADING_FILLER_WORDS) {
            startIdx++
        }

        val collected = mutableListOf<String>()
        for (i in startIdx until rawTokens.size) {
            val token = rawTokens[i]
            val tokenLower = token.lowercase(Locale.ROOT)
            if (collected.isNotEmpty() && tokenLower in CLAUSE_BREAK_WORDS) {
                break
            }
            if (collected.isNotEmpty() && tokenLower in LEADING_FILLER_WORDS) {
                continue
            }
            collected.add(token)
            if (collected.size >= 4) break
        }

        val chosen = if (collected.size > 3) {
            // If a 4-word noun phrase starts with a soft modifier (e.g. "ancient Roman marine concrete"),
            // drop the leading modifier to land on the tightest 3-word core.
            if (collected.first().lowercase(Locale.ROOT) in setOf("ancient", "modern", "basic", "simple", "common", "severe", "mild", "quick")) {
                collected.drop(1).take(3).toMutableList()
            } else {
                collected.take(3).toMutableList()
            }
        } else {
            collected.toMutableList()
        }

        while (chosen.size > 1 && chosen.last().lowercase(Locale.ROOT) in TRAILING_STOP_WORDS) {
            chosen.removeAt(chosen.lastIndex)
        }
        if (chosen.isEmpty()) return null

        return chosen.mapIndexed { idx, word -> formatTitleWord(word, isFirst = idx == 0) }
            .joinToString(" ")
    }

    private fun formatTitleWord(word: String, isFirst: Boolean): String {
        val lettersOnly = word.filter { it.isLetter() }
        // Preserve acronyms like DNA, CPR, UV, SODIS, NPU.
        if (lettersOnly.length in 2..6 && lettersOnly.all { it.isUpperCase() }) {
            return word
        }
        val lower = word.lowercase(Locale.ROOT)
        if (!isFirst && lower in SMALL_TITLE_WORDS) {
            return lower
        }
        return word.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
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
