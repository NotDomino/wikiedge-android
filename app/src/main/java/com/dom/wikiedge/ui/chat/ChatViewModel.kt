package com.dom.wikiedge.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dom.wikiedge.history.ChatHistoryRepository
import com.dom.wikiedge.history.ChatSessionRecord
import com.dom.wikiedge.history.PromptSuggestionEngine
import com.dom.wikiedge.llm.ChatChunk
import com.dom.wikiedge.llm.LlmManager
import com.dom.wikiedge.llm.Metrics
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.storage.VaultPreferences
import com.dom.wikiedge.zim.ToolEvent
import com.dom.wikiedge.zim.ZimRepository
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MessageRole {
    USER,
    ASSISTANT,
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val toolEvents: List<ToolEvent> = emptyList(),
    val isStreaming: Boolean = false,
    val isError: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val isGenerating: Boolean = false,
    val modelState: ModelState = ModelState.Idle,
    val metrics: Metrics = Metrics(),
    val enabledZimCount: Int = 0,
    val enabledZimLabels: List<String> = emptyList(),
    val suggestedPrompts: List<String> = emptyList(),
    val hasHistoryForSuggestions: Boolean = false,
    val isRefreshingSuggestions: Boolean = false,
    val errorBanner: String? = null,
) {
    val isModelReady: Boolean
        get() = modelState is ModelState.Ready
}

