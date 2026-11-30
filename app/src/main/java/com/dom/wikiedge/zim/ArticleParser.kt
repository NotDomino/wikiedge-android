package com.dom.wikiedge.zim

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeTraversor

/**
 * A section heading discovered in an article.
 */
data class ArticleHeading(
    val level: Int,
    val text: String,
)

/**
 * Parsed outline of a wiki article: cleaned intro paragraph and H2/H3 headings.
 */
data class ArticleOutline(
    val intro: String,
    val headings: List<String>,
    val structuredHeadings: List<ArticleHeading> = emptyList(),
)

/**
 * Extracted and cleaned plain text of a single article section.
 */
data class ArticleSection(
    val heading: String,
    val content: String,
    val truncated: Boolean,
)

/**
 * Pure-JVM HTML parser backed by Jsoup for Kiwix Wikipedia / WikiMed articles.
 *
 * Handles standard MediaWiki HTML (`<h2>`/`<h3>`), MediaWiki 2024+ `<div class="mw-heading">`,
 * Kiwix mobile `<details>`/`<summary>`, and Parsoid/PCS `<section>` wrappers.
 */
object ArticleParser {

    const val MAX_INTRO_CHARS: Int = 600
    const val MAX_SECTION_CHARS: Int = 2500
    const val TRUNCATION_MARKER: String = "…[truncated]"

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val MULTI_NEWLINE_REGEX = Regex("\\n{3,}")
    private val EDIT_TEXT_REGEX = Regex("^\\[?\\s*edit\\s*]?$", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]+")
    private val DETAILS_LEVEL_CLASS_REGEX = Regex("details-level-(\\d+)")
    private val HIDDEN_STYLE_REGEX = Regex(
        "(?i)(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden|font-size\\s*:\\s*0(?:px|em|rem|pt|%)?(?:\\s|;|$)|opacity\\s*:\\s*0(?:\\.0+)?(?:\\s|;|$))",
    )
    private val STOP_WORDS = setOf("and", "of", "the", "in", "on", "to", "for", "a", "an", "or", "with")
    private val INTRO_ALIASES = setOf("intro", "introduction", "lead", "overview")

    private val NOISE_TABLE_CLASSES = listOf(
        "infobox",
        "navbox",
        "vertical-navbox",
        "sidebar",
        "metadata",
        "ambox",
        "tmbox",
        "ombox",
        "cmbox",
        "fmbox",
        "mbox-small",
        "sistersitebox",
        "noprint",
    )

    private const val NOISE_SELECTORS =
        "script, style, noscript, template, iframe, object, embed, svg, img, picture, video, audio, " +
            "source, canvas, map, figure, figcaption, link, meta, button, [hidden], [aria-hidden=true], " +
            ".infobox, .navbox, .vertical-navbox, .sidebar, .sistersitebox, " +
            ".mw-editsection, .mw-editsection-bracket, .edit-page, .pcs-edit-section-link-container, " +
            "a[href*=action=edit], a[href*=veaction=edit], " +
            "sup.reference, sup.mw-ref, .reference, .reflist, .mw-references-wrap, ol.references, ol.mw-references, " +
            ".noprint, .shortdescription, .mw-empty-elt, .thumb, .gallery, " +
            ".toc, #toc, .portal, .hatnote, .mw-indicators, .catlinks, #catlinks, .mw-jump-link, .zim-footer"

    private val BLOCK_CONTAINER_TAGS = setOf(
        "p", "li", "ul", "ol", "table", "blockquote", "pre",
        "h1", "h2", "h3", "h4", "h5", "h6", "details", "summary", "section", "dl", "dt", "dd",
    )

    private const val BLOCK_DESCENDANT_SELECTOR =
        "p, li, ul, ol, table, blockquote, pre, h1, h2, h3, h4, h5, h6, details, summary, section, dl, dt, dd"

    private data class HeadingNode(
        val element: Element,
        val boundaryElement: Element,
        val level: Int,
        val text: String,
        val ownerDetails: Element?,
    )

