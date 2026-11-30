package com.dom.wikiedge.zim

import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet

/**
 * LiteRT-LM [ToolSet] exposing offline ZIM search, article outline, and section reading.
 *
 * Registered with:
 * `ConversationConfig(tools = listOf(com.google.ai.edge.litertlm.tool(wikiToolSet)), ...)`
 *
 * Method names are converted camelCase -> snake_case by LiteRT-LM (`searchWiki` -> `search_wiki`).
 */
class WikiToolSet(
    private val repository: ZimRepository,
    private val listener: ToolEventListener? = null,
) : ToolSet {

    internal val engine = WikiToolEngine(repository, listener)

    @Tool(
        description = "Search every enabled offline wiki archive (e.g. WikiMed, Wikipedia). Returns JSON " +
            "results_by_source: one group per archive with {title, snippet, citation} results."
    )
    fun searchWiki(
        @ToolParam(description = "Search query") query: String,
        @ToolParam(description = "Max results per archive, default 3, max 5") maxResults: Int = 3,
    ): String = engine.searchWiki(query = query, maxResults = maxResults)

    @Tool(description = "Get an article's intro paragraph and its H2/H3 section headings.")
    fun getArticleOutline(
        @ToolParam(description = "Exact article title from search_wiki") articleTitle: String,
        @ToolParam(description = "Optional archive to read from, e.g. WikiMed or Wikipedia") source: String = "",
    ): String = engine.getArticleOutline(articleTitle = articleTitle, source = source)

    @Tool(description = "Read the cleaned plain text of one section of an article (max ~2500 chars; pass start_char to continue if truncated).")
    fun readArticleSection(
        @ToolParam(description = "Exact article title") articleTitle: String,
        @ToolParam(description = "Section heading from get_article_outline") sectionHeading: String,
        @ToolParam(description = "Optional archive to read from, e.g. WikiMed or Wikipedia") source: String = "",
        @ToolParam(description = "Optional character offset (0-based) to continue reading a truncated section") startChar: Int = 0,
    ): String = engine.readArticleSection(
        articleTitle = articleTitle,
        sectionHeading = sectionHeading,
        source = source,
        startChar = startChar,
    )
}
