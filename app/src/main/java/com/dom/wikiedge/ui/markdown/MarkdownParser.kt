package com.dom.wikiedge.ui.markdown

/**
 * Pure-JVM offline Markdown parser designed for streaming LLM chat responses.
 *
 * Supports:
 * - ATX headings (`#` .. `######`)
 * - Fenced code blocks (` ```lang ... ``` `, resilient to unclosed fences mid-stream)
 * - Unordered bullet lists (`- `, `* `, `+ `) and ordered numbered lists (`1. `, `1) `)
 * - Block quotes (`> `) and horizontal rules (`---`, `***`, `___`)
 * - Inline **bold**, *italic*, ***bold italic***, `` `inline code` ``
 * - Offline RAG citations such as `[WikiMed: Hypothermia]` and `[Wikipedia: Water purification]`
 */
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val spans: List<InlineSpan>) : MarkdownBlock
    data class CodeBlock(
        val language: String?,
        val code: String,
        val isClosed: Boolean = true,
    ) : MarkdownBlock
    data class BulletItem(val indent: Int, val spans: List<InlineSpan>) : MarkdownBlock
    data class NumberedItem(val number: String, val indent: Int, val spans: List<InlineSpan>) : MarkdownBlock
    data class BlockQuote(val spans: List<InlineSpan>) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
    data class Paragraph(val spans: List<InlineSpan>) : MarkdownBlock
}

sealed interface InlineSpan {
    data class Plain(val text: String) : InlineSpan
    data class Bold(val children: List<InlineSpan>) : InlineSpan
    data class Italic(val children: List<InlineSpan>) : InlineSpan
    data class BoldItalic(val children: List<InlineSpan>) : InlineSpan
    data class InlineCode(val code: String) : InlineSpan
    data class Citation(
        val source: String,
        val title: String,
        val raw: String,
    ) : InlineSpan
}