    /**
     * Extracts the cleaned intro paragraph (capped at ~[maxIntroChars] chars)
     * and the ordered list of H2/H3 section headings.
     */
    fun extractOutline(
        html: String,
        maxIntroChars: Int = MAX_INTRO_CHARS,
    ): ArticleOutline {
        val doc = parseAndClean(html)
        val body = doc.body()
        val headings = collectHeadings(body)
        val intro = extractIntroFromCleanBody(body, headings, maxIntroChars)
        val structured = headings.map { ArticleHeading(level = it.level, text = it.text) }
        return ArticleOutline(
            intro = intro,
            headings = structured.map { it.text },
            structuredHeadings = structured,
        )
    }

    /**
     * Extracts cleaned plain text for the section matching [sectionHeading]
     * (case-insensitive, fuzzy contains match), hard-capped at [maxChars] characters
     * with [TRUNCATION_MARKER] kept within the cap.
     *
     * Returns `null` if no matching section heading exists.
     */
    fun extractSection(
        html: String,
        sectionHeading: String,
        maxChars: Int = MAX_SECTION_CHARS,
    ): ArticleSection? {
        val requested = sectionHeading.trim()
        if (requested.isEmpty()) return null

        val doc = parseAndClean(html)
        val body = doc.body()
        val headings = collectHeadings(body)
        val target = findMatchingHeading(headings, requested)

        if (target == null) {
            if (requested.lowercase() in INTRO_ALIASES) {
                val leadRaw = extractAllLeadParagraphsFromCleanBody(body, headings)
                if (leadRaw.isNotBlank()) {
                    val (content, truncated) = truncateWithMarker(leadRaw, maxChars)
                    return ArticleSection(
                        heading = "Introduction",
                        content = content,
                        truncated = truncated,
                    )
                }
            }
            return null
        }

        val rawText = extractSectionText(body, headings, target)
        val (content, truncated) = truncateWithMarker(rawText, maxChars)
        return ArticleSection(
            heading = target.text,
            content = content,
            truncated = truncated,
        )
    }

    /**
     * Extracts all lead paragraphs before the first section heading (essential for intro-only
     * Kiwix `*_mini.zim` archives where symptoms, causes, and treatment live in paragraphs 2..N),
     * capped at [maxChars].
     */
    fun extractFullLead(
        html: String,
        maxChars: Int = MAX_SECTION_CHARS,
    ): Pair<String, Boolean> {
        val doc = parseAndClean(html)
        val body = doc.body()
        val headings = collectHeadings(body)
        val raw = extractAllLeadParagraphsFromCleanBody(body, headings)
        return truncateWithMarker(raw, maxChars)
    }

    /**
     * Returns cleaned plain text of the entire article HTML (dropping scripts, styles,
     * infobox/navbox tables, references, edit links, images).
     */
    fun cleanPlainText(html: String): String {
        val doc = parseAndClean(html)
        return normalizeInlineText(doc.body().text())
    }

    /**
     * Cleans HTML tags and entities out of a search snippet (e.g. Xapian `<b>` highlights).
     */
    fun cleanSnippet(rawSnippet: String): String {
        if (rawSnippet.isBlank()) return ""
        return normalizeInlineText(Jsoup.parseBodyFragment(rawSnippet).text())
    }

    /**
     * Truncates [text] to at most [maxChars] characters, appending [TRUNCATION_MARKER]
     * such that `result.length <= maxChars` is strictly guaranteed.
     */
    fun truncateWithMarker(
        text: String,
        maxChars: Int = MAX_SECTION_CHARS,
    ): Pair<String, Boolean> {
        if (maxChars <= 0) return "" to text.isNotEmpty()
        if (text.length <= maxChars) return text to false
        if (maxChars <= TRUNCATION_MARKER.length) {
            return TRUNCATION_MARKER.take(maxChars) to true
        }
        val limit = maxChars - TRUNCATION_MARKER.length
        var cut = text.substring(0, limit)
        val lastBreak = cut.lastIndexOfAny(charArrayOf(' ', '\n', '\t'))
        if (lastBreak > (limit * 0.8).toInt()) {
            cut = cut.substring(0, lastBreak)
        }
        val trimmed = cut.trimEnd()
        val result = trimmed + TRUNCATION_MARKER
        return result to true
    }

