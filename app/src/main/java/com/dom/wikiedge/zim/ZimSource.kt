package com.dom.wikiedge.zim

/**
 * A single search hit returned by a [ZimSource].
 */
data class ZimSearchHit(
    val title: String,
    val path: String,
    val snippet: String = "",
    val score: Int = 0,
)

/**
 * A resolved article with its canonical title, ZIM path, and raw HTML content.
 */
data class ResolvedArticle(
    val title: String,
    val path: String,
    val html: String,
)

/**
 * Pure-Kotlin abstraction over an offline ZIM archive so business logic and
 * unit tests can run on the JVM without loading native libzim/libkiwix binaries.
 */
interface ZimSource : AutoCloseable {
    /** Stable unique identifier for this archive instance (UUID, URI, or path). */
    val id: String

    /** Human-readable name shown in the UI (e.g. filename or archive title). */
    val displayName: String

    /** Short citation label (e.g. "WikiMed", "Wikipedia", or archive Title metadata). */
    val sourceLabel: String

    /** Number of articles in the archive, if known. */
    val articleCount: Int get() = 0

    /** Size of the archive in bytes, if known. */
    val fileSizeBytes: Long get() = 0L

    /** Whether the archive has a Xapian full-text index. */
    val hasFulltextIndex: Boolean get() = false

    /**
     * Searches this archive for [query] and returns up to [maxResults] hits.
     */
    fun search(query: String, maxResults: Int = 5): List<ZimSearchHit>

    /**
     * Returns raw HTML for [titleOrPath], resolving in order:
     * exact path/title -> case-insensitive title -> best search hit.
     */
    fun getArticleHtml(titleOrPath: String): String?

    /**
     * Resolves [titleOrPath] to its canonical title, path, and HTML.
     *
     * When [allowSearchFallback] is false, only exact path/title and case-insensitive
     * title matches are attempted; this lets [ZimRepository] prefer an exact match in
     * another archive before falling back to fuzzy search hits.
     */
    fun resolveArticle(
        titleOrPath: String,
        allowSearchFallback: Boolean = true,
    ): ResolvedArticle? {
        val html = getArticleHtml(titleOrPath)
        if (html != null) {
            return ResolvedArticle(title = titleOrPath, path = titleOrPath, html = html)
        }
        if (!allowSearchFallback) return null
        val topHit = search(titleOrPath, maxResults = 1).firstOrNull() ?: return null
        val hitHtml = getArticleHtml(topHit.path) ?: getArticleHtml(topHit.title) ?: return null
        return ResolvedArticle(
            title = topHit.title.ifBlank { titleOrPath },
            path = topHit.path,
            html = hitHtml,
        )
    }

    override fun close() {}
}

/**
 * Derives a clean citation source label from ZIM metadata and filename.
 *
 * Rules:
 * - "WikiMed" if name/title/filename indicates medicine or WikiMed (checked before Wikipedia
 *   because official Kiwix WikiMed ZIMs are often named `wikipedia_en_medicine_*`).
 * - "Wikipedia" if name/title/filename contains "wikipedia".
 * - Otherwise the archive Title metadata, falling back to Name metadata or filename.
 */
fun deriveSourceLabel(
    name: String?,
    title: String?,
    fileName: String? = null,
): String {
    val combined = listOfNotNull(name, title, fileName)
        .joinToString(" ")
        .lowercase()

    if (
        combined.contains("wikimed") ||
        combined.contains("medicine") ||
        combined.contains("mdwiki")
    ) {
        return "WikiMed"
    }
    if (combined.contains("wikipedia")) {
        return "Wikipedia"
    }
    if (!title.isNullOrBlank()) {
        return title.trim()
    }
    if (!name.isNullOrBlank()) {
        return name.trim()
    }
    if (!fileName.isNullOrBlank()) {
        val stem = fileName.substringAfterLast('/').substringBeforeLast('.').trim()
        if (stem.isNotBlank()) return stem
    }
    return "ZIM"
}
