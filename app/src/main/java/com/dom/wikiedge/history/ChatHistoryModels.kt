package com.dom.wikiedge.history

import com.dom.wikiedge.ui.chat.ChatMessage
import com.dom.wikiedge.ui.chat.MessageRole
import com.dom.wikiedge.zim.ToolEvent
import java.util.Locale
import java.util.UUID

/**
 * User-created folder for organizing summarized chat sessions.
 */
data class HistoryFolder(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Persisted message belonging to a linked chat session.
 */
data class SavedChatMessage(
    val id: String,
    val role: MessageRole,
    val text: String,
    val toolEvents: List<ToolEvent> = emptyList(),
    val isError: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    fun toChatMessage(): ChatMessage = ChatMessage(
        id = id,
        role = role,
        text = text,
        toolEvents = toolEvents,
        isStreaming = false,
        isError = isError,
        timestampMs = timestampMs,
    )

    companion object {
        fun fromChatMessage(msg: ChatMessage): SavedChatMessage = SavedChatMessage(
            id = msg.id,
            role = msg.role,
            text = msg.text,
            toolEvents = msg.toolEvents,
            isError = msg.isError,
            timestampMs = msg.timestampMs,
        )
    }
}

/**
 * Human-first summary of a chat session: main topic, subtopics, and grounded local wiki sources.
 */
data class ChatSessionSummary(
    val headline: String,
    val mainTopic: String,
    val subtopics: List<String> = emptyList(),
    val sourcesUsed: List<String> = emptyList(),
    val turnCount: Int = 0,
)

/**
 * A saved chat session pairing a human-scannable [summary] with the full linked [messages].
 */
data class ChatSessionRecord(
    val id: String = UUID.randomUUID().toString(),
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val folderId: String? = null,
    val customTitle: String? = null,
    val summary: ChatSessionSummary,
    val messages: List<SavedChatMessage>,
) {
    val displayHeadline: String
        get() = customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: summary.headline

    val userQuestions: List<String>
        get() = messages
            .filter { it.role == MessageRole.USER && it.text.isNotBlank() }
            .map { it.text.trim() }

    /**
     * Normalized key used to group repeated chats about the same topic (null for generic/untyped chats).
     */
    val normalizedTopicKey: String?
        get() = summary.mainTopic
            .trim()
            .lowercase(Locale.ROOT)
            .takeIf { it.length >= 3 && it != "general chat" }
}

/**
 * A visual stack of 1 or more [ChatSessionRecord]s sharing the same main topic, ordered newest-first.
 */
data class HistoryTopicStack(
    val stackId: String,
    val displayTopic: String,
    val sessions: List<ChatSessionRecord>,
) {
    val latest: ChatSessionRecord get() = sessions.first()
    val isStacked: Boolean get() = sessions.size > 1
    val latestUpdatedAtMs: Long get() = latest.updatedAtMs
    val combinedSubtopics: List<String>
        get() = sessions.flatMap { it.summary.subtopics }.distinct().take(4)
    val combinedSources: List<String>
        get() = sessions.flatMap { it.summary.sourcesUsed }.distinct()
}

/**
 * Complete snapshot of saved history state (folders + sessions ordered newest-first).
 */
data class ChatHistorySnapshot(
    val folders: List<HistoryFolder> = emptyList(),
    val sessions: List<ChatSessionRecord> = emptyList(),
)

enum class PruneRule(val label: String, val description: String) {
    DEDUPLICATE_KEEP_LATEST("Keep latest per topic", "Drop older repeated chats that cover the same topic"),
    OLDER_THAN_7_DAYS("Older than 7 days", "Remove summaries last updated over a week ago"),
    OLDER_THAN_30_DAYS("Older than 30 days", "Remove summaries last updated over a month ago"),
    UNFILED_ONLY("All unfiled chats", "Remove summaries that aren't saved in a folder"),
    ALL("Clear all history", "Delete every saved summary and linked chat"),
}