    private fun parseAndClean(html: String): Document {
        val doc = Jsoup.parse(html)
        cleanDocument(doc)
        return doc
    }

    private fun cleanDocument(doc: Document) {
        // Drop tables whose class contains infobox/navbox/sidebar/etc.
        for (table in doc.select("table")) {
            val classes = table.className().lowercase()
            if (NOISE_TABLE_CLASSES.any { classes.contains(it) }) {
                table.remove()
            }
        }

        // Drop standard non-content / UI / reference / media / hidden elements.
        doc.select(NOISE_SELECTORS).remove()

        // Strip elements hidden via inline CSS (display:none, visibility:hidden, font-size:0, opacity:0)
        // so invisible text inside untrusted ZIM HTML cannot reach the LLM context.
        for (styled in doc.select("[style]")) {
            if (HIDDEN_STYLE_REGEX.containsMatchIn(styled.attr("style"))) {
                styled.remove()
            }
        }

        // Strip residual "[edit]" / "edit" links or spans inside headings.
        for (heading in doc.select("h1, h2, h3, h4, h5, h6, summary")) {
            for (child in heading.select("a, span")) {
                if (EDIT_TEXT_REGEX.matches(child.text().trim())) {
                    child.remove()
                }
            }
        }
    }

    private fun collectHeadings(body: Element): List<HeadingNode> {
        val result = ArrayList<HeadingNode>()
        val seenBoundaries = HashSet<Element>()

        NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
                if (node !is Element) return NodeFilter.FilterResult.CONTINUE
                val tag = node.normalName()

                if (tag == "h2" || tag == "h3") {
                    val level = if (tag == "h2") 2 else 3
                    val text = cleanHeadingText(node.text())
                    if (text.isNotEmpty()) {
                        val enclosingSummary = findDirectEnclosingSummary(node)
                        val boundary = enclosingSummary ?: node
                        if (seenBoundaries.add(boundary)) {
                            val ownerDetails = enclosingSummary?.parent()
                                ?.takeIf { it.normalName() == "details" }
                            result.add(
                                HeadingNode(
                                    element = node,
                                    boundaryElement = boundary,
                                    level = level,
                                    text = text,
                                    ownerDetails = ownerDetails,
                                )
                            )
                        }
                    }
                    return NodeFilter.FilterResult.SKIP_CHILDREN
                }

                if (tag == "summary") {
                    // If <summary> wraps an <h2>/<h3>, let the inner heading be recorded once.
                    val hasInnerHeading = node.selectFirst("h1, h2, h3, h4, h5, h6") != null
                    if (!hasInnerHeading) {
                        val text = cleanHeadingText(node.text())
                        if (text.isNotEmpty() && seenBoundaries.add(node)) {
                            val ownerDetails = node.parent()?.takeIf { it.normalName() == "details" }
                            val level = inferSummaryLevel(ownerDetails)
                            if (level == 2 || level == 3) {
                                result.add(
                                    HeadingNode(
                                        element = node,
                                        boundaryElement = node,
                                        level = level,
                                        text = text,
                                        ownerDetails = ownerDetails,
                                    )
                                )
                            }
                        }
                        return NodeFilter.FilterResult.SKIP_CHILDREN
                    }
                }

                return NodeFilter.FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): NodeFilter.FilterResult {
                return NodeFilter.FilterResult.CONTINUE
            }
        }, body)

        return result
    }

    private fun findDirectEnclosingSummary(heading: Element): Element? {
        var current = heading.parent()
        while (current != null) {
            if (current.normalName() == "summary") return current
            if (current.normalName() == "details" || current.normalName() == "section") return null
            current = current.parent()
        }
        return null
    }

    private fun inferSummaryLevel(details: Element?): Int {
        if (details == null) return 2
        details.attr("data-level").toIntOrNull()?.let { level ->
            if (level in 2..3) return level
        }
        DETAILS_LEVEL_CLASS_REGEX.find(details.className())?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { level ->
            if (level in 2..3) return level
        }
        // Count ancestor <details> elements to infer nesting depth.
        var ancestorDetails = 0
        var parent = details.parent()
        while (parent != null) {
            if (parent.normalName() == "details") {
                ancestorDetails++
            }
            parent = parent.parent()
        }
        return if (ancestorDetails == 0) 2 else 3
    }

    private fun extractIntroFromCleanBody(
        body: Element,
        headings: List<HeadingNode>,
        maxIntroChars: Int,
    ): String {
        val raw = extractRawIntroFromCleanBody(body, headings)
        return truncateWithMarker(raw, maxIntroChars).first
    }

    private fun extractRawIntroFromCleanBody(
        body: Element,
        headings: List<HeadingNode>,
    ): String {
        val firstHeadingBoundary = headings.firstOrNull()?.boundaryElement
        val firstHeadingDetails = headings.firstOrNull()?.ownerDetails
        var foundIntro: String? = null

        NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
                if (foundIntro != null) return NodeFilter.FilterResult.STOP
                if (node !is Element) return NodeFilter.FilterResult.CONTINUE

                if (node === firstHeadingBoundary || (firstHeadingDetails != null && node === firstHeadingDetails)) {
                    return NodeFilter.FilterResult.STOP
                }
                val tag = node.normalName()
                if (tag == "h2") {
                    return NodeFilter.FilterResult.STOP
                }
                if (tag == "p") {
                    val text = normalizeInlineText(node.text())
                    if (text.isNotEmpty()) {
                        foundIntro = text
                        return NodeFilter.FilterResult.STOP
                    }
                    return NodeFilter.FilterResult.SKIP_CHILDREN
                }
                return NodeFilter.FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): NodeFilter.FilterResult {
                return NodeFilter.FilterResult.CONTINUE
            }
        }, body)

        foundIntro?.takeIf { it.isNotBlank() }?.let { return it }

        // Fallback: first non-empty <p> anywhere in the document outside <summary>.
        for (p in body.select("p")) {
            if (p.closest("summary") != null) continue
            val text = normalizeInlineText(p.text())
            if (text.isNotEmpty()) return text
        }
        return ""
    }

    private fun extractAllLeadParagraphsFromCleanBody(
        body: Element,
        headings: List<HeadingNode>,
    ): String {
        val firstHeadingBoundary = headings.firstOrNull()?.boundaryElement
        val firstHeadingDetails = headings.firstOrNull()?.ownerDetails
        val paragraphs = ArrayList<String>()

        NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
                if (node !is Element) return NodeFilter.FilterResult.CONTINUE
                if (node === firstHeadingBoundary || (firstHeadingDetails != null && node === firstHeadingDetails)) {
                    return NodeFilter.FilterResult.STOP
                }
                val tag = node.normalName()
                if (tag == "h2") {
                    return NodeFilter.FilterResult.STOP
                }
                if (tag == "p") {
                    val text = normalizeInlineText(node.text())
                    if (text.isNotEmpty()) {
                        paragraphs.add(text)
                    }
                    return NodeFilter.FilterResult.SKIP_CHILDREN
                }
                return NodeFilter.FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): NodeFilter.FilterResult {
                return NodeFilter.FilterResult.CONTINUE
            }
        }, body)

        if (paragraphs.isNotEmpty()) {
            return paragraphs.joinToString("\n\n")
        }
        return extractRawIntroFromCleanBody(body, headings)
    }

    private fun findMatchingHeading(
        headings: List<HeadingNode>,
        requestedHeading: String,
    ): HeadingNode? {
        if (headings.isEmpty()) return null
        val normQuery = normalizeForMatch(requestedHeading)
        if (normQuery.isEmpty()) return null

        // 1. Exact case-insensitive match.
        headings.firstOrNull { normalizeForMatch(it.text) == normQuery }?.let { return it }

        // 2. Alphanumeric-normalized exact match (ignores punctuation differences).
        val alnumQuery = normalizeAlnum(requestedHeading)
        if (alnumQuery.isNotEmpty()) {
            headings.firstOrNull { normalizeAlnum(it.text) == alnumQuery }?.let { return it }
        }

        // 3. Starts-with match (either direction).
        headings.filter {
            val normH = normalizeForMatch(it.text)
            normH.startsWith(normQuery) || normQuery.startsWith(normH)
        }.minByOrNull { kotlin.math.abs(it.text.length - requestedHeading.length) }
            ?.let { return it }

        // 4. Fuzzy contains match (either direction).
        headings.filter {
            val normH = normalizeForMatch(it.text)
            normH.contains(normQuery) || normQuery.contains(normH)
        }.minByOrNull { kotlin.math.abs(it.text.length - requestedHeading.length) }
            ?.let { return it }

        // 5. Significant token overlap match (e.g., "signs symptoms" -> "Signs and symptoms").
        val queryTokens = significantTokens(alnumQuery)
        if (queryTokens.isNotEmpty()) {
            var bestNode: HeadingNode? = null
            var bestScore = 0.0
            for (heading in headings) {
                val headingTokens = significantTokens(normalizeAlnum(heading.text))
                if (headingTokens.isEmpty()) continue
                val overlap = queryTokens.count { qt ->
                    headingTokens.any { ht -> ht == qt || ht.contains(qt) || qt.contains(ht) }
                }
                val recall = overlap.toDouble() / queryTokens.size.toDouble()
                val precision = overlap.toDouble() / headingTokens.size.toDouble()
                val score = (recall * 0.7) + (precision * 0.3)
                if (recall >= 0.6 && score > bestScore) {
                    bestScore = score
                    bestNode = heading
                }
            }
            if (bestNode != null) return bestNode
        }

        return null
    }

    private fun extractSectionText(
        body: Element,
        headings: List<HeadingNode>,
        target: HeadingNode,
    ): String {
        val boundaryToHeading = headings.associateBy { it.boundaryElement }
        val blocks = ArrayList<Pair<Boolean, String>>() // (isListItem, text)

        var state = 0 // 0 = before, 2 = collecting, 3 = done

        NodeTraversor.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
                if (state == 3) return NodeFilter.FilterResult.STOP

                if (state == 0) {
                    if (node === target.boundaryElement) {
                        state = 2
                        return NodeFilter.FilterResult.SKIP_CHILDREN
                    }
                    return NodeFilter.FilterResult.CONTINUE
                }

                if (state != 2) return NodeFilter.FilterResult.CONTINUE

                if (node is Element) {
                    val tag = node.normalName()

                    // Check whether this node starts another heading.
                    val knownHeading = boundaryToHeading[node]
                    if (knownHeading != null) {
                        if (knownHeading.level <= target.level) {
                            state = 3
                            return NodeFilter.FilterResult.STOP
                        }
                        // Sub-heading (e.g. H3 inside an H2 section).
                        blocks.add(false to knownHeading.text)
                        return NodeFilter.FilterResult.SKIP_CHILDREN
                    }

                    if (tag == "h1" || tag == "h2" || (tag == "h3" && target.level >= 3)) {
                        state = 3
                        return NodeFilter.FilterResult.STOP
                    }

                    if (tag == "h4" || tag == "h5" || tag == "h6") {
                        val sub = cleanHeadingText(node.text())
                        if (sub.isNotEmpty()) blocks.add(false to sub)
                        return NodeFilter.FilterResult.SKIP_CHILDREN
                    }

                    when (tag) {
                        "p", "blockquote", "pre", "dt", "dd" -> {
                            val text = normalizeInlineText(node.text())
                            if (text.isNotEmpty()) blocks.add(false to text)
                            return NodeFilter.FilterResult.SKIP_CHILDREN
                        }

                        "div" -> {
                            if (node.selectFirst(BLOCK_DESCENDANT_SELECTOR) == null) {
                                val text = normalizeInlineText(node.text())
                                if (text.isNotEmpty()) blocks.add(false to text)
                                return NodeFilter.FilterResult.SKIP_CHILDREN
                            }
                        }

                        "tr" -> {
                            val cells = node.select("> th, > td")
                                .map { normalizeInlineText(it.text()) }
                                .filter { it.isNotEmpty() }
                            if (cells.isNotEmpty()) {
                                blocks.add(false to cells.joinToString(" | "))
                            }
                            return NodeFilter.FilterResult.SKIP_CHILDREN
                        }

                        "li" -> {
                            val hasNestedBlocks = node.children().any { it.normalName() in BLOCK_CONTAINER_TAGS }
                            if (!hasNestedBlocks) {
                                val text = normalizeInlineText(node.text())
                                if (text.isNotEmpty()) blocks.add(true to "- $text")
                                return NodeFilter.FilterResult.SKIP_CHILDREN
                            } else {
                                val ownInline = extractDirectInlineText(node)
                                if (ownInline.isNotEmpty()) blocks.add(true to "- $ownInline")
                                return NodeFilter.FilterResult.CONTINUE
                            }
                        }
                    }
                } else if (node is TextNode) {
                    val text = normalizeInlineText(node.text())
                    if (text.isNotEmpty()) {
                        val parentTag = node.parent()?.normalName()
                        if (parentTag in setOf("details", "section", "div", "body")) {
                            blocks.add(false to text)
                        }
                    }
                }

                return NodeFilter.FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): NodeFilter.FilterResult {
                if (state == 2 && target.ownerDetails != null && node === target.ownerDetails) {
                    state = 3
                    return NodeFilter.FilterResult.STOP
                }
                return NodeFilter.FilterResult.CONTINUE
            }
        }, body)

        if (blocks.isEmpty()) return ""

        val sb = StringBuilder()
        var prevWasList = false
        for ((index, entry) in blocks.withIndex()) {
            val (isList, text) = entry
            if (index > 0) {
                if (isList && prevWasList) {
                    sb.append('\n')
                } else {
                    sb.append("\n\n")
                }
            }
            sb.append(text)
            prevWasList = isList
        }
        return MULTI_NEWLINE_REGEX.replace(sb.toString().trim(), "\n\n")
    }

    private fun extractDirectInlineText(element: Element): String {
        val sb = StringBuilder()
        for (child in element.childNodes()) {
            when (child) {
                is TextNode -> sb.append(child.text())
                is Element -> {
                    if (child.normalName() !in BLOCK_CONTAINER_TAGS) {
                        sb.append(' ').append(child.text()).append(' ')
                    }
                }
            }
        }
        return normalizeInlineText(sb.toString())
    }

    private fun cleanHeadingText(raw: String): String {
        var text = normalizeInlineText(raw)
        if (text.endsWith("[edit]", ignoreCase = true)) {
            text = text.dropLast(6).trimEnd()
        }
        return text
    }

    private fun normalizeInlineText(raw: String): String =
        raw.replace('\u00A0', ' ')
            .replace(WHITESPACE_REGEX, " ")
            .trim()

    private fun normalizeForMatch(raw: String): String =
        normalizeInlineText(raw).removePrefix("#").lowercase()

    private fun normalizeAlnum(raw: String): String =
        NON_ALNUM_REGEX.replace(normalizeForMatch(raw), " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

    private fun significantTokens(alnum: String): List<String> {
        val all = alnum.split(' ').filter { it.isNotEmpty() }
        val filtered = all.filterNot { it in STOP_WORDS }
        return filtered.ifEmpty { all }
    }
}
