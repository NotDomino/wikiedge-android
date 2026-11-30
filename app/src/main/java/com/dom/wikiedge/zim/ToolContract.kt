package com.dom.wikiedge.zim

/**
 * Shared contract for tool-execution telemetry between `zim/`, `llm/`, and `ui/`.
 */
data class ToolEvent(
    val toolName: String,              // "search_wiki" | "get_article_outline" | "read_article_section"
    val arguments: Map<String, Any?>,
    val sources: List<String>,         // citations like "WikiMed: Hypothermia"
    val resultPreview: String,         // short (<=300 chars) human-readable preview of the result
    val isError: Boolean = false,
)

fun interface ToolEventListener {
    fun onToolEvent(event: ToolEvent)
}
