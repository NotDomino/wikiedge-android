package com.dom.wikiedge.llm

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.dom.wikiedge.zim.WikiToolEngine
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.common.FunctionCall
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.Feature
import com.google.mlkit.genai.prompt.FunctionCallPart
import com.google.mlkit.genai.prompt.FunctionResponsePart
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ModelPreference
import com.google.mlkit.genai.prompt.ModelReleaseStage
import com.google.mlkit.genai.prompt.PromptPrefix
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generationConfig
import com.google.mlkit.genai.prompt.modelConfig
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * On-device Android AICore (Gemini Nano 4 E4B / E2B / Stable) engine backed by
 * `com.google.mlkit:genai-prompt:1.0.0-beta5`, with native `FunctionDeclaration` wiki tool calling
 * wired directly to [WikiToolEngine], KV prefix caching (`PromptPrefix` + `sessionId`),
 * turn-atomic history compaction, and bounded no-tools synthesis fallback.
 */
class AiCoreEngine(
    context: Context,
    private val toolEngineProvider: () -> WikiToolEngine,
    private val systemPromptProvider: () -> String = { SYSTEM_PROMPT },
) : AutoCloseable {

    private data class CompletedTurn(
        val user: Content,
        val model: Content,
        val approxChars: Int,
    )

    private val appContext: Context = context.applicationContext
    private val lock = Any()
    private val generationMutex = Mutex()
    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeGenerationJob = AtomicReference<Job?>(null)

    @Volatile
    private var activeModel: GenerativeModel? = null

    @Volatile
    private var activeProfile: AiCoreProfile? = null

    @Volatile
    private var activeBaseModelName: String? = null

    @Volatile
    private var supportsFunctionCalling: Boolean = false

    @Volatile
    private var supportsSystemPrompt: Boolean = true

    @Volatile
    private var supportsPrefixCaching: Boolean = false

    @Volatile
    private var modelTokenLimit: Int = DEFAULT_TOKEN_LIMIT

    private var currentSessionId: String = newSessionId()
    private var conversationEpoch: Long = 0L

    // Store completed turns atomically as (user, finalModel) pairs so intermediate multi-KB tool
    // payloads never bloat subsequent turns and trimming never slices mid-turn.
    private val completedTurns = ArrayDeque<CompletedTurn>()

    /**
     * Probes Android System AICore package status and checks all [AiCoreProfile] entries live.
     */
    suspend fun probeReadiness(): AiCoreReadinessSnapshot = withContext(Dispatchers.IO) {
        val (installed, enabled, version) = inspectAiCorePackage()
        if (!installed || !enabled) {
            return@withContext AiCoreReadinessSnapshot(
                aicoreInstalled = installed,
                aicoreVersion = version,
                aicoreEnabled = enabled,
                profiles = emptyMap(),
                isChecking = false,
            )
        }

        val probes = LinkedHashMap<AiCoreProfile, AiCoreProfileProbe>()
        for (profile in AiCoreProfile.entries) {
            probes[profile] = probeSingleProfile(profile)
        }
        AiCoreReadinessSnapshot(
            aicoreInstalled = true,
            aicoreVersion = version,
            aicoreEnabled = true,
            profiles = probes,
            isChecking = false,
        )
    }

    /**
     * Requests system AICore to download [profile] (when its status is [FeatureStatus.DOWNLOADABLE]),
     * emitting progress updates as `(message, fractionOrNull)`.
     */
    suspend fun downloadProfile(
        profile: AiCoreProfile,
        onProgress: (message: String, progress: Float?) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val (installed, enabled, _) = inspectAiCorePackage()
        if (!installed || !enabled) {
            return@withContext Result.failure(
                IllegalStateException("Android System AICore is not available on this device. Use a standalone .litertlm model instead."),
            )
        }
        val client = createClient(profile)
        try {
            var totalBytes = -1L
            var failure: Throwable? = null
            client.download().collect { status ->
                when (status) {
                    is DownloadStatus.DownloadStarted -> {
                        totalBytes = status.bytesToDownload
                        onProgress("AICore downloading ${profile.shortLabel}…", 0.05f)
                    }
                    is DownloadStatus.DownloadProgress -> {
                        val downloaded = status.totalBytesDownloaded
                        val frac = if (totalBytes > 0L) {
                            (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0.05f, 0.99f)
                        } else {
                            null
                        }
                        val pct = frac?.let { " (${(it * 100).toInt()}%)" }.orEmpty()
                        onProgress("AICore downloading ${profile.shortLabel}$pct…", frac)
                    }
                    DownloadStatus.DownloadCompleted -> {
                        onProgress("AICore download complete — warming up…", 1f)
                    }
                    is DownloadStatus.DownloadFailed -> {
                        failure = status.e
                    }
                }
            }
            val err = failure
            if (err != null) {
                val msg = if (err is GenAiException) {
                    AiCoreDiagnostics.formatGenAiError(err.errorCode, err.message)
                } else {
                    err.message ?: err.javaClass.simpleName
                }
                Result.failure(IllegalStateException(msg, err))
            } else {
                Result.success(Unit)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ge: GenAiException) {
            Result.failure(
                IllegalStateException(AiCoreDiagnostics.formatGenAiError(ge.errorCode, ge.message), ge),
            )
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { client.close() }
        }
    }

    /**
     * Activates and warms up [profile] on AICore. If the profile is `DOWNLOADABLE`, triggers
     * system AICore download automatically before warming up.
     */
    suspend fun activate(
        profile: AiCoreProfile,
        onProgress: (message: String, progress: Float?) -> Unit,
    ): Result<AiCoreProfileProbe> = withContext(Dispatchers.IO) {
        close()
        val (installed, enabled, _) = inspectAiCorePackage()
        if (!installed || !enabled) {
            return@withContext Result.failure(
                IllegalStateException("Android System AICore is not available on this device. Use a standalone .litertlm model instead."),
            )
        }
        val client = try {
            createClient(profile)
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        }

        try {
            onProgress("Checking AICore for ${profile.shortLabel}…", 0.15f)
            var status = client.checkStatus()
            if (status == FeatureStatus.DOWNLOADABLE || status == FeatureStatus.DOWNLOADING) {
                var totalBytes = -1L
                var downloadError: GenAiException? = null
                client.download().collect { dl ->
                    when (dl) {
                        is DownloadStatus.DownloadStarted -> {
                            totalBytes = dl.bytesToDownload
                            onProgress("AICore downloading ${profile.shortLabel}…", 0.2f)
                        }
                        is DownloadStatus.DownloadProgress -> {
                            val frac = if (totalBytes > 0L) {
                                0.2f + 0.6f * (dl.totalBytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            } else {
                                null
                            }
                            val pct = if (totalBytes > 0L) {
                                " (${((dl.totalBytesDownloaded * 100L) / totalBytes).coerceIn(0, 100)}%)"
                            } else {
                                ""
                            }
                            onProgress("AICore downloading ${profile.shortLabel}$pct…", frac)
                        }
                        DownloadStatus.DownloadCompleted -> {
                            onProgress("AICore download complete…", 0.85f)
                        }
                        is DownloadStatus.DownloadFailed -> {
                            downloadError = dl.e
                        }
                    }
                }
                downloadError?.let { ge ->
                    runCatching { client.close() }
                    return@withContext Result.failure(
                        IllegalStateException(AiCoreDiagnostics.formatGenAiError(ge.errorCode, ge.message), ge),
                    )
                }
                status = client.checkStatus()
            }

            if (status != FeatureStatus.AVAILABLE) {
                runCatching { client.close() }
                val hint = if (profile.isPreview) {
                    "${profile.displayName} is not active in AICore yet. Check the Setup Checklist in Vault (Developer options → AICore Settings → Preview), or use a .litertlm model."
                } else {
                    "${profile.displayName} is unavailable on this device via AICore. Use a .litertlm model below."
                }
                return@withContext Result.failure(IllegalStateException(hint))
            }

            onProgress("Warming up ${profile.shortLabel} on Tensor NPU…", 0.9f)
            runCatching { client.warmup() }

            val baseName = runCatching { client.getBaseModelName() }.getOrNull()?.takeIf { it.isNotBlank() }
            val features = runCatching { client.getAvailableFeatures() }.getOrDefault(emptyList())
            val hasTools = Feature.FUNCTION_CALLING in features
            val hasSysPrompt = Feature.SYSTEM_PROMPT in features
            val hasCaching = Feature.PREFIX_CACHING in features
            val limit = runCatching { client.getTokenLimit() }.getOrNull()
                ?.takeIf { it > 0 }
                ?: DEFAULT_TOKEN_LIMIT

            synchronized(lock) {
                activeModel = client
                activeProfile = profile
                activeBaseModelName = baseName
                supportsFunctionCalling = hasTools
                supportsSystemPrompt = hasSysPrompt
                supportsPrefixCaching = hasCaching
                modelTokenLimit = limit
                completedTurns.clear()
                currentSessionId = newSessionId()
                conversationEpoch++
            }

            Log.i(
                TAG,
                "Activated ${profile.shortLabel}: base=$baseName tools=$hasTools sysPrompt=$hasSysPrompt prefixCache=$hasCaching tokenLimit=$limit",
            )

            val probe = AiCoreProfileProbe(
                profile = profile,
                featureStatus = FeatureStatus.AVAILABLE,
                baseModelName = baseName,
                supportsFunctionCalling = hasTools,
                supportsSystemPrompt = hasSysPrompt,
            )
            Result.success(probe)
        } catch (ce: CancellationException) {
            runCatching { client.close() }
            throw ce
        } catch (ge: GenAiException) {
            runCatching { client.close() }
            Result.failure(
                IllegalStateException(AiCoreDiagnostics.formatGenAiError(ge.errorCode, ge.message), ge),
            )
        } catch (t: Throwable) {
            runCatching { client.close() }
            Result.failure(t)
        }
    }

    val isActive: Boolean
        get() = activeModel != null

    fun newConversation() {
        val modelToClear = synchronized(lock) {
            completedTurns.clear()
            currentSessionId = newSessionId()
            conversationEpoch++
            activeModel
        }
        if (modelToClear != null && supportsPrefixCaching) {
            maintenanceScope.launch {
                runCatching { modelToClear.clearImplicitCaches() }
            }
        }
    }

    fun onSystemPromptChanged() {
        val modelToClear = synchronized(lock) {
            currentSessionId = newSessionId()
            activeModel
        }
        if (modelToClear != null && supportsPrefixCaching) {
            maintenanceScope.launch {
                runCatching { modelToClear.clearImplicitCaches() }
            }
        }
    }

    fun cancelActiveGeneration() {
        activeGenerationJob.getAndSet(null)?.cancel()
    }

    /**
     * Runs an isolated, tool-free one-shot prompt (e.g. starter suggestion brainstorming)
     * without touching [completedTurns], KV session state, or wiki tools.
     */
    suspend fun sendOneShot(prompt: String): Result<String> = withContext(Dispatchers.IO) {
        val model = synchronized(lock) { activeModel }
            ?: return@withContext Result.failure(IllegalStateException("AICore model is not loaded."))
        generationMutex.withLock {
            if (synchronized(lock) { activeModel !== model }) {
                return@withLock Result.failure(IllegalStateException("AICore model changed."))
            }
            try {
                val request = GenerateContentRequest.Builder(
                    Content.Builder().role(Content.Role.USER).text(prompt).build(),
                ).apply {
                    temperature = 0.7f
                    topK = 40
                    enableThinking = false
                }.build()
                val filter = GemmaControlTokenFilter()
                val out = StringBuilder()
                model.generateContentStream(request).collect { response ->
                    val raw = response.candidates.firstOrNull()?.text.orEmpty()
                    if (raw.isNotEmpty()) {
                        out.append(filter.feed(raw))
                    }
                }
                out.append(filter.flush())
                Result.success(out.toString().trim())
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    /**
     * Streams a multi-turn response from AICore, running automatic wiki tool rounds when the model
     * emits [FunctionCall]s. Uses `sessionId` + `PromptPrefix` caching for faster multi-round RAG,
     * detects cross-round duplicate tool calls, and guarantees a final synthesis pass if the tool
     * budget is reached.
     */
    fun sendMessage(
        text: String,
        onMetrics: (Metrics) -> Unit,
    ): Flow<ChatChunk> = flow {
        val myJob = currentCoroutineContext()[Job]
        activeGenerationJob.set(myJob)
        try {
            generationMutex.withLock {
                val snapshot = synchronized(lock) {
                    val m = activeModel ?: return@synchronized null
                    trimHistoryLocked(reserveChars = text.length + RESERVE_TURN_CHARS)
                    TurnContext(
                        model = m,
                        epoch = conversationEpoch,
                        sessionId = currentSessionId,
                        history = buildHistoryContentsLocked(),
                        systemPrompt = systemPromptProvider(),
                        hasSysPrompt = supportsSystemPrompt,
                        hasTools = supportsFunctionCalling,
                        hasPrefixCaching = supportsPrefixCaching,
                    )
                }
                if (snapshot == null) {
                    emit(ChatChunk.Error("AICore model is not loaded."))
                    return@withLock
                }

                val startNanos = System.nanoTime()
                var firstTokenNanos = 0L
                var totalChars = 0
                var emittedAnyVisibleText = false

                // If the AICore profile does not advertise SYSTEM_PROMPT, inject the active system
                // prompt into the first user turn so RAG, citation, and tone rules are never dropped.
                val effectiveUserText = if (!snapshot.hasSysPrompt && snapshot.history.isEmpty()) {
                    "${snapshot.systemPrompt}\n\nUser question:\n$text"
                } else {
                    text
                }
                val userTurn = Content.Builder()
                    .role(Content.Role.USER)
                    .text(effectiveUserText)
                    .build()

                val workingHistory = ArrayList<Content>(snapshot.history.size + 6).apply {
                    addAll(snapshot.history)
                    add(userTurn)
                }

                val toolDeclarations = if (snapshot.hasTools) buildWikiToolDeclarations() else emptyList()
                val toolEngine = toolEngineProvider()
                val seenCallsAcrossRounds = HashSet<String>()

                try {
                    var round = 0
                    var totalToolCalls = 0
                    var needsFinalSynthesisPass = false
                    val accumulatedVisibleAnswer = StringBuilder()

                    while (round < MAX_TOOL_ROUNDS) {
                        round++
                        if (synchronized(lock) { activeModel !== snapshot.model || conversationEpoch != snapshot.epoch }) {
                            emit(ChatChunk.Error("AICore model or conversation was reset."))
                            return@withLock
                        }

                        val allowToolsThisRound = !needsFinalSynthesisPass &&
                            toolDeclarations.isNotEmpty() &&
                            totalToolCalls < MAX_TOOL_CALLS_PER_TURN

                        val requestBuilder = buildRequest(
                            workingHistory = workingHistory,
                            snapshot = snapshot,
                            tools = if (allowToolsThisRound) toolDeclarations else emptyList(),
                        )

                        val roundText = StringBuilder()
                        val roundCalls = ArrayList<FunctionCall>()
                        val seenInRound = HashSet<String>()
                        val tokenFilter = GemmaControlTokenFilter()
                        var lastFinishReason: Int? = null

                        snapshot.model.generateContentStream(requestBuilder.build()).collect { response ->
                            val candidate = response.candidates.firstOrNull() ?: return@collect
                            candidate.finishReason?.let { lastFinishReason = it }
                            val calls = candidate.functionCalls
                            if (allowToolsThisRound && !calls.isNullOrEmpty()) {
                                for (call in calls) {
                                    val key = "${call.id.orEmpty()}|${call.name}|${call.arguments}"
                                    if (seenInRound.add(key)) {
                                        roundCalls.add(call)
                                    }
                                }
                            }
                            val rawDelta = candidate.text
                            if (!rawDelta.isNullOrEmpty()) {
                                val delta = tokenFilter.feed(rawDelta)
                                if (delta.isNotEmpty()) {
                                    val prefix = if (emittedAnyVisibleText && roundText.isEmpty()) "\n\n" else ""
                                    val piece = prefix + delta
                                    val now = System.nanoTime()
                                    if (firstTokenNanos == 0L) firstTokenNanos = now
                                    roundText.append(delta)
                                    accumulatedVisibleAnswer.append(piece)
                                    emittedAnyVisibleText = true
                                    totalChars += piece.length
                                    onMetrics(
                                        LlmManager.computeEstimatedMetrics(
                                            startTimeNanos = startNanos,
                                            firstTokenNanos = firstTokenNanos,
                                            endTimeNanos = now,
                                            totalChars = totalChars,
                                        ),
                                    )
                                    emit(ChatChunk.Delta(piece))
                                }
                            }
                        }

                        val tail = tokenFilter.flush()
                        if (tail.isNotEmpty()) {
                            val prefix = if (emittedAnyVisibleText && roundText.isEmpty()) "\n\n" else ""
                            val piece = prefix + tail
                            val now = System.nanoTime()
                            if (firstTokenNanos == 0L) firstTokenNanos = now
                            roundText.append(tail)
                            accumulatedVisibleAnswer.append(piece)
                            emittedAnyVisibleText = true
                            totalChars += piece.length
                            emit(ChatChunk.Delta(piece))
                        }

                        if (roundCalls.isNotEmpty()) {
                            val remainingBudget = (MAX_TOOL_CALLS_PER_TURN - totalToolCalls).coerceAtLeast(0)
                            val boundedCalls = roundCalls.take(remainingBudget)
                            if (boundedCalls.isEmpty()) {
                                // Budget exhausted — force a final synthesis pass with no tools instead of blank Done.
                                needsFinalSynthesisPass = true
                                continue
                            }
                            totalToolCalls += boundedCalls.size

                            // Record the model's function call turn.
                            val modelPartsBuilder = Content.Builder().role(Content.Role.MODEL)
                            if (roundText.isNotEmpty()) {
                                modelPartsBuilder.addPart(TextPart(roundText.toString()))
                            }
                            for (call in boundedCalls) {
                                modelPartsBuilder.addPart(FunctionCallPart(call))
                            }
                            workingHistory.add(modelPartsBuilder.build())

                            // Execute each requested wiki tool locally via WikiToolEngine (with duplicate-call guard).
                            val responseBuilder = Content.Builder().role(Content.Role.USER)
                            boundedCalls.forEachIndexed { idx, call ->
                                val sig = "${call.name}|${call.arguments}"
                                val jsonResult = if (seenCallsAcrossRounds.add(sig)) {
                                    executeToolCall(toolEngine, call)
                                } else {
                                    JSONObject()
                                        .put("note", "Already fetched with the same arguments earlier in this turn. Synthesize your final answer from the data already retrieved, or try a different query/section.")
                                        .toString()
                                }
                                val callId = call.id?.takeIf { it.isNotBlank() } ?: "${call.name}_${round}_$idx"
                                responseBuilder.addPart(
                                    FunctionResponsePart(
                                        id = callId,
                                        name = call.name,
                                        response = mapOf("result" to jsonResult),
                                    ),
                                )
                            }
                            workingHistory.add(responseBuilder.build())

                            // If the next round is the last allowed round or tool budget is now full,
                            // switch to a no-tools synthesis pass so the user always receives a final answer.
                            if (round >= MAX_TOOL_ROUNDS - 1 || totalToolCalls >= MAX_TOOL_CALLS_PER_TURN) {
                                needsFinalSynthesisPass = true
                            }
                            continue
                        }

                        // Final text answer — commit only the compact (user, finalModel) turn pair atomically
                        // if this conversation hasn't been cleared/switched mid-turn.
                        val finalText = accumulatedVisibleAnswer.toString().trim()
                        if (finalText.isNotEmpty()) {
                            commitCompletedTurn(
                                epoch = snapshot.epoch,
                                model = snapshot.model,
                                userTurn = Content.Builder().role(Content.Role.USER).text(text).build(),
                                modelTurn = Content.Builder().role(Content.Role.MODEL).text(finalText).build(),
                                approxChars = text.length + finalText.length,
                            )
                        } else if (lastFinishReason != null && lastFinishReason != FINISH_REASON_STOP) {
                            emit(
                                ChatChunk.Error(
                                    "AICore stopped without output (finishReason=$lastFinishReason). Try rephrasing or switch to a standalone .litertlm model.",
                                ),
                            )
                            return@withLock
                        }

                        val endNanos = System.nanoTime()
                        if (totalChars > 0) {
                            onMetrics(
                                LlmManager.computeEstimatedMetrics(
                                    startTimeNanos = startNanos,
                                    firstTokenNanos = firstTokenNanos,
                                    endTimeNanos = endNanos,
                                    totalChars = totalChars,
                                ),
                            )
                        }
                        emit(ChatChunk.Done)
                        return@withLock
                    }

                    // Safety fallback if loop exited without emitting Done.
                    emit(ChatChunk.Done)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ge: GenAiException) {
                    Log.w(TAG, "AICore generation error code=${ge.errorCode} aicoreCode=${ge.aiCoreErrorCode}", ge)
                    emit(ChatChunk.Error(AiCoreDiagnostics.formatGenAiError(ge.errorCode, ge.message), ge))
                } catch (t: Throwable) {
                    Log.w(TAG, "AICore generation failed", t)
                    emit(ChatChunk.Error(LlmManager.shortErrorMessage(t), t))
                }
            }
        } finally {
            activeGenerationJob.compareAndSet(myJob, null)
        }
    }.flowOn(Dispatchers.IO)

    override fun close() {
        cancelActiveGeneration()
        val toClose = synchronized(lock) {
            val existing = activeModel
            activeModel = null
            activeProfile = null
            activeBaseModelName = null
            supportsFunctionCalling = false
            supportsPrefixCaching = false
            completedTurns.clear()
            conversationEpoch++
            existing
        }
        runCatching { toClose?.close() }
    }

    private data class TurnContext(
        val model: GenerativeModel,
        val epoch: Long,
        val sessionId: String,
        val history: List<Content>,
        val systemPrompt: String,
        val hasSysPrompt: Boolean,
        val hasTools: Boolean,
        val hasPrefixCaching: Boolean,
    )

    private fun buildRequest(
        workingHistory: List<Content>,
        snapshot: TurnContext,
        tools: List<FunctionDeclaration>,
    ): GenerateContentRequest.Builder = GenerateContentRequest.Builder(workingHistory).apply {
        if (snapshot.hasSysPrompt) {
            systemInstruction = SystemInstruction(snapshot.systemPrompt)
        }
        sessionId = snapshot.sessionId
        if (snapshot.hasPrefixCaching && snapshot.hasSysPrompt) {
            promptPrefix = PromptPrefix(true, tools.isNotEmpty())
        }
        temperature = 0.6f
        topK = 40
        if (tools.isNotEmpty()) {
            setTools(tools)
        }
    }

    private fun commitCompletedTurn(
        epoch: Long,
        model: GenerativeModel,
        userTurn: Content,
        modelTurn: Content,
        approxChars: Int,
    ) {
        synchronized(lock) {
            if (activeModel !== model || conversationEpoch != epoch) return
            completedTurns.addLast(CompletedTurn(user = userTurn, model = modelTurn, approxChars = approxChars))
            trimHistoryLocked(reserveChars = 0)
        }
    }

    private fun buildHistoryContentsLocked(): List<Content> {
        val result = ArrayList<Content>(completedTurns.size * 2)
        for (turn in completedTurns) {
            result.add(turn.user)
            result.add(turn.model)
        }
        return result
    }

    private fun trimHistoryLocked(reserveChars: Int) {
        // Reserve ~70% of the model token window for system prompt + tool payloads + response,
        // keeping completed turns atomic (always dropping whole USER+MODEL pairs).
        val maxHistoryChars = ((modelTokenLimit * CHARS_PER_TOKEN_ESTIMATE * 0.45).toInt())
            .coerceIn(MIN_HISTORY_CHARS, MAX_HISTORY_CHARS)
        var totalChars = completedTurns.sumOf { it.approxChars }
        while (completedTurns.size > MAX_COMPLETED_TURNS ||
            (completedTurns.isNotEmpty() && totalChars + reserveChars > maxHistoryChars)
        ) {
            val dropped = completedTurns.removeFirst()
            totalChars -= dropped.approxChars
        }
    }

    private suspend fun probeSingleProfile(profile: AiCoreProfile): AiCoreProfileProbe {
        val client = try {
            createClient(profile)
        } catch (t: Throwable) {
            return AiCoreProfileProbe(
                profile = profile,
                featureStatus = FeatureStatus.UNAVAILABLE,
                errorMessage = t.message ?: t.javaClass.simpleName,
            )
        }
        return try {
            val status = client.checkStatus()
            val baseName = if (status == FeatureStatus.AVAILABLE) {
                runCatching { client.getBaseModelName() }.getOrNull()?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val features = if (status == FeatureStatus.AVAILABLE) {
                runCatching { client.getAvailableFeatures() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val hasTools = Feature.FUNCTION_CALLING in features
            val hasSysPrompt = Feature.SYSTEM_PROMPT in features
            AiCoreProfileProbe(
                profile = profile,
                featureStatus = status,
                baseModelName = baseName,
                supportsFunctionCalling = hasTools,
                supportsSystemPrompt = hasSysPrompt,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ge: GenAiException) {
            AiCoreProfileProbe(
                profile = profile,
                featureStatus = FeatureStatus.UNAVAILABLE,
                errorCode = ge.errorCode,
                errorMessage = ge.message,
            )
        } catch (t: Throwable) {
            AiCoreProfileProbe(
                profile = profile,
                featureStatus = FeatureStatus.UNAVAILABLE,
                errorMessage = t.message ?: t.javaClass.simpleName,
            )
        } finally {
            runCatching { client.close() }
        }
    }

    private fun createClient(profile: AiCoreProfile): GenerativeModel {
        ensureMlKitInitialized()
        val stage = if (profile.isPreview) ModelReleaseStage.PREVIEW else ModelReleaseStage.STABLE
        val pref = if (profile.isFull) ModelPreference.FULL else ModelPreference.FAST
        val config = generationConfig {
            modelConfig = modelConfig {
                releaseStage = stage
                preference = pref
            }
        }
        return Generation.getClient(config)
    }

    /**
     * Lazily initializes ML Kit ONLY after [inspectAiCorePackage] confirmed Android System AICore
     * is installed and enabled. Because `MlKitInitProvider` is removed from the manifest, ML Kit
     * never initializes at startup or runs at all on GrapheneOS / non-Google devices.
     */
    private fun ensureMlKitInitialized() {
        if (mlKitInitialized) return
        synchronized(mlKitInitLock) {
            if (!mlKitInitialized) {
                runCatching { MlKitContext.initializeIfNeeded(appContext) }
                mlKitInitialized = true
            }
        }
    }

    private fun inspectAiCorePackage(): Triple<Boolean, Boolean, String?> {
        return try {
            val pm = appContext.packageManager
            val pkg = pm.getPackageInfo(AiCoreDiagnostics.AICORE_PACKAGE_NAME, 0)
            val enabled = pkg.applicationInfo?.enabled ?: true
            Triple(true, enabled, pkg.versionName)
        } catch (_: PackageManager.NameNotFoundException) {
            Triple(false, false, null)
        } catch (_: Throwable) {
            Triple(false, false, null)
        }
    }

    private fun newSessionId(): String = "wikiedge-${UUID.randomUUID()}"

    companion object {
        private const val TAG = "AiCoreEngine"
        private val mlKitInitLock = Any()
        @Volatile
        private var mlKitInitialized: Boolean = false
        private const val MAX_TOOL_ROUNDS = 8
        internal const val MAX_TOOL_CALLS_PER_TURN = 12
        private const val MAX_COMPLETED_TURNS = 10
        private const val DEFAULT_TOKEN_LIMIT = 4096
        private const val CHARS_PER_TOKEN_ESTIMATE = 4
        private const val MIN_HISTORY_CHARS = 3_000
        private const val MAX_HISTORY_CHARS = 18_000
        private const val RESERVE_TURN_CHARS = 1_500
        private const val FINISH_REASON_STOP = 1

        internal fun executeToolCall(engine: WikiToolEngine, call: FunctionCall): String {
            val args = call.arguments
            return when (call.name) {
                WikiToolEngine.TOOL_SEARCH_WIKI -> {
                    val query = extractStringArg(args, "query")
                    val maxResults = extractIntArg(args, "max_results", 3)
                    engine.searchWiki(query = query, maxResults = maxResults)
                }
                WikiToolEngine.TOOL_GET_ARTICLE_OUTLINE -> {
                    val title = extractStringArg(args, "article_title")
                    val source = extractStringArg(args, "source")
                    engine.getArticleOutline(articleTitle = title, source = source)
                }
                WikiToolEngine.TOOL_READ_ARTICLE_SECTION -> {
                    val title = extractStringArg(args, "article_title")
                    val heading = extractStringArg(args, "section_heading")
                    val source = extractStringArg(args, "source")
                    val startChar = extractIntArg(args, "start_char", 0)
                    engine.readArticleSection(
                        articleTitle = title,
                        sectionHeading = heading,
                        source = source,
                        startChar = startChar,
                    )
                }
                else -> JSONObject().put("error", "Unknown tool '${call.name}'").toString()
            }
        }

        internal fun buildWikiToolDeclarations(): List<FunctionDeclaration> = listOf(
            FunctionDeclaration(
                name = WikiToolEngine.TOOL_SEARCH_WIKI,
                description = "Search every enabled offline wiki archive (e.g. WikiMed, Wikipedia). Returns JSON results_by_source: one group per archive with {title, snippet, citation}.",
                parameters = FunctionSchema(
                    type = FunctionType.OBJECT,
                    properties = mapOf(
                        "query" to FunctionSchema(
                            type = FunctionType.STRING,
                            description = "Short 1-3 word search query",
                        ),
                        "max_results" to FunctionSchema(
                            type = FunctionType.INTEGER,
                            description = "Max results per archive, default 3, max 5",
                        ),
                    ),
                    required = listOf("query"),
                ),
            ),
            FunctionDeclaration(
                name = WikiToolEngine.TOOL_GET_ARTICLE_OUTLINE,
                description = "Get an article's intro paragraph, key infobox facts, and H2/H3 section headings.",
                parameters = FunctionSchema(
                    type = FunctionType.OBJECT,
                    properties = mapOf(
                        "article_title" to FunctionSchema(
                            type = FunctionType.STRING,
                            description = "Exact article title from search_wiki",
                        ),
                        "source" to FunctionSchema(
                            type = FunctionType.STRING,
                            description = "Optional archive to read from, e.g. WikiMed or Wikipedia",
                        ),
                    ),
                    required = listOf("article_title"),
                ),
            ),
            FunctionDeclaration(
                name = WikiToolEngine.TOOL_READ_ARTICLE_SECTION,
                description = "Read the cleaned plain text of one section of an article (max ~2500 chars; pass start_char to continue if truncated).",
                parameters = FunctionSchema(
                    type = FunctionType.OBJECT,
                    properties = mapOf(
                        "article_title" to FunctionSchema(
                            type = FunctionType.STRING,
                            description = "Exact article title",
                        ),
                        "section_heading" to FunctionSchema(
                            type = FunctionType.STRING,
                            description = "Section heading from get_article_outline",
                        ),
                        "source" to FunctionSchema(
                            type = FunctionType.STRING,
                            description = "Optional archive to read from, e.g. WikiMed or Wikipedia",
                        ),
                        "start_char" to FunctionSchema(
                            type = FunctionType.INTEGER,
                            description = "Optional 0-based character offset to continue reading a truncated section",
                        ),
                    ),
                    required = listOf("article_title", "section_heading"),
                ),
            ),
        )

        private fun extractStringArg(args: Map<String, FunctionArgValue>, key: String): String {
            return when (val v = args[key]) {
                is FunctionArgValue.StringValue -> v.value
                is FunctionArgValue.IntValue -> v.value.toString()
                is FunctionArgValue.LongValue -> v.value.toString()
                is FunctionArgValue.DoubleValue -> v.value.toString()
                is FunctionArgValue.BoolValue -> v.value.toString()
                else -> ""
            }
        }

        private fun extractIntArg(args: Map<String, FunctionArgValue>, key: String, default: Int): Int {
            return when (val v = args[key]) {
                is FunctionArgValue.IntValue -> v.value
                is FunctionArgValue.LongValue -> v.value.toInt()
                is FunctionArgValue.DoubleValue -> v.value.toInt()
                is FunctionArgValue.StringValue -> v.value.trim().toIntOrNull() ?: default
                else -> default
            }
        }
    }
}