object MarkdownParser {

    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.+?)\s*#*$""")
    private val HORIZONTAL_RULE_REGEX = Regex("""^\s*(?:---+|\*\*\*+|___+)\s*$""")
    private val BULLET_REGEX = Regex("""^(\s*)[-*+]\s+(.*)$""")
    private val NUMBERED_REGEX = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
    private val BLOCKQUOTE_REGEX = Regex("""^\s*>\s?(.*)$""")
    private val FENCE_OPEN_REGEX = Regex("""^\s*```([A-Za-z0-9_.#+-]*)\s*$""")
    private val FENCE_CLOSE_REGEX = Regex("""^\s*```\s*$""")
    private val CITATION_CONTENT_REGEX = Regex("""^([A-Za-z][A-Za-z0-9 _.-]{1,31}):\s+(.+)$""")
    private val NON_CITATION_PREFIXES = setOf(
        "http", "https", "mailto", "tel", "file", "content",
        "note", "warning", "caution", "tip", "important", "example", "todo", "fixme",
        "step", "step 1", "step 2", "step 3", "step 4", "step 5",
        "dosage", "dose", "update", "edit", "disclaimer", "summary", "sources", "source",
    )

    fun parse(markdown: String): List<MarkdownBlock> {
        if (markdown.isEmpty()) return emptyList()

        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = ArrayList<MarkdownBlock>()
        val paragraphLines = ArrayList<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                val joined = paragraphLines.joinToString("\n")
                blocks.add(MarkdownBlock.Paragraph(parseInline(joined)))
                paragraphLines.clear()
            }
        }

        var index = 0
        while (index < lines.size) {
            val line = lines[index]

            // 1. Fenced code block
            val fenceOpen = FENCE_OPEN_REGEX.matchEntire(line)
            if (fenceOpen != null) {
                flushParagraph()
                val lang = fenceOpen.groupValues[1].trim().ifEmpty { null }
                val codeLines = ArrayList<String>()
                var closed = false
                index++
                while (index < lines.size) {
                    if (FENCE_CLOSE_REGEX.matches(lines[index])) {
                        closed = true
                        index++
                        break
                    }
                    codeLines.add(lines[index])
                    index++
                }
                blocks.add(
                    MarkdownBlock.CodeBlock(
                        language = lang,
                        code = codeLines.joinToString("\n"),
                        isClosed = closed,
                    )
                )
                continue
            }

            // 2. Blank line separates paragraphs
            if (line.isBlank()) {
                flushParagraph()
                index++
                continue
            }

            // 3. Heading
            val headingMatch = HEADING_REGEX.matchEntire(line.trim())
            if (headingMatch != null) {
                flushParagraph()
                val level = headingMatch.groupValues[1].length
                val content = headingMatch.groupValues[2].trim()
                blocks.add(MarkdownBlock.Heading(level = level, spans = parseInline(content)))
                index++
                continue
            }

            // 4. Horizontal rule (check before bullet list so `---` / `***` aren't misread)
            if (HORIZONTAL_RULE_REGEX.matches(line)) {
                flushParagraph()
                blocks.add(MarkdownBlock.HorizontalRule)
                index++
                continue
            }

            // 5. Block quote (coalesce consecutive > lines)
            val quoteMatch = BLOCKQUOTE_REGEX.matchEntire(line)
            if (quoteMatch != null) {
                flushParagraph()
                val quoteLines = ArrayList<String>()
                quoteLines.add(quoteMatch.groupValues[1])
                index++
                while (index < lines.size) {
                    val nextQuote = BLOCKQUOTE_REGEX.matchEntire(lines[index]) ?: break
                    quoteLines.add(nextQuote.groupValues[1])
                    index++
                }
                blocks.add(MarkdownBlock.BlockQuote(parseInline(quoteLines.joinToString("\n"))))
                continue
            }

            // 6. Bullet item
            val bulletMatch = BULLET_REGEX.matchEntire(line)
            if (bulletMatch != null) {
                flushParagraph()
                val indent = bulletMatch.groupValues[1].length / 2
                val content = bulletMatch.groupValues[2]
                blocks.add(MarkdownBlock.BulletItem(indent = indent, spans = parseInline(content)))
                index++
                continue
            }

            // 7. Numbered list item
            val numberedMatch = NUMBERED_REGEX.matchEntire(line)
            if (numberedMatch != null) {
                flushParagraph()
                val indent = numberedMatch.groupValues[1].length / 2
                val number = numberedMatch.groupValues[2]
                val content = numberedMatch.groupValues[3]
                blocks.add(
                    MarkdownBlock.NumberedItem(
                        number = number,
                        indent = indent,
                        spans = parseInline(content),
                    )
                )
                index++
                continue
            }

            // 8. Normal paragraph text line
            paragraphLines.add(line)
            index++
        }

        flushParagraph()
        return blocks
    }

    /**
     * Suppresses repetitive inline `[Source: Title]` chips while preserving every distinct source:
     * - Within a single paragraph/block, each `(source, title)` appears at most once.
     * - Across consecutive bullet/numbered list items, each `(source, title)` appears at most once.
     * - Across consecutive paragraphs citing the exact same single source without switching,
     *   consecutive duplicates are suppressed (resetting on any heading or new source).
     *
     * Keeps the first occurrence in each span/group so live token streaming never flickers.
     */
    fun deduplicateBlockCitations(blocks: List<MarkdownBlock>): List<MarkdownBlock> {
        if (blocks.isEmpty()) return blocks
        var lastSingleCitationKey: String? = null
        val seenInListRun = HashSet<String>()
        var inListRun = false

        return blocks.map { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    inListRun = false
                    seenInListRun.clear()
                    lastSingleCitationKey = null
                    block
                }
                is MarkdownBlock.BulletItem -> {
                    if (!inListRun) {
                        inListRun = true
                        seenInListRun.clear()
                        lastSingleCitationKey?.let { seenInListRun.add(it) }
                    }
                    val (cleaned, lastKey) = deduplicateSpans(
                        spans = block.spans,
                        seenInScope = seenInListRun,
                        lastKey = lastSingleCitationKey,
                    )
                    if (lastKey != null) lastSingleCitationKey = lastKey
                    block.copy(spans = cleaned)
                }
                is MarkdownBlock.NumberedItem -> {
                    if (!inListRun) {
                        inListRun = true
                        seenInListRun.clear()
                        lastSingleCitationKey?.let { seenInListRun.add(it) }
                    }
                    val (cleaned, lastKey) = deduplicateSpans(
                        spans = block.spans,
                        seenInScope = seenInListRun,
                        lastKey = lastSingleCitationKey,
                    )
                    if (lastKey != null) lastSingleCitationKey = lastKey
                    block.copy(spans = cleaned)
                }
                is MarkdownBlock.Paragraph -> {
                    inListRun = false
                    seenInListRun.clear()
                    val seenInPara = HashSet<String>()
                    val (cleaned, lastKey) = deduplicateSpans(
                        spans = block.spans,
                        seenInScope = seenInPara,
                        lastKey = lastSingleCitationKey,
                    )
                    if (lastKey != null) lastSingleCitationKey = lastKey
                    block.copy(spans = cleaned)
                }
                is MarkdownBlock.BlockQuote -> {
                    inListRun = false
                    seenInListRun.clear()
                    val seenInQuote = HashSet<String>()
                    val (cleaned, lastKey) = deduplicateSpans(
                        spans = block.spans,
                        seenInScope = seenInQuote,
                        lastKey = lastSingleCitationKey,
                    )
                    if (lastKey != null) lastSingleCitationKey = lastKey
                    block.copy(spans = cleaned)
                }
                is MarkdownBlock.CodeBlock,
                MarkdownBlock.HorizontalRule -> {
                    inListRun = false
                    seenInListRun.clear()
                    block
                }
            }
        }
    }

    private fun deduplicateSpans(
        spans: List<InlineSpan>,
        seenInScope: MutableSet<String>,
        lastKey: String?,
    ): Pair<List<InlineSpan>, String?> {
        var currentLast = lastKey
        val filtered = ArrayList<InlineSpan>(spans.size)
        var droppedPrev = false

        for (span in spans) {
            when (span) {
                is InlineSpan.Citation -> {
                    val key = normalizeCitationKey(span.source, span.title)
                    if (key == currentLast || key in seenInScope) {
                        droppedPrev = true
                    } else {
                        seenInScope.add(key)
                        currentLast = key
                        droppedPrev = false
                        filtered.add(span)
                    }
                }
                is InlineSpan.Bold -> {
                    val (children, nextLast) = deduplicateSpans(span.children, seenInScope, currentLast)
                    currentLast = nextLast
                    if (children.isNotEmpty()) {
                        filtered.add(span.copy(children = children))
                        droppedPrev = false
                    }
                }
                is InlineSpan.Italic -> {
                    val (children, nextLast) = deduplicateSpans(span.children, seenInScope, currentLast)
                    currentLast = nextLast
                    if (children.isNotEmpty()) {
                        filtered.add(span.copy(children = children))
                        droppedPrev = false
                    }
                }
                is InlineSpan.BoldItalic -> {
                    val (children, nextLast) = deduplicateSpans(span.children, seenInScope, currentLast)
                    currentLast = nextLast
                    if (children.isNotEmpty()) {
                        filtered.add(span.copy(children = children))
                        droppedPrev = false
                    }
                }
                is InlineSpan.Plain -> {
                    var text = span.text
                    if (droppedPrev) {
                        // Clean up orphan space before punctuation when a citation chip was removed.
                        val prev = filtered.lastOrNull() as? InlineSpan.Plain
                        val trimmedLead = text.trimStart(' ')
                        val startsWithPunct = trimmedLead.isNotEmpty() && trimmedLead[0] in ".,;:!?)"
                        if (prev != null && startsWithPunct) {
                            filtered[filtered.lastIndex] = InlineSpan.Plain(prev.text.trimEnd(' '))
                            text = trimmedLead
                        } else if (prev != null && prev.text.endsWith(' ') && text.startsWith(' ')) {
                            text = trimmedLead
                        }
                        droppedPrev = false
                    }
                    if (text.isNotEmpty()) {
                        filtered.add(InlineSpan.Plain(text))
                    }
                }
                is InlineSpan.InlineCode -> {
                    droppedPrev = false
                    filtered.add(span)
                }
            }
        }

        // If a dropped citation was at the very end of the block, trim any stray trailing space.
        if (droppedPrev) {
            val prev = filtered.lastOrNull() as? InlineSpan.Plain
            if (prev != null) {
                val trimmed = prev.text.trimEnd(' ')
                if (trimmed.isEmpty()) {
                    filtered.removeAt(filtered.lastIndex)
                } else {
                    filtered[filtered.lastIndex] = InlineSpan.Plain(trimmed)
                }
            }
        }
        return filtered to currentLast
    }

    fun parseInline(text: String): List<InlineSpan> {
        if (text.isEmpty()) return emptyList()

        val result = ArrayList<InlineSpan>()
        val plain = StringBuilder()

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                result.add(InlineSpan.Plain(plain.toString()))
                plain.clear()
            }
        }

        var i = 0
        val len = text.length
        while (i < len) {
            val ch = text[i]

            // 1. Inline code: `code`
            if (ch == '`') {
                val close = text.indexOf('`', startIndex = i + 1)
                if (close > i + 1 && !text.substring(i + 1, close).contains('\n')) {
                    flushPlain()
                    result.add(InlineSpan.InlineCode(text.substring(i + 1, close)))
                    i = close + 1
                    continue
                }
            }

            // 2. Citations: [WikiMed: Hypothermia] or [Wikipedia: Water purification]
            //    Skip markdown links `[label](url)` and generic callout brackets like `[Warning: ...]`.
            if (ch == '[') {
                val close = findCitationClose(text, i)
                val isMarkdownLink = close > i + 1 && close + 1 < len && text[close + 1] == '('
                if (close > i + 1 && !isMarkdownLink) {
                    val inside = text.substring(i + 1, close).trim()
                    val match = CITATION_CONTENT_REGEX.matchEntire(inside)
                    if (match != null) {
                        val source = match.groupValues[1].trim()
                        val title = match.groupValues[2].trim()
                        val lowerSource = source.lowercase()
                        if (title.isNotEmpty() && lowerSource !in NON_CITATION_PREFIXES) {
                            flushPlain()
                            result.add(
                                InlineSpan.Citation(
                                    source = source,
                                    title = title,
                                    raw = text.substring(i, close + 1),
                                )
                            )
                            i = close + 1
                            continue
                        }
                    }
                }
            }

            // 3. Bold + Italic: ***text***
            if (text.startsWith("***", i)) {
                val close = findClosingMarker(text, "***", i + 3, requireWordBoundary = false)
                if (close > i + 3) {
                    flushPlain()
                    result.add(InlineSpan.BoldItalic(parseInline(text.substring(i + 3, close))))
                    i = close + 3
                    continue
                }
            }

            // 4. Bold: **text** or __text__
            if (text.startsWith("**", i)) {
                val close = findClosingMarker(text, "**", i + 2, requireWordBoundary = false)
                if (close > i + 2) {
                    flushPlain()
                    result.add(InlineSpan.Bold(parseInline(text.substring(i + 2, close))))
                    i = close + 2
                    continue
                }
            }
            if (text.startsWith("__", i) && isWordBoundaryBefore(text, i)) {
                val close = findClosingMarker(text, "__", i + 2, requireWordBoundary = true)
                if (close > i + 2) {
                    flushPlain()
                    result.add(InlineSpan.Bold(parseInline(text.substring(i + 2, close))))
                    i = close + 2
                    continue
                }
            }

            // 5. Italic: *text* or _text_ (protecting snake_case identifiers like search_wiki)
            if (ch == '*' && !text.startsWith("**", i)) {
                val close = findClosingSingleEmphasis(text, '*', i + 1, requireWordBoundary = false)
                if (close > i + 1) {
                    flushPlain()
                    result.add(InlineSpan.Italic(parseInline(text.substring(i + 1, close))))
                    i = close + 1
                    continue
                }
            }
            if (ch == '_' && !text.startsWith("__", i) && isWordBoundaryBefore(text, i)) {
                val close = findClosingSingleEmphasis(text, '_', i + 1, requireWordBoundary = true)
                if (close > i + 1) {
                    flushPlain()
                    result.add(InlineSpan.Italic(parseInline(text.substring(i + 1, close))))
                    i = close + 1
                    continue
                }
            }

            plain.append(ch)
            i++
        }

        flushPlain()
        return mergeAdjacentPlain(result)
    }

    /**
     * Convenience helper that extracts all unique citations from a markdown message.
     */
    fun extractCitations(markdown: String): List<InlineSpan.Citation> {
        val citations = LinkedHashMap<String, InlineSpan.Citation>()
        fun collect(spans: List<InlineSpan>) {
            for (span in spans) {
                when (span) {
                    is InlineSpan.Citation -> {
                        val key = "${span.source.lowercase()}|${span.title.lowercase()}"
                        citations.putIfAbsent(key, span)
                    }
                    is InlineSpan.Bold -> collect(span.children)
                    is InlineSpan.Italic -> collect(span.children)
                    is InlineSpan.BoldItalic -> collect(span.children)
                    is InlineSpan.Plain, is InlineSpan.InlineCode -> Unit
                }
            }
        }
        for (block in parse(markdown)) {
            when (block) {
                is MarkdownBlock.Heading -> collect(block.spans)
                is MarkdownBlock.BulletItem -> collect(block.spans)
                is MarkdownBlock.NumberedItem -> collect(block.spans)
                is MarkdownBlock.BlockQuote -> collect(block.spans)
                is MarkdownBlock.Paragraph -> collect(block.spans)
                is MarkdownBlock.CodeBlock, MarkdownBlock.HorizontalRule -> Unit
            }
        }
        return citations.values.toList()
    }

    private fun findCitationClose(text: String, openIndex: Int): Int {
        var j = openIndex + 1
        while (j < text.length) {
            val c = text[j]
            if (c == '\n' || c == '[') return -1
            if (c == ']') return j
            j++
        }
        return -1
    }

    private fun findClosingMarker(
        text: String,
        marker: String,
        startFrom: Int,
        requireWordBoundary: Boolean,
    ): Int {
        if (startFrom >= text.length || text[startFrom].isWhitespace()) return -1
        var idx = text.indexOf(marker, startIndex = startFrom)
        while (idx >= 0) {
            val prevChar = text[idx - 1]
            val afterIdx = idx + marker.length
            val boundaryOk = !requireWordBoundary || isWordBoundaryAfter(text, afterIdx)
            if (!prevChar.isWhitespace() && boundaryOk) {
                return idx
            }
            idx = text.indexOf(marker, startIndex = idx + 1)
        }
        return -1
    }

    private fun findClosingSingleEmphasis(
        text: String,
        markerChar: Char,
        startFrom: Int,
        requireWordBoundary: Boolean,
    ): Int {
        if (startFrom >= text.length || text[startFrom].isWhitespace()) return -1
        var j = startFrom
        while (j < text.length) {
            val c = text[j]
            if (c == '\n') return -1
            if (c == markerChar) {
                // Skip double markers like ** or __ inside single emphasis.
                if (j + 1 < text.length && text[j + 1] == markerChar) {
                    j += 2
                    continue
                }
                val prevChar = text[j - 1]
                val boundaryOk = !requireWordBoundary || isWordBoundaryAfter(text, j + 1)
                if (!prevChar.isWhitespace() && boundaryOk) {
                    return j
                }
            }
            j++
        }
        return -1
    }

    private fun isWordBoundaryBefore(text: String, index: Int): Boolean {
        if (index <= 0) return true
        val prev = text[index - 1]
        return !prev.isLetterOrDigit() && prev != '_'
    }

    private fun isWordBoundaryAfter(text: String, nextIndex: Int): Boolean {
        if (nextIndex >= text.length) return true
        val next = text[nextIndex]
        return !next.isLetterOrDigit() && next != '_'
    }

    private fun mergeAdjacentPlain(spans: List<InlineSpan>): List<InlineSpan> {
        if (spans.size <= 1) return spans
        val merged = ArrayList<InlineSpan>(spans.size)
        for (span in spans) {
            val last = merged.lastOrNull()
            if (span is InlineSpan.Plain && last is InlineSpan.Plain) {
                merged[merged.lastIndex] = InlineSpan.Plain(last.text + span.text)
            } else {
                merged.add(span)
            }
        }
        return merged
    }
}
