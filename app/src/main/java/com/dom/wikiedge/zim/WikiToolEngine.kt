package com.dom.wikiedge.zim

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-JVM implementation backing [WikiToolSet].
 *
 * Kept separate from `com.google.ai.edge.litertlm.ToolSet` (whose AAR bytecode targets
 * classfile major version 69 / Java 25) so all tool logic, JSON serialization, and
 * [ToolEvent] emission can be unit-tested on a standard JDK 17 JVM.
 */
class WikiToolEngine(
    private val repository: ZimRepository,
    private val listener: ToolEventListener? = null,
) {

    /**
     * Searches every enabled archive separately. JSON shape:
     * `{"query":..., "results_by_source":[{"source":"WikiMed","archive":"...","results":[{title,snippet,citation}]}], "note":...}`.
     * [maxResults] applies PER ARCHIVE (default 3, hard max 5); snippets are trimmed to ~200 chars.
     * Archives without hits are still listed with `"results": []`.
     */
    fun searchWiki(query: String, maxResults: Int = ZimRepository.DEFAULT_RESULTS_PER_ARCHIVE): String {
        val effectiveMax = if (maxResults <= 0) {
            ZimRepository.DEFAULT_RESULTS_PER_ARCHIVE
        } else {
            maxResults.coerceAtMost(ZimRepository.MAX_RESULTS_PER_ARCHIVE)
        }
        val args = mapOf<String, Any?>("query" to query, "maxResults" to effectiveMax)

        return try {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                val msg = "Search query must not be empty."
                emitEvent(TOOL_SEARCH_WIKI, args, emptyList(), msg, isError = true)
                return errorJson(msg, "results_by_source" to JSONArray())
            }

            if (!repository.hasEnabledArchives()) {
                val msg = "No offline ZIM archives are loaded or enabled."
                emitEvent(TOOL_SEARCH_WIKI, args, emptyList(), msg, isError = true)
                return errorJson(msg, "query" to trimmed, "results_by_source" to JSONArray())
            }

            val groups = repository.searchGrouped(trimmed, effectiveMax)
            val totalHits = groups.sumOf { it.hits.size }
            if (totalHits == 0 && groups.isNotEmpty() && groups.all { it.error != null }) {
                val msg = groups.mapNotNull { it.error }.joinToString("; ")
                emitEvent(TOOL_SEARCH_WIKI, args, emptyList(), msg, isError = true)
                return errorJson(msg, "query" to trimmed, "results_by_source" to JSONArray())
            }

            val bySource = JSONArray()
            for (group in groups) {
                val results = JSONArray()
                for (hit in group.hits) {
                    results.put(
                        JSONObject()
                            .put("title", hit.title)
                            .put("snippet", trimSnippet(hit.snippet))
                            .put("citation", "[${group.sourceLabel}: ${hit.title}]")
                    )
                }
                val obj = JSONObject()
                    .put("source", group.label)
                    .put("archive", group.archiveName)
                    .put("results", results)
                if (group.error != null) obj.put("error", group.error)
                bySource.put(obj)
            }

            val payload = JSONObject()
                .put("query", trimmed)
                .put("results_by_source", bySource)
                .put("note", buildSearchNote(groups, totalHits))

            val citations = groups.flatMap { g -> g.hits.map { "${g.sourceLabel}: ${it.title}" } }.distinct()
            val preview = if (totalHits == 0) {
                "No matches for '$trimmed' in ${groups.size} archive(s)"
            } else {
                groups.joinToString(" | ") { g ->
                    "${g.label}: " + if (g.hits.isEmpty()) "none" else g.hits.joinToString(", ") { it.title }
                }
            }
            emitEvent(TOOL_SEARCH_WIKI, args, citations, preview, isError = false)
            payload.toString()
        } catch (t: Throwable) {
            val msg = "search_wiki failed: ${t.message ?: t::class.java.simpleName}"
            emitEvent(TOOL_SEARCH_WIKI, args, emptyList(), msg, isError = true)
            errorJson(msg, "results_by_source" to JSONArray())
        }
    }

    private fun buildSearchNote(groups: List<ArchiveSearchGroup>, totalHits: Int): String {
        if (totalHits == 0) {
            return "Searched ${groups.size} archive(s); no matches. Try a different query, or say the answer " +
                "is from base model memory and unverified."
        }
        val empty = groups.filter { it.hits.isEmpty() }.map { it.label }
        val base = "Searched ${groups.size} archive(s). Pass `source` to get_article_outline/read_article_section " +
            "to read a specific archive's article; cite with the `citation` field."
        return if (empty.isEmpty()) base else "$base No matches in: ${empty.joinToString(", ")}."
    }

    fun getArticleOutline(articleTitle: String, source: String = ""): String {
        val args = buildMap<String, Any?> {
            put("articleTitle", articleTitle)
            if (source.isNotBlank()) put("source", source)
        }

        return try {
            val trimmed = articleTitle.trim()
            if (trimmed.isEmpty()) {
                val msg = "Article title must not be empty."
                emitEvent(
                    toolName = TOOL_GET_ARTICLE_OUTLINE,
                    arguments = args,
                    sources = emptyList(),
                    resultPreview = msg,
                    isError = true,
                )
                return errorJson(msg, "articleTitle" to articleTitle)
            }

            val lookup = repository.getParsedArticle(trimmed, source.ifBlank { null })
            val parsed = lookup.parsed
            val resolvedTitle = lookup.title
            val sourceLabel = lookup.sourceLabel
            if (parsed == null || resolvedTitle == null || sourceLabel == null) {
                val msg = lookup.error ?: "Article '$trimmed' not found."
                emitEvent(
                    toolName = TOOL_GET_ARTICLE_OUTLINE,
                    arguments = args,
                    sources = emptyList(),
                    resultPreview = msg,
                    isError = true,
                )
                return errorJson(msg, "articleTitle" to trimmed)
            }

            val headingsArray = JSONArray()
            for (heading in parsed.headings) {
                headingsArray.put(heading)
            }

            val payload = JSONObject()
                .put("title", resolvedTitle)
                .put("source", sourceLabel)
                .put("intro", parsed.intro)
                .put("headings", headingsArray)
                .put("citation", "[$sourceLabel: $resolvedTitle]")

            val keyFacts = parsed.formatKeyFactsSummary()
            if (keyFacts.isNotBlank()) {
                payload.put("key_facts", keyFacts)
            }
            if (lookup.sourceFallback) {
                payload.put("source_fallback", true)
            }

            if (parsed.headings.isEmpty()) {
                val (fullLead, truncated) = ArticleParser.truncateWithMarker(
                    text = parsed.fullLead,
                    maxChars = ArticleParser.MAX_SECTION_CHARS,
                )
                if (fullLead.length > parsed.intro.length) {
                    payload.put("full_lead", fullLead)
                    payload.put("full_lead_truncated", truncated)
                }
            }

            val citation = "$sourceLabel: $resolvedTitle"
            val preview = buildString {
                append(citation)
                append(" — ")
                append(parsed.headings.size)
                append(" sections")
                if (parsed.intro.isNotBlank()) {
                    append(": ")
                    append(parsed.intro)
                }
            }

            emitEvent(
                toolName = TOOL_GET_ARTICLE_OUTLINE,
                arguments = args,
                sources = listOf(citation),
                resultPreview = preview,
                isError = false,
            )
            payload.toString()
        } catch (t: Throwable) {
            val msg = "get_article_outline failed: ${t.message ?: t::class.java.simpleName}"
            emitEvent(
                toolName = TOOL_GET_ARTICLE_OUTLINE,
                arguments = args,
                sources = emptyList(),
                resultPreview = msg,
                isError = true,
            )
            errorJson(msg, "articleTitle" to articleTitle)
        }
    }

    fun readArticleSection(
        articleTitle: String,
        sectionHeading: String,
        source: String = "",
        startChar: Int = 0,
    ): String {
        val safeStartChar = startChar.coerceAtLeast(0)
        val args = buildMap<String, Any?> {
            put("articleTitle", articleTitle)
            put("sectionHeading", sectionHeading)
            if (source.isNotBlank()) put("source", source)
            if (safeStartChar > 0) put("startChar", safeStartChar)
        }

        return try {
            val trimmedTitle = articleTitle.trim()
            val trimmedHeading = sectionHeading.trim()
            if (trimmedTitle.isEmpty() || trimmedHeading.isEmpty()) {
                val msg = "Both articleTitle and sectionHeading must not be empty."
                emitEvent(
                    toolName = TOOL_READ_ARTICLE_SECTION,
                    arguments = args,
                    sources = emptyList(),
                    resultPreview = msg,
                    isError = true,
                )
                return errorJson(
                    msg,
                    "articleTitle" to articleTitle,
                    "sectionHeading" to sectionHeading,
                )
            }

            val lookup = repository.getParsedArticle(trimmedTitle, source.ifBlank { null })
            val parsed = lookup.parsed
            val resolvedTitle = lookup.title
            val sourceLabel = lookup.sourceLabel
            if (parsed == null || resolvedTitle == null || sourceLabel == null) {
                val msg = lookup.error ?: "Article '$trimmedTitle' not found."
                emitEvent(
                    toolName = TOOL_READ_ARTICLE_SECTION,
                    arguments = args,
                    sources = emptyList(),
                    resultPreview = msg,
                    isError = true,
                )
                return errorJson(
                    msg,
                    "articleTitle" to trimmedTitle,
                    "sectionHeading" to trimmedHeading,
                )
            }

            val section = parsed.extractSection(
                sectionHeading = trimmedHeading,
                maxChars = ArticleParser.MAX_SECTION_CHARS,
                startChar = safeStartChar,
            )
            if (section == null) {
                val available = parsed.headings
                val availableJson = JSONArray().apply { available.forEach { put(it) } }
                val msg = if (available.isEmpty()) {
                    "Article '$resolvedTitle' has no sections in this archive (intro-only). " +
                        "Use the intro from get_article_outline instead."
                } else {
                    "Section '$trimmedHeading' not found in '$resolvedTitle'. Pick one of availableHeadings."
                }
                emitEvent(
                    toolName = TOOL_READ_ARTICLE_SECTION,
                    arguments = args,
                    sources = listOf("$sourceLabel: $resolvedTitle"),
                    resultPreview = msg,
                    isError = true,
                )
                val extras = mutableListOf<Pair<String, Any?>>(
                    "articleTitle" to resolvedTitle,
                    "source" to sourceLabel,
                    "sectionHeading" to trimmedHeading,
                    "availableHeadings" to availableJson,
                    "citation" to "[$sourceLabel: $resolvedTitle]",
                )
                if (available.isEmpty()) {
                    val (fullLead, _) = ArticleParser.truncateWithMarker(parsed.fullLead, maxChars = 2200)
                    if (fullLead.isNotBlank()) {
                        extras.add("full_lead" to fullLead)
                    }
                }
                return errorJson(msg, *extras.toTypedArray())
            }

            val payload = JSONObject()
                .put("title", resolvedTitle)
                .put("source", sourceLabel)
                .put("heading", section.heading)
                .put("content", section.content)
                .put("truncated", section.truncated)
                .put("citation", "[$sourceLabel: $resolvedTitle]")

            if (section.truncated && section.nextStartChar != null) {
                payload.put("total_chars", section.totalChars)
                payload.put("next_start_char", section.nextStartChar)
            }
            if (lookup.sourceFallback) {
                payload.put("source_fallback", true)
            }

            val citation = "$sourceLabel: $resolvedTitle"
            val preview = "$citation [${section.heading}]: ${section.content}"

            emitEvent(
                toolName = TOOL_READ_ARTICLE_SECTION,
                arguments = args,
                sources = listOf(citation),
                resultPreview = preview,
                isError = false,
            )
            payload.toString()
        } catch (t: Throwable) {
            val msg = "read_article_section failed: ${t.message ?: t::class.java.simpleName}"
            emitEvent(
                toolName = TOOL_READ_ARTICLE_SECTION,
                arguments = args,
                sources = emptyList(),
                resultPreview = msg,
                isError = true,
            )
            errorJson(
                msg,
                "articleTitle" to articleTitle,
                "sectionHeading" to sectionHeading,
            )
        }
    }

    private fun emitEvent(
        toolName: String,
        arguments: Map<String, Any?>,
        sources: List<String>,
        resultPreview: String,
        isError: Boolean,
    ) {
        val currentListener = listener ?: return
        val cappedPreview = if (resultPreview.length <= MAX_PREVIEW_CHARS) {
            resultPreview
        } else {
            resultPreview.take(MAX_PREVIEW_CHARS - 1).trimEnd() + "…"
        }
        try {
            currentListener.onToolEvent(
                ToolEvent(
                    toolName = toolName,
                    arguments = arguments,
                    sources = sources,
                    resultPreview = cappedPreview,
                    isError = isError,
                )
            )
        } catch (_: Throwable) {
            // Listener failures must never break tool execution.
        }
    }

    private fun errorJson(message: String, vararg extras: Pair<String, Any?>): String {
        val obj = JSONObject().put("error", message)
        for ((key, value) in extras) {
            obj.put(key, value)
        }
        return obj.toString()
    }

    companion object {
        const val MAX_SNIPPET_CHARS: Int = 200

        /** Trims a snippet to ~[maxChars] at a word boundary, appending an ellipsis when cut. */
        fun trimSnippet(snippet: String, maxChars: Int = MAX_SNIPPET_CHARS): String {
            val clean = snippet.replace(Regex("\\s+"), " ").trim()
            if (clean.length <= maxChars) return clean
            val cut = clean.take(maxChars - 1)
            val space = cut.lastIndexOf(' ')
            val head = if (space >= maxChars / 2) cut.substring(0, space) else cut
            return head.trimEnd(' ', ',', ';', ':', '.') + "…"
        }

        const val TOOL_SEARCH_WIKI: String = "search_wiki"
        const val TOOL_GET_ARTICLE_OUTLINE: String = "get_article_outline"
        const val TOOL_READ_ARTICLE_SECTION: String = "read_article_section"
        private const val MAX_PREVIEW_CHARS: Int = 300
    }
}
