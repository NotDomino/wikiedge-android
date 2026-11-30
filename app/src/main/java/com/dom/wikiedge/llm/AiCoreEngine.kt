package com.dom.wikiedge.llm

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.dom.wikiedge.zim.WikiToolEngine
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
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generationConfig
import com.google.mlkit.genai.prompt.modelConfig
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * On-device Android AICore (Gemini Nano 4 E4B / E2B / Stable) engine backed by
 * `com.google.mlkit:genai-prompt:1.0.0-beta5`, with native `FunctionDeclaration` wiki tool calling
 * wired directly to [WikiToolEngine].
 */
class AiCoreEngine(
    context: Context,
    private val toolEngineProvider: () -> WikiToolEngine,
) : AutoCloseable {

    private val appContext: Context = context.applicationContext
    private val lock = Any()
    private val generationMutex = Mutex()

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

    private val conversationHistory = ArrayList<Content>()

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

            synchronized(lock) {
                activeModel = client
                activeProfile = profile
                activeBaseModelName = baseName
                supportsFunctionCalling = hasTools
                supportsSystemPrompt = hasSysPrompt
                conversationHistory.clear()
            }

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
        synchronized(lock) {
            conversationHistory.clear()
        }
    }

    /**
     * Streams a multi-turn response from AICore, running automatic wiki tool rounds when the model
     * emits [FunctionCall]s. Updates [onMetrics] with live TTFT and estimated tok/s.
     */
    fun sendMessage(
        text: String,
        onMetrics: (Metrics) -> Unit,
    ): Flow<ChatChunk> = flow {
        generationMutex.withLock {
            val model = synchronized(lock) { activeModel }
            if (model == null) {
                emit(ChatChunk.Error("AICore model is not loaded."))
                return@withLock
            }

            val startNanos = System.nanoTime()
            var firstTokenNanos = 0L
            var totalChars = 0

            val userTurn = Content.Builder()
                .role(Content.Role.USER)
                .text(text)
                .build()

            // Keep turn edits in a local working copy until the turn completes cleanly, so cancellation
            // or an AICore error never leaves an orphan USER turn that would break the next message.
            val workingHistory = synchronized(lock) {
                trimHistoryLocked()
                ArrayList(conversationHistory).apply { add(userTurn) }
            }
            val pendingCommits = ArrayList<Content>().apply { add(userTurn) }

            val toolDeclarations = if (supportsFunctionCalling) buildWikiToolDeclarations() else emptyList()
            val toolEngine = toolEngineProvider()

            try {
                var round = 0
                var totalToolCalls = 0
                while (round < MAX_TOOL_ROUNDS) {
                    round++
                    if (synchronized(lock) { activeModel !== model }) {
                        emit(ChatChunk.Error("AICore model was switched or unloaded."))
                        return@withLock
                    }
                    val requestBuilder = GenerateContentRequest.Builder(workingHistory).apply {
                        if (supportsSystemPrompt) {
                            systemInstruction = SystemInstruction(SYSTEM_PROMPT)
                        }
                        temperature = 0.6f
                        topK = 40
                        if (toolDeclarations.isNotEmpty() && totalToolCalls < MAX_TOOL_CALLS_PER_TURN) {
                            setTools(toolDeclarations)
                        }
                    }

                    val roundText = StringBuilder()
                    val roundCalls = ArrayList<FunctionCall>()
                    val seenCalls = HashSet<String>()
                    val tokenFilter = GemmaControlTokenFilter()

                    model.generateContentStream(requestBuilder.build()).collect { response ->
                        val candidate = response.candidates.firstOrNull() ?: return@collect
                        val calls = candidate.functionCalls
                        if (!calls.isNullOrEmpty()) {
                            for (call in calls) {
                                val key = "${call.id.orEmpty()}|${call.name}|${call.arguments}"
                                if (seenCalls.add(key)) {
                                    roundCalls.add(call)
                                }
                            }
                        }
                        val rawDelta = candidate.text
                        if (!rawDelta.isNullOrEmpty()) {
                            val delta = tokenFilter.feed(rawDelta)
                            if (delta.isNotEmpty()) {
                                val now = System.nanoTime()
                                if (firstTokenNanos == 0L) firstTokenNanos = now
                                roundText.append(delta)
                                totalChars += delta.length
                                onMetrics(
                                    LlmManager.computeEstimatedMetrics(
                                        startTimeNanos = startNanos,
                                        firstTokenNanos = firstTokenNanos,
                                        endTimeNanos = now,
                                        totalChars = totalChars,
                                    ),
                                )
                                emit(ChatChunk.Delta(delta))
                            }
                        }
                    }
                    val tail = tokenFilter.flush()
                    if (tail.isNotEmpty()) {
                        val now = System.nanoTime()
                        if (firstTokenNanos == 0L) firstTokenNanos = now
                        roundText.append(tail)
                        totalChars += tail.length
                        emit(ChatChunk.Delta(tail))
                    }

                    if (roundCalls.isNotEmpty()) {
                        val remainingBudget = (MAX_TOOL_CALLS_PER_TURN - totalToolCalls).coerceAtLeast(0)
                        val boundedCalls = roundCalls.take(remainingBudget)
                        if (boundedCalls.isEmpty()) {
                            emit(ChatChunk.Done)
                            return@withLock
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
                        val modelTurn = modelPartsBuilder.build()
                        workingHistory.add(modelTurn)
                        pendingCommits.add(modelTurn)

                        // Execute each requested wiki tool locally via WikiToolEngine and send back results.
                        val responseBuilder = Content.Builder().role(Content.Role.USER)
                        for (call in boundedCalls) {
                            val jsonResult = executeToolCall(toolEngine, call)
                            val callId = call.id?.takeIf { it.isNotBlank() } ?: "${call.name}_$round"
                            responseBuilder.addPart(
                                FunctionResponsePart(
                                    id = callId,
                                    name = call.name,
                                    response = mapOf("result" to jsonResult),
                                ),
                            )
                        }
                        val toolTurn = responseBuilder.build()
                        workingHistory.add(toolTurn)
                        pendingCommits.add(toolTurn)
                        continue
                    }

                    // Final text answer — commit the entire turn atomically to conversation history.
                    val finalText = roundText.toString()
                    if (finalText.isNotEmpty()) {
                        pendingCommits.add(
                            Content.Builder()
                                .role(Content.Role.MODEL)
                                .text(finalText)
                                .build(),
                        )
                        synchronized(lock) {
                            conversationHistory.addAll(pendingCommits)
                            trimHistoryLocked()
                        }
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
    }.flowOn(Dispatchers.IO)

    override fun close() {
        val toClose = synchronized(lock) {
            val existing = activeModel
            activeModel = null
            activeProfile = null
            activeBaseModelName = null
            supportsFunctionCalling = false
            conversationHistory.clear()
            existing
        }
        runCatching { toClose?.close() }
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

    private fun trimHistoryLocked() {
        // Keep history bounded to avoid AICore REQUEST_TOO_LARGE on long sessions.
        while (conversationHistory.size > MAX_HISTORY_ENTRIES) {
            conversationHistory.removeAt(0)
        }
    }

    companion object {
        private const val TAG = "AiCoreEngine"
        private const val MAX_TOOL_ROUNDS = 8
        internal const val MAX_TOOL_CALLS_PER_TURN = 12
        private const val MAX_HISTORY_ENTRIES = 24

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
                    engine.readArticleSection(articleTitle = title, sectionHeading = heading, source = source)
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
                            description = "Search query",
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
                description = "Get an article's intro paragraph and its H2/H3 section headings.",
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
                description = "Read the cleaned plain text of one section of an article (max ~2500 chars).",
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
