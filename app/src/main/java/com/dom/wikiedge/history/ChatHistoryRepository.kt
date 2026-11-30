package com.dom.wikiedge.history

import com.dom.wikiedge.ui.chat.ChatMessage
import com.dom.wikiedge.ui.chat.MessageRole
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thread-safe, offline-only repository for summarized chat history and user folders.
 * Persists atomically to a single JSON file in app-private storage (zero network, zero SQLite overhead).
 */
class ChatHistoryRepository(
    private val storageFile: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val _snapshot = MutableStateFlow(loadFromDisk())
    val snapshot: StateFlow<ChatHistorySnapshot> = _snapshot.asStateFlow()

    fun getSession(sessionId: String): ChatSessionRecord? =
        _snapshot.value.sessions.firstOrNull { it.id == sessionId }

    /**
     * Saves or updates a chat session from live [ChatMessage]s and recomputes its human summary.
     * Preserves any user-assigned folder and custom title on existing sessions.
     */
    fun upsertSession(
        sessionId: String,
        messages: List<ChatMessage>,
    ): ChatSessionRecord? {
        val savedMessages = messages
            .filter { it.text.isNotBlank() || it.toolEvents.isNotEmpty() }
            .map { SavedChatMessage.fromChatMessage(it) }
        if (savedMessages.none { it.role == MessageRole.USER }) return null

        val now = clock()
        val summary = ChatSummaryGenerator.summarize(savedMessages)

        return mutate { current ->
            val existing = current.sessions.firstOrNull { it.id == sessionId }
            val record = ChatSessionRecord(
                id = sessionId,
                createdAtMs = existing?.createdAtMs ?: savedMessages.first().timestampMs.takeIf { it > 0L } ?: now,
                updatedAtMs = now,
                folderId = existing?.folderId,
                customTitle = existing?.customTitle,
                summary = summary,
                messages = savedMessages,
            )
            val remaining = current.sessions.filterNot { it.id == sessionId }
            val next = current.copy(sessions = (listOf(record) + remaining).sortedByDescending { it.updatedAtMs })
            next to record
        }
    }

    fun createFolder(rawName: String): HistoryFolder? {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return null
        return mutate { current ->
            val duplicate = current.folders.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            if (duplicate != null) {
                current to duplicate
            } else {
                val folder = HistoryFolder(
                    id = UUID.randomUUID().toString(),
                    name = trimmed.take(40),
                    createdAtMs = clock(),
                )
                current.copy(folders = current.folders + folder) to folder
            }
        }
    }

    fun renameFolder(folderId: String, newName: String): Boolean {
        val trimmed = newName.trim().take(40)
        if (trimmed.isEmpty()) return false
        return mutate { current ->
            if (current.folders.none { it.id == folderId }) return@mutate current to false
            if (current.folders.any { it.id != folderId && it.name.equals(trimmed, ignoreCase = true) }) {
                return@mutate current to false
            }
            val updated = current.folders.map { f ->
                if (f.id == folderId) f.copy(name = trimmed) else f
            }
            current.copy(folders = updated) to true
        }
    }

    /**
     * Deletes a folder safely: all chats inside move back to Unfiled (folderId = null).
     */
    fun deleteFolder(folderId: String) {
        mutate { current ->
            val updatedFolders = current.folders.filterNot { it.id == folderId }
            val updatedSessions = current.sessions.map { s ->
                if (s.folderId == folderId) s.copy(folderId = null) else s
            }
            current.copy(folders = updatedFolders, sessions = updatedSessions) to Unit
        }
    }

    fun moveSessionsToFolder(sessionIds: Set<String>, folderId: String?) {
        if (sessionIds.isEmpty()) return
        mutate { current ->
            val resolvedFolder = folderId?.takeIf { id -> current.folders.any { it.id == id } }
            val updated = current.sessions.map { s ->
                if (s.id in sessionIds) s.copy(folderId = resolvedFolder) else s
            }
            current.copy(sessions = updated) to Unit
        }
    }

    fun renameSession(sessionId: String, customTitle: String?) {
        val cleaned = customTitle?.trim()?.take(80)?.ifEmpty { null }
        mutate { current ->
            val updated = current.sessions.map { s ->
                if (s.id == sessionId) s.copy(customTitle = cleaned) else s
            }
            current.copy(sessions = updated) to Unit
        }
    }

    fun deleteSessions(sessionIds: Set<String>): Int {
        if (sessionIds.isEmpty()) return 0
        return mutate { current ->
            val kept = current.sessions.filterNot { it.id in sessionIds }
            val removed = current.sessions.size - kept.size
            current.copy(sessions = kept) to removed
        }
    }

    /**
     * Merges 2 or more sessions chronologically into a single linked conversation with a unified
     * summary, preserving the newest session's ID and any assigned folder/title.
     */
    fun mergeSessions(sessionIds: Set<String>): ChatSessionRecord? {
        if (sessionIds.size < 2) return null
        return mutate { current ->
            val targets = current.sessions.filter { it.id in sessionIds }
            if (targets.size < 2) return@mutate current to null

            val chronological = targets.sortedBy { it.createdAtMs }
            val newest = targets.maxBy { it.updatedAtMs }
            val mergedMessages = mergeMessagesChronologically(chronological)
            val mergedSummary = ChatSummaryGenerator.summarize(mergedMessages)
            val resolvedFolder = newest.folderId ?: targets.firstNotNullOfOrNull { it.folderId }
            val resolvedTitle = newest.customTitle ?: targets.firstNotNullOfOrNull { it.customTitle }

            val merged = ChatSessionRecord(
                id = newest.id,
                createdAtMs = chronological.first().createdAtMs,
                updatedAtMs = newest.updatedAtMs,
                folderId = resolvedFolder,
                customTitle = resolvedTitle,
                summary = mergedSummary,
                messages = mergedMessages,
            )

            val remaining = current.sessions.filterNot { it.id in sessionIds }
            val next = current.copy(
                sessions = (listOf(merged) + remaining).sortedByDescending { it.updatedAtMs },
            )
            next to merged
        }
    }

    /**
     * Consolidates every group of 2+ sessions sharing the same normalized topic into one merged
     * chronological thread. Returns the number of duplicate sessions absorbed.
     */
    fun mergeAllDuplicateTopics(): Int {
        return mutate { current ->
            val groups = current.sessions.groupBy { it.normalizedTopicKey ?: "unique_${it.id}" }
            var absorbed = 0
            val nextSessions = buildList {
                for ((_, list) in groups) {
                    if (list.size < 2) {
                        addAll(list)
                    } else {
                        absorbed += list.size - 1
                        val chronological = list.sortedBy { it.createdAtMs }
                        val newest = list.maxBy { it.updatedAtMs }
                        val mergedMessages = mergeMessagesChronologically(chronological)
                        add(
                            ChatSessionRecord(
                                id = newest.id,
                                createdAtMs = chronological.first().createdAtMs,
                                updatedAtMs = newest.updatedAtMs,
                                folderId = newest.folderId ?: list.firstNotNullOfOrNull { it.folderId },
                                customTitle = newest.customTitle ?: list.firstNotNullOfOrNull { it.customTitle },
                                summary = ChatSummaryGenerator.summarize(mergedMessages),
                                messages = mergedMessages,
                            )
                        )
                    }
                }
            }.sortedByDescending { it.updatedAtMs }
            current.copy(sessions = nextSessions) to absorbed
        }
    }

    /**
     * Prunes sessions matching [rule] and returns the number of deleted sessions.
     */
    fun prune(rule: PruneRule): Int {
        val now = clock()
        return mutate { current ->
            val kept = when (rule) {
                PruneRule.DEDUPLICATE_KEEP_LATEST -> {
                    val seenTopics = HashSet<String>()
                    current.sessions.sortedByDescending { it.updatedAtMs }.filter { session ->
                        val key = session.normalizedTopicKey
                        if (key == null) true else seenTopics.add(key)
                    }
                }
                PruneRule.OLDER_THAN_7_DAYS -> {
                    val cutoff = now - TimeUnit.DAYS.toMillis(7)
                    current.sessions.filter { it.updatedAtMs >= cutoff }
                }
                PruneRule.OLDER_THAN_30_DAYS -> {
                    val cutoff = now - TimeUnit.DAYS.toMillis(30)
                    current.sessions.filter { it.updatedAtMs >= cutoff }
                }
                PruneRule.UNFILED_ONLY -> {
                    current.sessions.filter { it.folderId != null }
                }
                PruneRule.ALL -> emptyList()
            }
            val removed = current.sessions.size - kept.size
            current.copy(sessions = kept) to removed
        }
    }

    private fun <T> mutate(block: (ChatHistorySnapshot) -> Pair<ChatHistorySnapshot, T>): T {
        synchronized(lock) {
            val current = _snapshot.value
            val (next, result) = block(current)
            if (next != current) {
                _snapshot.value = next
                saveToDiskLocked(next)
            }
            return result
        }
    }

    private fun mergeMessagesChronologically(sessions: List<ChatSessionRecord>): List<SavedChatMessage> {
        val seenIds = HashSet<String>()
        return sessions
            .flatMap { it.messages }
            .sortedBy { it.timestampMs }
            .filter { msg -> msg.id.isBlank() || seenIds.add(msg.id) }
    }

    private fun loadFromDisk(): ChatHistorySnapshot {
        if (!storageFile.exists()) return ChatHistorySnapshot()
        val length = runCatching { storageFile.length() }.getOrDefault(0L)
        if (length > MAX_HISTORY_FILE_BYTES) {
            quarantineCorruptOrOversizedFile("oversized")
            return ChatHistorySnapshot()
        }
        return try {
            ChatHistoryCodec.decode(storageFile.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            quarantineCorruptOrOversizedFile("corrupt")
            ChatHistorySnapshot()
        }
    }

    /**
     * Preserves an unreadable or oversized history file as a `.bak` sibling before any future save
     * can overwrite [storageFile], preventing silent permanent data loss.
     */
    private fun quarantineCorruptOrOversizedFile(reason: String) {
        runCatching {
            val backup = File(storageFile.parentFile, "${storageFile.name}.$reason.${clock()}.bak")
            if (storageFile.exists() && !backup.exists()) {
                storageFile.renameTo(backup)
            }
        }
    }

    private fun saveToDiskLocked(snapshot: ChatHistorySnapshot) {
        runCatching {
            val encoded = ChatHistoryCodec.encode(snapshot)
            val bytes = encoded.toByteArray(Charsets.UTF_8)
            storageFile.parentFile?.mkdirs()
            val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp.renameTo(storageFile)) {
                FileOutputStream(storageFile).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                tmp.delete()
            }
        }
    }

    companion object {
        const val DEFAULT_FILE_NAME = "chat_history_v1.json"
        const val MAX_HISTORY_FILE_BYTES = 16L * 1024L * 1024L // 16 MB safety guard
    }
}
