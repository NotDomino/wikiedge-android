package com.dom.wikiedge.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dom.wikiedge.history.ChatHistoryRepository
import com.dom.wikiedge.history.ChatSessionRecord
import com.dom.wikiedge.history.HistoryFolder
import com.dom.wikiedge.history.HistoryTopicStack
import com.dom.wikiedge.history.PruneRule
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface FolderFilter {
    data object All : FolderFilter
    data object Unfiled : FolderFilter
    data class Folder(val folderId: String) : FolderFilter
}

data class HistoryUiState(
    val folders: List<HistoryFolder> = emptyList(),
    val allSessions: List<ChatSessionRecord> = emptyList(),
    val activeFilter: FolderFilter = FolderFilter.All,
    val searchQuery: String = "",
    val selectedSessionIds: Set<String> = emptySet(),
    val inspectedSessionId: String? = null,
    val inspectedStackId: String? = null,
    val snackbarMessage: String? = null,
) {
    val isSelectionMode: Boolean
        get() = selectedSessionIds.isNotEmpty()

    val inspectedSession: ChatSessionRecord?
        get() = inspectedSessionId?.let { id -> allSessions.firstOrNull { it.id == id } }

    val inspectedStack: HistoryTopicStack?
        get() = inspectedStackId?.let { id -> topicStacks.firstOrNull { it.stackId == id && it.isStacked } }

    val duplicateTopicExtraCount: Int
        get() {
            val groups = allSessions.groupBy { it.normalizedTopicKey ?: "single_${it.id}" }
            return (allSessions.size - groups.size).coerceAtLeast(0)
        }

    val filteredSessions: List<ChatSessionRecord>
        get() {
            val byFolder = when (val f = activeFilter) {
                FolderFilter.All -> allSessions
                FolderFilter.Unfiled -> allSessions.filter { it.folderId == null }
                is FolderFilter.Folder -> allSessions.filter { it.folderId == f.folderId }
            }
            val q = searchQuery.trim().lowercase(Locale.ROOT)
            if (q.isEmpty()) return byFolder
            return byFolder.filter { session ->
                session.displayHeadline.lowercase(Locale.ROOT).contains(q) ||
                    session.summary.mainTopic.lowercase(Locale.ROOT).contains(q) ||
                    session.summary.subtopics.any { it.lowercase(Locale.ROOT).contains(q) } ||
                    session.summary.sourcesUsed.any { it.lowercase(Locale.ROOT).contains(q) } ||
                    session.userQuestions.any { it.lowercase(Locale.ROOT).contains(q) }
            }
        }

    /**
     * Groups repeated chats sharing the same normalized main topic into clean visual stacks while
     * keeping single chats as normal individual cards, ordered newest-first.
     */
    val topicStacks: List<HistoryTopicStack>
        get() {
            val ordered = filteredSessions.sortedByDescending { it.updatedAtMs }
            val grouped = LinkedHashMap<String, MutableList<ChatSessionRecord>>()
            for (session in ordered) {
                val key = session.normalizedTopicKey ?: "single_${session.id}"
                grouped.getOrPut(key) { ArrayList() }.add(session)
            }
            return grouped.map { (key, list) ->
                HistoryTopicStack(
                    stackId = key,
                    displayTopic = list.first().summary.mainTopic,
                    sessions = list,
                )
            }
        }
}

