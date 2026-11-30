package com.dom.wikiedge.zim

import java.util.Locale

/**
 * Pure-JVM hybrid search ranker and query helper for local ZIM archives.
 *
 * Combines exact/canonical title matches, `SuggestionSearcher` title matches, and Xapian
 * full-text hits via Reciprocal Rank Fusion (RRF) with a title-relevance boost so canonical
 * articles (e.g. `"Burn"`) are never buried behind long niche pages (e.g. `"Low-temperature burn"`
 * or `"List of first response mnemonics"`) when the user or model sends a multi-word query.
 */
object ZimSearchRanker {

    private const val RRF_K = 20.0
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s-]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val SEARCH_STOP_WORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "by", "can", "could", "do", "does",
        "for", "from", "get", "how", "i", "if", "in", "into", "is", "it", "its", "may",
        "me", "my", "of", "on", "or", "should", "some", "step", "steps", "that", "the",
        "their", "them", "there", "these", "they", "this", "to", "treat", "treatment",
        "use", "using", "was", "we", "were", "what", "when", "where", "which", "who",
        "why", "will", "with", "would", "you", "your",
    )

    private val LIST_PREFIXES = listOf("list of ", "index of ", "outline of ", "glossary of ")

    /**
     * Extracts high-signal candidate titles to probe directly via exact/CI title lookup.
     * For example: `"first aid steps for a burn"` -> `["first aid steps for a burn", "first aid burn", "burn"]`.
     */
    fun extractCoreTitleCandidates(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val candidates = LinkedHashSet<String>()
        candidates.add(trimmed)

        val keywords = extractSignificantKeywords(trimmed)
        if (keywords.isNotEmpty()) {
            val joined = keywords.joinToString(" ")
            candidates.add(joined)
            // Single core noun/topic probe (especially the last significant word, e.g. "burn", "hypothermia")
            if (keywords.size in 2..5) {
                val last = keywords.last()
                if (last.length >= 3) candidates.add(last)
                val first = keywords.first()
                if (first.length >= 4) candidates.add(first)
                if (keywords.size >= 3) {
                    candidates.add("${keywords[keywords.size - 2]} ${keywords.last()}")
                }
            }
        }
        return candidates.toList()
    }

    /**
     * Produces a sanitized keyword-only fallback query when full-text Xapian search returns 0 hits
     * (e.g., due to conversational filler words or Xapian operator syntax like `C++` or quotes).
     */
    fun buildRelaxedQuery(query: String): String? {
        val keywords = extractSignificantKeywords(query)
        if (keywords.isEmpty()) return null
        val relaxed = keywords.joinToString(" ")
        return relaxed.takeIf { !it.equals(query.trim(), ignoreCase = true) }
    }

    /**
     * Fuses exact title hits, title-suggestion hits, and full-text Xapian hits into a single
     * deduplicated list capped at [maxResults], preserving snippets from full-text hits whenever
     * the same article appears in multiple result lists.
     */
    fun fuseHybridHits(
        query: String,
        exactHits: List<ZimSearchHit>,
        suggestionHits: List<ZimSearchHit>,
        fulltextHits: List<ZimSearchHit>,
        maxResults: Int,
    ): List<ZimSearchHit> {
        if (maxResults <= 0) return emptyList()
        val normQuery = normalize(query)
        val queryKeywords = extractSignificantKeywords(query).toSet()

        class Candidate(
            var hit: ZimSearchHit,
            var score: Double,
        )

        val byKey = LinkedHashMap<String, Candidate>()

        fun keyOf(hit: ZimSearchHit): String {
            val p = hit.path.trim().lowercase(Locale.ROOT)
            val t = hit.title.trim().lowercase(Locale.ROOT)
            return if (p.isNotEmpty()) p else t
        }

        fun merge(hit: ZimSearchHit, addedScore: Double) {
            val key = keyOf(hit)
            val existing = byKey[key]
            if (existing == null) {
                byKey[key] = Candidate(hit = hit, score = addedScore)
            } else {
                existing.score += addedScore
                // Prefer whichever hit carries a non-blank snippet and higher native score.
                val bestSnippet = existing.hit.snippet.ifBlank { hit.snippet }
                val bestTitle = existing.hit.title.ifBlank { hit.title }
                val bestNativeScore = maxOf(existing.hit.score, hit.score)
                existing.hit = existing.hit.copy(
                    title = bestTitle,
                    snippet = bestSnippet,
                    score = bestNativeScore,
                )
            }
        }

        // 1. Exact/canonical title probes (highest priority, especially exact full-query match).
        exactHits.forEachIndexed { idx, hit ->
            val normTitle = normalize(hit.title)
            val bonus = when {
                normTitle == normQuery -> 4.0
                normTitle.isNotEmpty() && normTitle in queryKeywords -> 2.4
                else -> 1.2 / (1 + idx)
            }
            merge(hit, bonus)
        }

        // 2. Title suggestion hits (strong signal for encyclopedic article titles).
        suggestionHits.forEachIndexed { idx, hit ->
            val rrf = 1.15 / (RRF_K + idx + 1)
            merge(hit, rrf)
        }

        // 3. Full-text Xapian hits (strong signal for content relevance + snippets).
        fulltextHits.forEachIndexed { idx, hit ->
            val rrf = 1.0 / (RRF_K + idx + 1)
            merge(hit, rrf)
        }

        // 4. Title-relevance adjustment across all candidates:
        //    - Reward concise titles whose words match the query keywords.
        //    - Slightly demote meta/list pages ("List of ...") unless the query asked for a list.
        val askedForList = normQuery.contains("list") || normQuery.contains("index")
        for (candidate in byKey.values) {
            val normTitle = normalize(candidate.hit.title)
            val titleTokens = normTitle.split(' ').filter { it.isNotEmpty() }
            if (normTitle == normQuery) {
                candidate.score += 1.5
            } else if (titleTokens.isNotEmpty() && queryKeywords.isNotEmpty()) {
                val matched = titleTokens.count { tt ->
                    tt in queryKeywords || queryKeywords.any { qk ->
                        qk.length >= 4 && (tt.startsWith(qk) || qk.startsWith(tt))
                    }
                }
                if (matched > 0) {
                    val precision = matched.toDouble() / titleTokens.size.toDouble()
                    val recall = matched.toDouble() / queryKeywords.size.toDouble()
                    candidate.score += (precision * 0.45) + (recall * 0.25)
                }
            }
            if (!askedForList && LIST_PREFIXES.any { normTitle.startsWith(it) }) {
                candidate.score *= 0.65
            }
        }

        return byKey.values
            .sortedByDescending { it.score }
            .take(maxResults)
            .map { it.hit }
    }

    internal fun extractSignificantKeywords(raw: String): List<String> {
        val cleaned = normalize(raw)
        if (cleaned.isEmpty()) return emptyList()
        val tokens = cleaned.split(' ').filter { it.isNotEmpty() }
        val filtered = tokens.filterNot { it in SEARCH_STOP_WORDS }
        return filtered.ifEmpty { tokens }
    }

    private fun normalize(raw: String): String =
        NON_ALNUM_REGEX.replace(raw.lowercase(Locale.ROOT), " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
}
