package com.dom.wikiedge.zim

/**
 * Pure-JVM fake [ZimSource] for deterministic unit testing without native libzim.
 *
 * Implements exact path/title -> case-insensitive title -> best search hit resolution
 * matching [KiwixZimSource].
 */
class FakeZimSource(
    override val id: String,
    override val displayName: String,
    override val sourceLabel: String,
    private val articles: Map<String, FakeArticle> = emptyMap(),
    private val customSearch: ((String, Int) -> List<ZimSearchHit>)? = null,
    override val hasFulltextIndex: Boolean = true,
) : ZimSource {

    data class FakeArticle(
        val title: String,
        val path: String,
        val html: String,
        val snippet: String = "",
        val score: Int = 0,
    )

    var closed: Boolean = false
        private set

    override val articleCount: Int
        get() = articles.size

    override fun search(query: String, maxResults: Int): List<ZimSearchHit> {
        customSearch?.let { return it(query, maxResults).take(maxResults) }
        val q = query.trim().lowercase()
        if (q.isEmpty() || maxResults <= 0) return emptyList()
        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }

        return articles.values
            .filter { article ->
                val haystack = "${article.title} ${article.path} ${article.snippet} ${article.html}".lowercase()
                haystack.contains(q) || (tokens.isNotEmpty() && tokens.all { token ->
                    Regex("\\b${Regex.escape(token)}\\b").containsMatchIn(haystack)
                })
            }
            .sortedByDescending { article ->
                val titleLower = article.title.lowercase()
                when {
                    titleLower == q -> 1000 + article.score
                    titleLower.contains(q) -> 500 + article.score
                    else -> article.score
                }
            }
            .take(maxResults)
            .map { article ->
                ZimSearchHit(
                    title = article.title,
                    path = article.path,
                    snippet = article.snippet.ifBlank { ArticleParser.cleanPlainText(article.html).take(140) },
                    score = article.score,
                )
            }
    }

    override fun getArticleHtml(titleOrPath: String): String? {
        return resolveArticle(titleOrPath, allowSearchFallback = true)?.html
    }

    override fun resolveArticle(
        titleOrPath: String,
        allowSearchFallback: Boolean,
    ): ResolvedArticle? {
        val key = titleOrPath.trim()
        if (key.isEmpty()) return null

        // 1. Exact path or exact title.
        articles.values.firstOrNull { it.path == key || it.title == key }?.let {
            return ResolvedArticle(title = it.title, path = it.path, html = it.html)
        }

        // 2. Case-insensitive title/path match.
        val normKey = key.replace('_', ' ')
        articles.values.firstOrNull {
            it.title.equals(normKey, ignoreCase = true) ||
                it.path.replace('_', ' ').equals(normKey, ignoreCase = true)
        }?.let {
            return ResolvedArticle(title = it.title, path = it.path, html = it.html)
        }

        if (!allowSearchFallback) return null

        // 3. Best search hit.
        val hit = search(key, maxResults = 1).firstOrNull() ?: return null
        val matched = articles.values.firstOrNull { it.path == hit.path || it.title == hit.title }
            ?: return null
        return ResolvedArticle(title = matched.title, path = matched.path, html = matched.html)
    }

    override fun close() {
        closed = true
    }
}

internal fun loadResourceText(resourcePath: String): String {
    val stream = FakeZimSource::class.java.classLoader?.getResourceAsStream(resourcePath)
        ?: error("Missing test resource: $resourcePath")
    return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}