class ChatViewModel(
    private val llmManager: LlmManager,
    private val zimRepository: ZimRepository,
    private val toolEvents: SharedFlow<ToolEvent>,
    private val historyRepository: ChatHistoryRepository,
    private val vaultPreferences: VaultPreferences,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ChatUiState(
            modelState = llmManager.modelState.value,
            metrics = llmManager.metrics.value,
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var generationJob: Job? = null
    private var suggestionJob: Job? = null
    private var activeAssistantMessageId: String? = null
    private var currentSessionId: String = UUID.randomUUID().toString()
    private var sessionSavedOnce: Boolean = false
    private var needsRestoredContextPreamble: Boolean = false

    init {
        viewModelScope.launch {
            historyRepository.snapshot.collect { snap ->
                if (sessionSavedOnce && !_uiState.value.isGenerating) {
                    val stillExists = snap.sessions.any { it.id == currentSessionId }
                    if (!stillExists) {
                        currentSessionId = UUID.randomUUID().toString()
                        sessionSavedOnce = false
                        needsRestoredContextPreamble = false
                        _uiState.update { it.copy(messages = emptyList(), errorBanner = null) }
                    }
                }
                rebuildOfflineSuggestions(snap.sessions, _uiState.value.enabledZimLabels)
            }
        }

        viewModelScope.launch {
            llmManager.modelState.collect { state ->
                _uiState.update { current ->
                    val errorFromModel = if (state is ModelState.Error) state.message else current.errorBanner
                    current.copy(
                        modelState = state,
                        errorBanner = errorFromModel,
                    )
                }
            }
        }

        viewModelScope.launch {
            llmManager.metrics.collect { metrics ->
                _uiState.update { it.copy(metrics = metrics) }
            }
        }

        viewModelScope.launch {
            zimRepository.archives.collect { archives ->
                val enabled = archives.filter { it.enabled }
                val labels = enabled.map { a -> a.sourceLabel }.distinct()
                _uiState.update {
                    it.copy(
                        enabledZimCount = enabled.size,
                        enabledZimLabels = labels,
                    )
                }
                rebuildOfflineSuggestions(historyRepository.snapshot.value.sessions, labels)
            }
        }

        viewModelScope.launch {
            zimRepository.lastError.collect { zimError ->
                if (!zimError.isNullOrBlank()) {
                    _uiState.update { it.copy(errorBanner = zimError) }
                }
            }
        }

        viewModelScope.launch {
            toolEvents.collect { event ->
                if (!_uiState.value.isRefreshingSuggestions) {
                    attachToolEvent(event)
                }
            }
        }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || _uiState.value.isGenerating) return

        // If the user starts a real prompt while brainstorming ideas, cancel brainstorming cleanly.
        if (suggestionJob?.isActive == true) {
            suggestionJob?.cancel()
            runCatching { llmManager.cancelGeneration() }
            _uiState.update { it.copy(isRefreshingSuggestions = false) }
        }

        if (llmManager.modelState.value !is ModelState.Ready) {
            _uiState.update {
                it.copy(errorBanner = "Select a model in Vault before chatting.")
            }
            return
        }

        val priorMessages = _uiState.value.messages
        val promptForModel = if (needsRestoredContextPreamble && priorMessages.isNotEmpty()) {
            needsRestoredContextPreamble = false
            buildContinuationPrompt(priorMessages, text)
        } else {
            text
        }

        val userMessage = ChatMessage(
            role = MessageRole.USER,
            text = text,
        )
        val assistantMessage = ChatMessage(
            role = MessageRole.ASSISTANT,
            text = "",
            isStreaming = true,
        )
        activeAssistantMessageId = assistantMessage.id

        _uiState.update { current ->
            current.copy(
                messages = current.messages + userMessage + assistantMessage,
                isGenerating = true,
                errorBanner = null,
            )
        }

        generationJob?.cancel()
        generationJob = viewModelScope.launch {
            try {
                llmManager.sendMessage(promptForModel).collect { chunk ->
                    when (chunk) {
                        is ChatChunk.Delta -> {
                            appendAssistantDelta(assistantMessage.id, chunk.text)
                        }
                        ChatChunk.Done -> {
                            finishAssistantMessage(assistantMessage.id, errorText = null)
                        }
                        is ChatChunk.Error -> {
                            finishAssistantMessage(
                                messageId = assistantMessage.id,
                                errorText = chunk.message,
                            )
                        }
                    }
                }
                // Ensure streaming state is always cleared even if flow completed without Done.
                if (_uiState.value.isGenerating) {
                    finishAssistantMessage(assistantMessage.id, errorText = null)
                }
            } catch (ce: CancellationException) {
                finishAssistantMessage(assistantMessage.id, errorText = null)
                throw ce
            } catch (oom: OutOfMemoryError) {
                finishAssistantMessage(
                    messageId = assistantMessage.id,
                    errorText = "Out of memory during generation: ${oom.message ?: "try New Chat or reload model."}",
                )
            } catch (se: SecurityException) {
                finishAssistantMessage(
                    messageId = assistantMessage.id,
                    errorText = "Storage permission error while reading local archives: ${se.message ?: "re-grant folder access in Vault."}",
                )
            } catch (t: Throwable) {
                finishAssistantMessage(
                    messageId = assistantMessage.id,
                    errorText = "Generation failed: ${t.message ?: t.javaClass.simpleName}",
                )
            }
        }
    }

    fun stopGeneration() {
        val job = generationJob
        generationJob = null
        runCatching { llmManager.cancelGeneration() }
        job?.cancel()
        val msgId = activeAssistantMessageId
        if (msgId != null) {
            finishAssistantMessage(msgId, errorText = null)
        } else {
            _uiState.update { it.copy(isGenerating = false) }
        }
    }

    /**
     * Loads a saved chat session from History into the Chat screen so the user can review
     * the full linked conversation or continue asking follow-up questions.
     */
    fun openSession(sessionId: String) {
        val record = historyRepository.getSession(sessionId) ?: return
        stopGeneration()
        activeAssistantMessageId = null
        currentSessionId = record.id
        sessionSavedOnce = true
        needsRestoredContextPreamble = true

        _uiState.update {
            it.copy(
                messages = record.messages.map { m -> m.toChatMessage() },
                isGenerating = false,
                errorBanner = null,
            )
        }

        if (llmManager.modelState.value is ModelState.Ready) {
            viewModelScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        llmManager.newConversation()
                    }
                }
            }
        }
    }

    fun clearChat() {
        stopGeneration()
        activeAssistantMessageId = null
        currentSessionId = UUID.randomUUID().toString()
        sessionSavedOnce = false
        needsRestoredContextPreamble = false
        _uiState.update {
            it.copy(
                messages = emptyList(),
                isGenerating = false,
                errorBanner = null,
            )
        }

        if (llmManager.modelState.value is ModelState.Ready) {
            viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        llmManager.newConversation()
                    }
                } catch (t: Throwable) {
                    _uiState.update {
                        it.copy(
                            errorBanner = "Could not reset conversation: ${t.message ?: t.javaClass.simpleName}",
                        )
                    }
                }
            }
        }
    }

    fun dismissError() {
        zimRepository.clearLastError()
        _uiState.update { it.copy(errorBanner = null) }
    }

    private fun attachToolEvent(event: ToolEvent) {
        _uiState.update { current ->
            val targetId = activeAssistantMessageId
                ?: current.messages.lastOrNull { it.role == MessageRole.ASSISTANT }?.id
                ?: return@update current

            val updatedMessages = current.messages.map { msg ->
                if (msg.id == targetId) {
                    msg.copy(toolEvents = msg.toolEvents + event)
                } else {
                    msg
                }
            }
            current.copy(messages = updatedMessages)
        }
    }

    private fun appendAssistantDelta(messageId: String, delta: String) {
        if (delta.isEmpty()) return
        _uiState.update { current ->
            val updated = current.messages.map { msg ->
                if (msg.id == messageId) {
                    msg.copy(text = msg.text + delta)
                } else {
                    msg
                }
            }
            current.copy(messages = updated)
        }
    }

    private fun finishAssistantMessage(messageId: String, errorText: String?) {
        var snapshotToPersist: List<ChatMessage> = emptyList()
        _uiState.update { current ->
            val updated = current.messages.map { msg ->
                if (msg.id == messageId) {
                    val finalText = if (errorText != null && msg.text.isBlank()) {
                        "Error: $errorText"
                    } else {
                        msg.text
                    }
                    msg.copy(
                        text = finalText,
                        isStreaming = false,
                        isError = errorText != null && msg.text.isBlank(),
                    )
                } else {
                    msg
                }
            }
            snapshotToPersist = updated
            current.copy(
                messages = updated,
                isGenerating = false,
                errorBanner = errorText ?: current.errorBanner,
            )
        }
        persistCurrentSession(snapshotToPersist)
    }

    private fun persistCurrentSession(messages: List<ChatMessage>) {
        if (messages.none { it.role == MessageRole.USER && it.text.isNotBlank() }) return
        val sessionId = currentSessionId
        sessionSavedOnce = true
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { historyRepository.upsertSession(sessionId, messages) }
        }
    }

    /**
     * Optional on-device LLM brainstorm: feeds compact topic/subtopic snippets (~40 tokens) to the
     * active model to suggest 3 tailored curiosity prompts, caches them for the current history
     * fingerprint, and resets the LLM conversation so the next real chat stays spotless.
     */
    fun refreshAiSuggestions() {
        val state = _uiState.value
        val sessions = historyRepository.snapshot.value.sessions
        if (state.isGenerating || state.isRefreshingSuggestions || !state.isModelReady ||
            state.messages.isNotEmpty() || sessions.isEmpty()
        ) {
            return
        }
        val fingerprint = historyFingerprint(sessions)
        val prompt = PromptSuggestionEngine.buildLlmSuggestionPrompt(sessions)

        suggestionJob?.cancel()
        suggestionJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingSuggestions = true) }
            try {
                val collected = StringBuilder()
                llmManager.sendMessage(prompt).collect { chunk ->
                    if (chunk is ChatChunk.Delta) {
                        collected.append(chunk.text)
                    }
                }
                val parsed = PromptSuggestionEngine.parseLlmSuggestions(collected.toString())
                if (parsed.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        vaultPreferences.saveCachedAiSuggestions(fingerprint, parsed)
                    }
                    _uiState.update { it.copy(suggestedPrompts = parsed) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Keep offline ZIM+history suggestions intact if model is busy or hits quota.
            } finally {
                runCatching {
                    withContext(Dispatchers.IO) {
                        llmManager.newConversation()
                    }
                }
                _uiState.update { it.copy(isRefreshingSuggestions = false) }
            }
        }
    }

    private fun rebuildOfflineSuggestions(
        sessions: List<ChatSessionRecord>,
        enabledZimLabels: List<String>,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val fingerprint = historyFingerprint(sessions)
            val cached = if (sessions.isNotEmpty()) {
                vaultPreferences.getCachedAiSuggestions(fingerprint)
            } else {
                null
            }
            val suggestions = cached ?: PromptSuggestionEngine.generateOfflineSuggestions(
                sessions = sessions,
                enabledZimLabels = enabledZimLabels,
                relatedTitlesProvider = { topic ->
                    runCatching {
                        zimRepository.searchGrouped(topic, perArchive = 4)
                            .flatMap { it.hits }
                            .map { it.title }
                    }.getOrDefault(emptyList())
                },
            )
            _uiState.update {
                it.copy(
                    suggestedPrompts = suggestions,
                    hasHistoryForSuggestions = sessions.isNotEmpty(),
                )
            }
        }
    }

    private fun historyFingerprint(sessions: List<ChatSessionRecord>): String =
        sessions.take(3).joinToString("|") { "${it.id}:${it.updatedAtMs}" }

    private fun buildContinuationPrompt(
        priorMessages: List<ChatMessage>,
        followUp: String,
    ): String {
        val recent = priorMessages.takeLast(4).joinToString("\n") { msg ->
            val speaker = if (msg.role == MessageRole.USER) "User" else "Assistant"
            val snippet = msg.text.replace(Regex("\\s+"), " ").trim().take(260)
            "$speaker: $snippet"
        }
        return "Earlier in this conversation:\n$recent\n\nFollow-up question: $followUp"
    }

    override fun onCleared() {
        suggestionJob?.cancel()
        stopGeneration()
        super.onCleared()
    }
}
