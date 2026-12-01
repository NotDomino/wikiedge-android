package com.dom.wikiedge.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dom.wikiedge.history.ChatHistoryRepository
import com.dom.wikiedge.history.ChatSessionRecord
import com.dom.wikiedge.history.ChatSummaryGenerator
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
    val chatTitle: String? = null,
    val isGenerating: Boolean = false,
    val modelState: ModelState = ModelState.Idle,
    val metrics: Metrics = Metrics(),
    val enabledZimCount: Int = 0,
    val enabledZimLabels: List<String> = emptyList(),
    val suggestedPrompts: List<String> = emptyList(),
    val hasHistoryForSuggestions: Boolean = false,
    val isRefreshingSuggestions: Boolean = false,
    val articleReader: ArticleReaderState? = null,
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
            suggestedPrompts = PromptSuggestionEngine.pickRandomQuestions(limit = 3),
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var generationJob: Job? = null
    private var suggestionJob: Job? = null
    private var offlineSuggestionsJob: Job? = null
    private var articleReaderJob: Job? = null
    private var activeAssistantMessageId: String? = null
    private var currentSessionId: String = UUID.randomUUID().toString()
    private var currentCustomTitle: String? = null
    private var sessionSavedOnce: Boolean = false
    private var needsRestoredContextPreamble: Boolean = false

    init {
        viewModelScope.launch {
            historyRepository.snapshot.collect { snap ->
                if (sessionSavedOnce && !_uiState.value.isGenerating) {
                    val existing = snap.sessions.firstOrNull { it.id == currentSessionId }
                    if (existing == null) {
                        currentSessionId = UUID.randomUUID().toString()
                        currentCustomTitle = null
                        sessionSavedOnce = false
                        needsRestoredContextPreamble = false
                        _uiState.update { it.copy(messages = emptyList(), chatTitle = null, errorBanner = null) }
                        resetLlmConversationAsync()
                    } else if (existing.messages.size != _uiState.value.messages.size ||
                        existing.customTitle != currentCustomTitle
                    ) {
                        // Sync in-memory messages & title if History merged or renamed this open thread.
                        if (existing.messages.size != _uiState.value.messages.size) {
                            needsRestoredContextPreamble = true
                        }
                        currentCustomTitle = existing.customTitle
                        val syncedMessages = existing.messages.map { m -> m.toChatMessage() }
                        val syncedTitle = ChatSummaryGenerator.extractShortTitle(existing.messages, existing.customTitle)
                        _uiState.update {
                            it.copy(
                                messages = syncedMessages,
                                chatTitle = syncedTitle,
                            )
                        }
                    }
                }
                _uiState.update { it.copy(hasHistoryForSuggestions = snap.sessions.isNotEmpty()) }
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
            val updatedMessages = current.messages + userMessage + assistantMessage
            current.copy(
                messages = updatedMessages,
                chatTitle = ChatSummaryGenerator.extractShortTitleFromChat(updatedMessages, currentCustomTitle),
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
        currentCustomTitle = record.customTitle
        sessionSavedOnce = true
        needsRestoredContextPreamble = true

        _uiState.update {
            it.copy(
                messages = record.messages.map { m -> m.toChatMessage() },
                chatTitle = ChatSummaryGenerator.extractShortTitle(record.messages, record.customTitle),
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
        currentCustomTitle = null
        sessionSavedOnce = false
        needsRestoredContextPreamble = false
        _uiState.update {
            it.copy(
                messages = emptyList(),
                chatTitle = null,
                isGenerating = false,
                errorBanner = null,
            )
        }

        shuffleSuggestions()
        resetLlmConversationAsync(reportError = true)
    }

    /**
     * Opens an offline ZIM article in the native in-app Article Reader sheet when the user taps
     * a citation chip (`[WikiMed: Hypothermia]`) or source chip.
     */
    fun openCitationArticle(source: String, title: String) {
        val cleanTitle = title.trim()
        val cleanSource = source.trim()
        if (cleanTitle.isEmpty()) return

        articleReaderJob?.cancel()
        _uiState.update {
            it.copy(articleReader = ArticleReaderState.Loading(source = cleanSource, title = cleanTitle))
        }
        articleReaderJob = viewModelScope.launch {
            val lookup = withContext(Dispatchers.IO) {
                zimRepository.getParsedArticle(
                    titleOrPath = cleanTitle,
                    source = cleanSource.ifBlank { null },
                )
            }
            val parsed = lookup.parsed
            val resolvedTitle = lookup.title
            val resolvedSource = lookup.sourceLabel
            val readerState = if (parsed != null && resolvedTitle != null && resolvedSource != null) {
                ArticleReaderState.Loaded(
                    title = resolvedTitle,
                    sourceLabel = resolvedSource,
                    parsed = parsed,
                    sourceFallback = lookup.sourceFallback,
                )
            } else {
                ArticleReaderState.NotFound(
                    source = cleanSource,
                    title = cleanTitle,
                    message = lookup.error
                        ?: "Could not find '$cleanTitle' in your enabled offline ZIM archives. Make sure the archive is enabled in Vault.",
                )
            }
            _uiState.update { it.copy(articleReader = readerState) }
        }
    }

    fun dismissArticleReader() {
        articleReaderJob?.cancel()
        _uiState.update { it.copy(articleReader = null) }
    }

    private fun resetLlmConversationAsync(reportError: Boolean = false) {
        if (llmManager.modelState.value !is ModelState.Ready) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    llmManager.newConversation()
                }
            } catch (t: Throwable) {
                if (reportError) {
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
            val refinedTitle = if (event.toolName == "get_article_outline" || event.toolName == "read_article_section") {
                ChatSummaryGenerator.extractShortTitleFromChat(updatedMessages, currentCustomTitle)
            } else {
                current.chatTitle
            }
            current.copy(
                messages = updatedMessages,
                chatTitle = refinedTitle,
            )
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
                chatTitle = ChatSummaryGenerator.extractShortTitleFromChat(updated, currentCustomTitle),
                isGenerating = false,
                errorBanner = errorText ?: current.errorBanner,
            )
        }
        persistCurrentSession(snapshotToPersist)
    }

    private fun persistCurrentSession(messages: List<ChatMessage>) {
        if (messages.none { it.role == MessageRole.USER && it.text.isNotBlank() }) return
        val sessionId = currentSessionId
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { historyRepository.upsertSession(sessionId, messages) }.isSuccess
            }
            if (saved && currentSessionId == sessionId) {
                sessionSavedOnce = true
            }
        }
    }

    /**
     * Instantly shuffles 3 fresh random questions from [PromptSuggestionEngine.CURATED_EXPLORE_QUESTIONS],
     * avoiding the currently shown prompts and questions the user already asked recently.
     */
    fun shuffleSuggestions() {
        val currentShown = _uiState.value.suggestedPrompts
        val recentlyAsked = historyRepository.snapshot.value.sessions
            .take(10)
            .flatMap { it.userQuestions }
        val exclude = (currentShown + recentlyAsked).toSet()
        val next = PromptSuggestionEngine.pickRandomQuestions(limit = 3, exclude = exclude)
        _uiState.update { it.copy(suggestedPrompts = next, isRefreshingSuggestions = false) }
    }

    /** Back-compat alias wired from empty-chat shuffle button. */
    fun refreshAiSuggestions() = shuffleSuggestions()

    private fun buildContinuationPrompt(
        priorMessages: List<ChatMessage>,
        followUp: String,
    ): String {
        val recent = priorMessages.takeLast(6).joinToString("\n") { msg ->
            val speaker = if (msg.role == MessageRole.USER) "User" else "Assistant"
            val snippet = WHITESPACE_REGEX.replace(msg.text, " ").trim().take(400)
            val sources = msg.toolEvents.flatMap { it.sources }.distinct().take(4)
            val srcSuffix = if (sources.isNotEmpty()) " [Cited: ${sources.joinToString(", ")}]" else ""
            "$speaker: $snippet$srcSuffix"
        }
        return "Earlier in this conversation:\n$recent\n\nFollow-up question: $followUp"
    }

    override fun onCleared() {
        articleReaderJob?.cancel()
        offlineSuggestionsJob?.cancel()
        suggestionJob?.cancel()
        stopGeneration()
        super.onCleared()
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