class HistoryViewModel(
    private val repository: ChatHistoryRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        HistoryUiState(
            folders = repository.snapshot.value.folders,
            allSessions = repository.snapshot.value.sessions,
        )
    )
    val uiState: StateFlow<HistoryUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.snapshot.collect { snap ->
                _uiState.update { current ->
                    val validIds = snap.sessions.map { it.id }.toSet()
                    val validFolders = snap.folders.map { it.id }.toSet()
                    val fixedFilter = when (val f = current.activeFilter) {
                        is FolderFilter.Folder -> if (f.folderId in validFolders) f else FolderFilter.All
                        else -> f
                    }
                    current.copy(
                        folders = snap.folders,
                        allSessions = snap.sessions,
                        activeFilter = fixedFilter,
                        selectedSessionIds = current.selectedSessionIds.intersect(validIds),
                        inspectedSessionId = current.inspectedSessionId?.takeIf { it in validIds },
                    )
                }
            }
        }
    }

    fun setFilter(filter: FolderFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun inspectSession(sessionId: String?) {
        _uiState.update { it.copy(inspectedSessionId = sessionId, inspectedStackId = null) }
    }

    fun inspectStack(stackId: String?) {
        _uiState.update { it.copy(inspectedStackId = stackId, inspectedSessionId = null) }
    }

    fun mergeSessions(sessionIds: Set<String>) {
        if (sessionIds.size < 2) return
        viewModelScope.launch(Dispatchers.IO) {
            val merged = repository.mergeSessions(sessionIds)
            if (merged != null) {
                _uiState.update {
                    it.copy(
                        inspectedStackId = null,
                        inspectedSessionId = merged.id,
                        selectedSessionIds = emptySet(),
                        snackbarMessage = "Merged ${sessionIds.size} chats into 1 thread.",
                    )
                }
            }
        }
    }

    fun keepLatestOnly(stack: HistoryTopicStack) {
        if (stack.sessions.size < 2) return
        val olderIds = stack.sessions.drop(1).map { it.id }.toSet()
        viewModelScope.launch(Dispatchers.IO) {
            val removed = repository.deleteSessions(olderIds)
            _uiState.update {
                it.copy(
                    inspectedStackId = null,
                    snackbarMessage = "Kept latest \"${stack.displayTopic}\" chat (removed $removed older).",
                )
            }
        }
    }

    fun mergeAllDuplicateTopics() {
        viewModelScope.launch(Dispatchers.IO) {
            val absorbed = repository.mergeAllDuplicateTopics()
            _uiState.update {
                it.copy(
                    inspectedStackId = null,
                    selectedSessionIds = emptySet(),
                    snackbarMessage = if (absorbed == 0) {
                        "No duplicate topic threads to merge."
                    } else {
                        "Merged $absorbed repeated chat${if (absorbed == 1) "" else "s"} into topic threads."
                    },
                )
            }
        }
    }

    fun toggleSelection(sessionId: String) {
        _uiState.update { current ->
            val next = current.selectedSessionIds.toMutableSet()
            if (!next.add(sessionId)) next.remove(sessionId)
            current.copy(selectedSessionIds = next)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedSessionIds = emptySet()) }
    }

    fun createFolder(name: String, moveSessionIds: Set<String> = emptySet()) {
        viewModelScope.launch(Dispatchers.IO) {
            val folder = repository.createFolder(name)
            if (folder != null) {
                if (moveSessionIds.isNotEmpty()) {
                    repository.moveSessionsToFolder(moveSessionIds, folder.id)
                }
                _uiState.update {
                    it.copy(
                        selectedSessionIds = if (moveSessionIds.isNotEmpty()) emptySet() else it.selectedSessionIds,
                        snackbarMessage = if (moveSessionIds.isNotEmpty()) {
                            "Created \"${folder.name}\" and moved ${moveSessionIds.size} chat${if (moveSessionIds.size == 1) "" else "s"}."
                        } else {
                            "Folder \"${folder.name}\" created."
                        },
                    )
                }
            }
        }
    }

    fun renameFolder(folderId: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = repository.renameFolder(folderId, newName)
            if (ok) {
                _uiState.update { it.copy(snackbarMessage = "Folder renamed to \"${newName.trim()}\".") }
            }
        }
    }

    fun deleteFolder(folderId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteFolder(folderId)
            _uiState.update { it.copy(snackbarMessage = "Folder deleted — chats moved to Unfiled.") }
        }
    }

    fun moveSessionsToFolder(sessionIds: Set<String>, folderId: String?) {
        if (sessionIds.isEmpty()) return
        val folderName = folderId?.let { id ->
            _uiState.value.folders.firstOrNull { it.id == id }?.name
        } ?: "Unfiled"
        viewModelScope.launch(Dispatchers.IO) {
            repository.moveSessionsToFolder(sessionIds, folderId)
            _uiState.update {
                it.copy(
                    selectedSessionIds = emptySet(),
                    snackbarMessage = "Moved ${sessionIds.size} chat${if (sessionIds.size == 1) "" else "s"} to $folderName.",
                )
            }
        }
    }

    fun renameSession(sessionId: String, customTitle: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.renameSession(sessionId, customTitle)
        }
    }

    fun deleteSessions(sessionIds: Set<String>) {
        if (sessionIds.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val removed = repository.deleteSessions(sessionIds)
            _uiState.update {
                it.copy(
                    selectedSessionIds = emptySet(),
                    inspectedSessionId = it.inspectedSessionId?.takeUnless { id -> id in sessionIds },
                    snackbarMessage = if (removed == 1) "Deleted 1 summary." else "Deleted $removed summaries.",
                )
            }
        }
    }

    fun prune(rule: PruneRule) {
        viewModelScope.launch(Dispatchers.IO) {
            val removed = repository.prune(rule)
            _uiState.update {
                it.copy(
                    selectedSessionIds = emptySet(),
                    snackbarMessage = if (removed == 0) {
                        "Nothing matched that prune rule."
                    } else {
                        "Pruned $removed chat summar${if (removed == 1) "y" else "ies"}."
                    },
                )
            }
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }
}
