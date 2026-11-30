package com.dom.wikiedge.llm

import android.app.ActivityManager
import android.content.Context
import com.dom.wikiedge.zim.WikiToolSet
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.BackendType
import com.google.ai.edge.litertlm.BenchmarkInfo
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LiteRtLmJniException
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.Modality
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.NpuBrand
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolChoice
import com.google.ai.edge.litertlm.tool
import android.content.SharedPreferences
import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Lifecycle state of the LiteRT-LM [Engine].
 */
sealed interface ModelState {
    data object Idle : ModelState

    data class Loading(
        val message: String,
        val progress: Float? = null,
    ) : ModelState

    data class Ready(
        val backend: String, // "NPU", "GPU", or "CPU"
        val modelPath: String,
        /** Optional explanation, e.g. why NPU or GPU was skipped. */
        val note: String? = null,
    ) : ModelState

    data class Error(
        val message: String,
        val cause: Throwable? = null,
    ) : ModelState
}

/**
 * Streaming chunks emitted by [LlmManager.sendMessage].
 */
sealed interface ChatChunk {
    data class Delta(val text: String) : ChatChunk

    data object Done : ChatChunk

    data class Error(
        val message: String,
        val cause: Throwable? = null,
    ) : ChatChunk
}

/**
 * Performance metrics for the most recent or in-progress generation turn.
 */
data class Metrics(
    val tokensPerSecond: Double = 0.0,
    val prefillTokensPerSecond: Double? = null,
    val timeToFirstTokenSec: Double? = null,
    val decodeTokenCount: Int = 0,
    val isEstimated: Boolean = false,
)

/**
 * Single-instance coordinator for LiteRT-LM [Engine] lifecycle, [Conversation] creation with
 * [WikiToolSet] automatic tool calling, streaming message generation, and tok/s metrics.
 *
 * Uses only verified APIs from `com.google.ai.edge.litertlm:litertlm-android:0.20.0`.
 */
class LlmManager(
    context: Context,
    private val wikiToolSetProvider: () -> WikiToolSet,
    private val systemPromptProvider: () -> String = { SYSTEM_PROMPT },
) : AutoCloseable {

    private val appContext: Context = context.applicationContext
    private val loadMutex = Mutex()
    private val stateLock = Any()

    private val aiCoreEngine: AiCoreEngine = AiCoreEngine(
        context = appContext,
        toolEngineProvider = { wikiToolSetProvider().engine },
        systemPromptProvider = systemPromptProvider,
    )

    @Volatile
    private var engine: Engine? = null

    @Volatile
    private var baseConversation: Conversation? = null

    @Volatile
    private var conversation: Conversation? = null

    private val _modelState = MutableStateFlow<ModelState>(ModelState.Idle)
    val modelState: StateFlow<ModelState> = _modelState.asStateFlow()

    private val _metrics = MutableStateFlow(Metrics())
    val metrics: StateFlow<Metrics> = _metrics.asStateFlow()

    /** Latch for the in-flight native generation, counted down on onDone/onError. */
    private val inFlightGeneration = AtomicReference<CountDownLatch?>(null)

    /**
     * Native-crash guard. A GPU/OpenCL delegate failure can SIGSEGV/abort the whole process,
     * which no try/catch can intercept; combined with "auto-load last model" that would crash
     * the app on every launch. We persist the backend being initialised (commit()) and clear
     * it afterwards; if it's still set at the next process start, the previous attempt killed
     * the process.
     */
    private val guardPrefs: SharedPreferences? = runCatching {
        appContext.getSharedPreferences(GUARD_PREFS, Context.MODE_PRIVATE)
    }.getOrNull()

    /** Backend ("NPU"/"GPU"/"CPU") whose initialisation killed the previous process, or null. */
    val crashedBackendLastRun: String? = runCatching {
        val prefs = guardPrefs ?: return@runCatching null
        val pending = prefs.getString(KEY_PENDING_BACKEND, null)
        if (pending != null) {
            val editor = prefs.edit().remove(KEY_PENDING_BACKEND)
            if (pending == BACKEND_NPU) editor.putBoolean(KEY_NPU_DISABLED, true)
            if (pending == BACKEND_GPU) editor.putBoolean(KEY_GPU_DISABLED, true)
            editor.commit()
        }
        pending
    }.getOrNull()

    /** True when NPU was disabled after a native crash during NPU init. */
    val isNpuDisabled: Boolean
        get() = guardPrefs?.getBoolean(KEY_NPU_DISABLED, false) ?: false

    /** Re-enable the NPU attempt on the next [loadModel]. */
    fun resetNpuDisabled() {
        runCatching { guardPrefs?.edit()?.remove(KEY_NPU_DISABLED)?.apply() }
    }

    /** True when GPU was disabled after a native crash during GPU init. */
    val isGpuDisabled: Boolean
        get() = guardPrefs?.getBoolean(KEY_GPU_DISABLED, false) ?: false

    /** Re-enable the GPU attempt on the next [loadModel]. */
    fun resetGpuDisabled() {
        runCatching { guardPrefs?.edit()?.remove(KEY_GPU_DISABLED)?.apply() }
    }

    private fun markPendingBackend(backend: String?) {
        runCatching {
            val editor = guardPrefs?.edit() ?: return
            if (backend == null) editor.remove(KEY_PENDING_BACKEND) else editor.putString(KEY_PENDING_BACKEND, backend)
            editor.commit() // synchronous on purpose: must hit disk before native init
        }
    }

    /**
     * Initializes the LiteRT-LM [Engine] on [Dispatchers.IO].
     *
     * Verifies the model file is present and readable, inspects NPU metadata, and attempts
     * [Backend.NPU] / [Backend.GOOGLE_TENSOR] (when supported and not crash-disabled), then
     * [Backend.GPU], and finally falls back to [Backend.CPU] on any initialization error
     * (including [LiteRtLmJniException] and [OutOfMemoryError]).
     */
    suspend fun loadModel(path: String) = loadMutex.withLock {
        withContext(Dispatchers.IO) {
            val validationError = validateModelFile(path)
            if (validationError != null) {
                _modelState.value = ModelState.Error(validationError)
                return@withContext
            }

            closeResourcesLocked()
            _metrics.value = Metrics()
            _modelState.value = ModelState.Loading(
                message = "Preparing model cache...",
                progress = 0.1f,
            )

            enableBenchmarkFlagSafely()

            val cacheDir = appContext.cacheDir.apply { mkdirs() }.absolutePath
            val supportsNpu = detectNpuSupport(path)
            val npuDisabled = isNpuDisabled
            val gpuDisabled = isGpuDisabled
            val plannedBackends = planBackendOrder(
                supportsNpu = supportsNpu,
                npuDisabled = npuDisabled,
                gpuDisabled = gpuDisabled,
            )
            val fallbackNotes = mutableListOf<String>()

            // 1. Try Tensor NPU backend first when the model targets NPU (unless crash-disabled).
            if (BACKEND_NPU in plannedBackends) {
                _modelState.value = ModelState.Loading(
                    message = "Loading model on NPU (Tensor TPU)...",
                    progress = 0.2f,
                )
                markPendingBackend(BACKEND_NPU)
                val nativeLibDir: String? = appContext.applicationInfo.nativeLibraryDir
                val npuCandidates = buildList {
                    if (!nativeLibDir.isNullOrEmpty()) {
                        add("NPU(nativeLibraryDir)" to Backend.NPU(nativeLibDir))
                    }
                    add("NPU(\"\")" to Backend.NPU(""))
                    add("GOOGLE_TENSOR" to Backend.GOOGLE_TENSOR())
                }
                var lastNpuError: Throwable? = null
                for ((label, candidateBackend) in npuCandidates) {
                    try {
                        val npuEngine = createAndInitializeEngine(
                            modelPath = path,
                            backend = candidateBackend,
                            cacheDir = cacheDir,
                        )
                        markPendingBackend(null)
                        synchronized(stateLock) {
                            engine = npuEngine
                        }
                        Log.i(TAG, "Loaded model on $BACKEND_NPU via $label")
                        _modelState.value = ModelState.Ready(
                            backend = BACKEND_NPU,
                            modelPath = path,
                        )
                        return@withContext
                    } catch (ce: CancellationException) {
                        markPendingBackend(null)
                        resetStateIfUnloaded()
                        throw ce
                    } catch (e: LiteRtLmJniException) {
                        lastNpuError = e
                        Log.w(TAG, "NPU init attempt $label failed", e)
                    } catch (oom: OutOfMemoryError) {
                        lastNpuError = oom
                        Log.w(TAG, "NPU init attempt $label ran out of memory", oom)
                    } catch (t: Throwable) {
                        lastNpuError = t
                        Log.w(TAG, "NPU init attempt $label failed", t)
                    }
                }
                markPendingBackend(null)
                val npuReason = lastNpuError?.let { shortErrorMessage(it) } ?: "unknown error"
                fallbackNotes += "NPU: $npuReason"
                Log.w(TAG, "NPU init failed, falling back to GPU/CPU", lastNpuError)
                // Give native NPU allocations a chance to be reclaimed before GPU/CPU init.
                System.gc()
            } else if (supportsNpu && npuDisabled) {
                fallbackNotes += "NPU: skipped: NPU init crashed the app previously"
            }

            // 2. Try GPU backend (unless a previous GPU init crashed the process).
            if (BACKEND_GPU in plannedBackends) {
                _modelState.value = ModelState.Loading(
                    message = if (fallbackNotes.isEmpty()) {
                        "Loading model on GPU..."
                    } else {
                        "NPU unavailable. Loading model on GPU..."
                    },
                    progress = 0.4f,
                )
                markPendingBackend(BACKEND_GPU)
                val gpuError: Throwable = try {
                    val gpuEngine = createAndInitializeEngine(
                        modelPath = path,
                        backend = Backend.GPU(),
                        cacheDir = cacheDir,
                    )
                    markPendingBackend(null)
                    synchronized(stateLock) {
                        engine = gpuEngine
                    }
                    _modelState.value = ModelState.Ready(
                        backend = BACKEND_GPU,
                        modelPath = path,
                        note = fallbackNotes.joinToString("; ").ifEmpty { null },
                    )
                    return@withContext
                } catch (ce: CancellationException) {
                    markPendingBackend(null)
                    resetStateIfUnloaded()
                    throw ce
                } catch (e: LiteRtLmJniException) {
                    e
                } catch (oom: OutOfMemoryError) {
                    oom
                } catch (t: Throwable) {
                    t
                }
                markPendingBackend(null)
                val gpuReason = shortErrorMessage(gpuError)
                fallbackNotes += "GPU: $gpuReason"
                Log.w(TAG, "GPU init failed, falling back to CPU", gpuError)
                // Give the native GPU allocations a chance to be reclaimed before CPU init.
                System.gc()
            } else {
                fallbackNotes += "GPU: skipped: GPU init crashed the app previously"
            }

            // 3. Fall back to CPU backend.
            val fallbackSummary = fallbackNotes.joinToString("; ")
            _modelState.value = ModelState.Loading(
                message = if (fallbackSummary.isNotEmpty()) {
                    "Falling back to CPU ($fallbackSummary)..."
                } else {
                    "Loading model on CPU..."
                },
                progress = 0.7f,
            )
            markPendingBackend(BACKEND_CPU)
            try {
                val cpuEngine = createAndInitializeEngine(
                    modelPath = path,
                    backend = Backend.CPU(),
                    cacheDir = cacheDir,
                )
                markPendingBackend(null)
                synchronized(stateLock) {
                    engine = cpuEngine
                }
                _modelState.value = ModelState.Ready(
                    backend = BACKEND_CPU,
                    modelPath = path,
                    note = fallbackSummary.ifEmpty { null },
                )
            } catch (ce: CancellationException) {
                markPendingBackend(null)
                resetStateIfUnloaded()
                throw ce
            } catch (e: LiteRtLmJniException) {
                markPendingBackend(null)
                val detail = (fallbackNotes + "CPU: ${shortErrorMessage(e)}").joinToString("; ")
                _modelState.value = ModelState.Error(
                    message = "Failed to load model. $detail",
                    cause = e,
                )
            } catch (oom: OutOfMemoryError) {
                markPendingBackend(null)
                val detail = (fallbackNotes + "CPU: ${shortErrorMessage(oom)}").joinToString("; ")
                _modelState.value = ModelState.Error(
                    message = "Out of memory loading model ($detail)",
                    cause = oom,
                )
            } catch (t: Throwable) {
                markPendingBackend(null)
                val detail = (fallbackNotes + "CPU: ${shortErrorMessage(t)}").joinToString("; ")
                _modelState.value = ModelState.Error(
                    message = "Failed to load model. $detail",
                    cause = t,
                )
            }
        }
    }

    /** Probes Android System AICore and all Gemini Nano profiles live on [Dispatchers.IO]. */
    suspend fun probeAiCoreReadiness(): AiCoreReadinessSnapshot = aiCoreEngine.probeReadiness()

    /**
     * Activates an on-device Android AICore model (e.g. Gemini Nano 4 Full / Gemma 4 E4B) on the
     * Tensor NPU with zero extra app storage. Triggers system AICore download automatically if
     * the profile is in `DOWNLOADABLE` state.
     */
    suspend fun loadAiCore(profile: AiCoreProfile) = loadMutex.withLock {
        withContext(Dispatchers.IO) {
            closeResourcesLocked()
            _metrics.value = Metrics()
            _modelState.value = ModelState.Loading(
                message = "Connecting to Android AICore (${profile.shortLabel})…",
                progress = 0.1f,
            )

            try {
                val result = aiCoreEngine.activate(profile) { msg, prog ->
                    _modelState.value = ModelState.Loading(message = msg, progress = prog)
                }
                val probe = result.getOrNull()
                if (probe != null) {
                    val noteParts = buildList {
                        probe.baseModelName?.let { add(it) }
                        if (probe.supportsFunctionCalling) {
                            add("native wiki tools verified")
                        } else {
                            add("prompt-only mode (tools not reported)")
                        }
                    }
                    _modelState.value = ModelState.Ready(
                        backend = BACKEND_AICORE,
                        modelPath = AiCoreDiagnostics.modelPathFor(profile),
                        note = noteParts.joinToString(" · ").ifEmpty { null },
                    )
                } else {
                    val err = result.exceptionOrNull()
                    _modelState.value = ModelState.Error(
                        message = err?.message ?: "Could not activate ${profile.displayName} via AICore.",
                        cause = err,
                    )
                }
            } catch (ce: CancellationException) {
                resetStateIfUnloaded()
                throw ce
            } catch (t: Throwable) {
                _modelState.value = ModelState.Error(
                    message = "AICore activation failed: ${shortErrorMessage(t)}",
                    cause = t,
                )
            }
        }
    }

    /**
     * Closes any active [Conversation] and creates a fresh one configured with [SYSTEM_PROMPT],
     * [WikiToolSet] via `com.google.ai.edge.litertlm.tool(...)`, automatic tool calling enabled,
     * and a balanced [SamplerConfig]. When Android AICore is active, clears its conversation
     * history and returns `null`.
     *
     * @throws IllegalStateException if no model is currently loaded.
     */
    fun newConversation(): Conversation? = synchronized(stateLock) {
        if (aiCoreEngine.isActive) {
            aiCoreEngine.newConversation()
            _metrics.value = Metrics()
            return@synchronized null
        }
        createConversationLocked()
    }

    /**
     * Call after changing personality/system-prompt preferences so the next message immediately
     * picks up the new instructions (drops cached prefilled LiteRT-LM base conversation and
     * clears AICore implicit prefix caches).
     */
    fun onSystemPromptChanged() {
        synchronized(stateLock) {
            aiCoreEngine.onSystemPromptChanged()
            runCatching {
                baseConversation?.let { if (it.isAlive) it.close() }
            }
            baseConversation = null
            if (conversation != null) {
                cancelAndAwaitInFlightLocked(conversation)
                runCatching {
                    conversation?.let { if (it.isAlive) it.close() }
                }
                conversation = null
            }
        }
    }

    /**
     * Runs a fast, tool-free one-shot prompt (e.g. starter prompt brainstorming) on an isolated
     * conversation so it NEVER contaminates the active chat KV-cache or triggers wiki tool calls.
     */
    suspend fun sendOneShot(prompt: String): Result<String> {
        if (aiCoreEngine.isActive) {
            return aiCoreEngine.sendOneShot(prompt)
        }
        return withContext(Dispatchers.IO) {
            val activeEngine = engine
            if (activeEngine == null || !activeEngine.isInitialized()) {
                return@withContext Result.failure(IllegalStateException("Model is not loaded."))
            }
            var tempConv: Conversation? = null
            try {
                tempConv = activeEngine.createConversation(
                    ConversationConfig(
                        samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
                        automaticToolCalling = false,
                        thinkingConfig = ThinkingConfig(enableThinking = false),
                    ),
                )
                val filter = GemmaControlTokenFilter()
                val msg = tempConv.sendMessage(
                    text = prompt,
                    thinkingConfig = ThinkingConfig(enableThinking = false),
                    toolChoice = ToolChoice.None,
                )
                val raw = extractTextDelta(msg)
                val clean = (filter.feed(raw) + filter.flush()).trim()
                Result.success(clean)
            } catch (ce: CancellationException) {
                runCatching { tempConv?.cancelProcess() }
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                runCatching {
                    if (tempConv != null && tempConv.isAlive) tempConv.close()
                }
            }
        }
    }

    /**
     * Sends a user message to the active model (Android AICore or LiteRT-LM [Conversation])
     * and streams text deltas, completion, and errors as a cold [Flow] running on [Dispatchers.IO].
     *
     * Wraps `Conversation.sendMessageAsync(String, MessageCallback)` in [callbackFlow] so that
     * cancelling collection cancels native generation via [Conversation.cancelProcess].
     */
    fun sendMessage(text: String): Flow<ChatChunk> {
        if (aiCoreEngine.isActive) {
            return aiCoreEngine.sendMessage(text) { metrics ->
                _metrics.value = metrics
            }
        }
        return sendLiteRtMessage(text)
    }

    private fun sendLiteRtMessage(text: String): Flow<ChatChunk> = callbackFlow {
        val finished = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        val startTimeNanos = System.nanoTime()
        var firstTokenNanos = 0L
        var totalChars = 0
        val tokenFilter = GemmaControlTokenFilter()

        val activeConversationRef = AtomicReference<Conversation?>(null)

        val clearInFlight = {
            latch.countDown()
            inFlightGeneration.compareAndSet(latch, null)
        }

        val callback = object : MessageCallback {
            override fun onMessage(message: Message) {
                if (finished.get()) return
                val rawDelta = extractTextDelta(message)
                if (rawDelta.isEmpty()) return
                val delta = tokenFilter.feed(rawDelta)
                if (delta.isEmpty()) return

                val nowNanos = System.nanoTime()
                if (firstTokenNanos == 0L) {
                    firstTokenNanos = nowNanos
                }
                totalChars += delta.length

                _metrics.value = computeEstimatedMetrics(
                    startTimeNanos = startTimeNanos,
                    firstTokenNanos = firstTokenNanos,
                    endTimeNanos = nowNanos,
                    totalChars = totalChars,
                )

                trySend(ChatChunk.Delta(delta))
            }

            override fun onDone() {
                try {
                    if (!finished.compareAndSet(false, true)) return
                    val tail = tokenFilter.flush()
                    if (tail.isNotEmpty()) {
                        totalChars += tail.length
                        trySend(ChatChunk.Delta(tail))
                    }
                    val endTimeNanos = System.nanoTime()
                    val benchmark = activeConversationRef.get()?.let { readBenchmarkInfoSafely(it) }

                    _metrics.value = metricsFromBenchmarkOrEstimate(
                        benchmark = benchmark,
                        startTimeNanos = startTimeNanos,
                        firstTokenNanos = firstTokenNanos,
                        endTimeNanos = endTimeNanos,
                        totalChars = totalChars,
                    )

                    trySend(ChatChunk.Done)
                    close()
                } finally {
                    clearInFlight()
                }
            }

            override fun onError(throwable: Throwable) {
                try {
                    if (!finished.compareAndSet(false, true)) return
                    trySend(ChatChunk.Error(shortErrorMessage(throwable), throwable))
                    close()
                } finally {
                    clearInFlight()
                }
            }
        }

        try {
            synchronized(stateLock) {
                val existing = conversation
                val conv = if (existing != null && existing.isAlive) {
                    existing
                } else {
                    createConversationLocked()
                }
                activeConversationRef.set(conv)
                cancelAndAwaitInFlightLocked(conv)
                inFlightGeneration.set(latch)
                try {
                    conv.sendMessageAsync(text, callback)
                } catch (ce: CancellationException) {
                    finished.set(true)
                    clearInFlight()
                    runCatching {
                        if (conv.isAlive) conv.cancelProcess()
                    }
                    throw ce
                } catch (t: Throwable) {
                    clearInFlight()
                    throw t
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (finished.compareAndSet(false, true)) {
                trySend(ChatChunk.Error(shortErrorMessage(t), t))
                close()
            }
            return@callbackFlow
        }

        awaitClose {
            if (finished.compareAndSet(false, true)) {
                val conv = activeConversationRef.get()
                val cancelled = runCatching {
                    if (conv != null && conv.isAlive) {
                        conv.cancelProcess()
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)
                if (!cancelled) {
                    clearInFlight()
                }
            }
        }
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO)

    /**
     * Cancels any in-flight generation on the active engine (AICore or LiteRT-LM).
     * Never acquires [stateLock] so calling from the Main thread can never block on a native latch.
     */
    fun cancelGeneration() {
        runCatching { aiCoreEngine.cancelActiveGeneration() }
        val current = conversation
        runCatching {
            if (current != null && current.isAlive) {
                current.cancelProcess()
            }
        }
    }

    /**
     * Releases the active [Conversation] and [Engine] and resets state to [ModelState.Idle].
     * Blocking (native close + bounded wait for in-flight generation): call off the main thread,
     * or use [unloadModelAsync].
     */
    fun unloadModel() {
        closeResourcesLocked()
        _metrics.value = Metrics()
        _modelState.value = ModelState.Idle
    }

    /** Main-safe variant of [unloadModel]; serialised with [loadModel]. */
    suspend fun unloadModelAsync() = loadMutex.withLock {
        withContext(Dispatchers.IO) { unloadModel() }
    }

    override fun close() {
        unloadModel()
    }

    private fun detectNpuSupport(path: String): Boolean {
        val fromMetadata = runCatching {
            ModelInfo.from(path).use { info ->
                val backends = info.supportedBackends(Modality.TEXT)
                val brand = runCatching { info.npuBrand(Modality.TEXT) }.getOrNull()
                val soc = runCatching { info.socName(Modality.TEXT) }.getOrNull()
                val modelName = File(path).name
                Log.d(TAG, "ModelInfo($modelName): backends=$backends brand=$brand soc=$soc")
                BackendType.NPU in backends &&
                    (brand == null || brand == NpuBrand.GOOGLE_TENSOR || brand == NpuBrand.UNKNOWN)
            }
        }.onFailure { err ->
            Log.d(TAG, "ModelInfo inspection failed for ${File(path).name}; falling back to filename hint", err)
        }.getOrNull()

        return fromMetadata ?: hasTensorNpuFilenameHint(path)
    }

    private fun createAndInitializeEngine(
        modelPath: String,
        backend: Backend,
        cacheDir: String,
    ): Engine {
        val maxTokens = chooseMaxNumTokens(queryTotalRamBytes())
        val config = EngineConfig(
            modelPath = modelPath,
            backend = backend,
            maxNumTokens = maxTokens,
            cacheDir = cacheDir,
        )
        val candidate = Engine(config)
        try {
            candidate.initialize()
            return candidate
        } catch (t: Throwable) {
            runCatching {
                if (candidate.isInitialized()) {
                    candidate.close()
                }
            }
            throw t
        }
    }

    private fun queryTotalRamBytes(): Long = runCatching {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        info.totalMem
    }.getOrDefault(0L)

    private fun resetStateIfUnloaded() {
        synchronized(stateLock) {
            if (engine == null && !aiCoreEngine.isActive) {
                _modelState.value = ModelState.Idle
            }
        }
    }

    /**
     * Cancels any in-flight native generation on [existing] and waits (bounded) for LiteRT to
     * deliver onDone/onError before the caller closes the conversation/engine. Closing native
     * objects while the JNI callback thread is still decoding is a use-after-free risk.
     * Must NOT be called on the main thread; caller must hold [stateLock].
     */
    private fun cancelAndAwaitInFlightLocked(existing: Conversation?) {
        val latch = inFlightGeneration.get() ?: return
        if (latch.count == 0L) {
            inFlightGeneration.compareAndSet(latch, null)
            return
        }
        runCatching { if (existing != null && existing.isAlive) existing.cancelProcess() }
        val done = runCatching { latch.await(IN_FLIGHT_CLOSE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            .getOrDefault(false)
        if (!done) Log.w(TAG, "Generation did not stop within ${IN_FLIGHT_CLOSE_TIMEOUT_MS}ms; closing anyway")
        inFlightGeneration.compareAndSet(latch, null)
    }

    private fun createConversationLocked(): Conversation {
        val activeEngine = engine
        check(activeEngine != null && activeEngine.isInitialized()) {
            "Model is not loaded. Select and load a .litertlm model first."
        }

        cancelAndAwaitInFlightLocked(conversation)
        runCatching {
            conversation?.let { existing ->
                if (existing.isAlive) {
                    existing.close()
                }
            }
        }
        conversation = null

        val wikiToolSet = wikiToolSetProvider()
        val config = ConversationConfig(
            systemInstruction = Contents.of(systemPromptProvider()),
            tools = listOf(tool(wikiToolSet)),
            samplerConfig = defaultSamplerConfig(),
            automaticToolCalling = true,
            prefillPrefaceOnInit = true,
        )

        // Reuse a prefilled base conversation via clone() so New Chat / reset skips repeating
        // SYSTEM_PROMPT + tool-schema prefill on every new thread; fall back safely if unsupported.
        val existingBase = baseConversation
        val created = if (existingBase != null && existingBase.isAlive) {
            runCatching { existingBase.clone() }.getOrElse {
                activeEngine.createConversation(config)
            }
        } else {
            val freshBase = activeEngine.createConversation(config)
            val cloned = runCatching { freshBase.clone() }.getOrNull()
            if (cloned != null) {
                baseConversation = freshBase
                cloned
            } else {
                freshBase
            }
        }
        conversation = created
        _metrics.value = Metrics()
        return created
    }

    private fun closeResourcesLocked() {
        synchronized(stateLock) {
            cancelAndAwaitInFlightLocked(conversation)
            runCatching {
                conversation?.let { existing ->
                    if (existing.isAlive) {
                        existing.close()
                    }
                }
            }
            conversation = null

            runCatching {
                baseConversation?.let { existing ->
                    if (existing.isAlive) {
                        existing.close()
                    }
                }
            }
            baseConversation = null

            runCatching {
                engine?.let { existing ->
                    if (existing.isInitialized()) {
                        existing.close()
                    }
                }
            }
            engine = null

            runCatching { aiCoreEngine.close() }
        }
    }

    @OptIn(ExperimentalApi::class)
    private fun enableBenchmarkFlagSafely() {
        runCatching {
            ExperimentalFlags.enableBenchmark = true
        }
    }

    @OptIn(ExperimentalApi::class)
    private fun readBenchmarkInfoSafely(activeConversation: Conversation): BenchmarkInfo? {
        return runCatching {
            if (activeConversation.isAlive) activeConversation.getBenchmarkInfo() else null
        }.getOrNull()
    }

    companion object {
        const val BACKEND_AICORE = "AICore NPU"
        const val BACKEND_NPU = "NPU"
        const val BACKEND_GPU = "GPU"
        const val BACKEND_CPU = "CPU"
        private const val TAG = "LlmManager"
        private const val GUARD_PREFS = "wikiedge_llm_guard"
        private const val KEY_PENDING_BACKEND = "pending_backend_init"
        private const val KEY_NPU_DISABLED = "npu_disabled_after_crash"
        private const val KEY_GPU_DISABLED = "gpu_disabled_after_crash"
        private const val IN_FLIGHT_CLOSE_TIMEOUT_MS = 3_000L

        internal fun chooseMaxNumTokens(totalRamBytes: Long): Int {
            val gib = 1024L * 1024L * 1024L
            return when {
                totalRamBytes <= 0L -> 4096
                totalRamBytes >= (10.5 * gib).toLong() -> 8192
                totalRamBytes >= (6.8 * gib).toLong() -> 4096
                else -> 2048
            }
        }

        internal fun planBackendOrder(
            supportsNpu: Boolean,
            npuDisabled: Boolean,
            gpuDisabled: Boolean,
        ): List<String> = buildList {
            if (supportsNpu && !npuDisabled) add(BACKEND_NPU)
            if (!gpuDisabled) add(BACKEND_GPU)
            add(BACKEND_CPU)
        }

        internal fun hasTensorNpuFilenameHint(path: String): Boolean =
            File(path).name.contains("_google_tensor_", ignoreCase = true)

        fun defaultSamplerConfig(): SamplerConfig = SamplerConfig(
            topK = 40,
            topP = 0.95,
            temperature = 0.6,
        )

        internal fun validateModelFile(path: String): String? {
            if (path.isBlank()) {
                return "Model path is empty."
            }
            val file = File(path)
            if (!file.exists()) {
                return "Model file does not exist: $path"
            }
            if (!file.isFile) {
                return "Model path is not a regular file: $path"
            }
            if (!file.canRead()) {
                return "Model file is not readable: $path"
            }
            if (file.length() <= 0L) {
                return "Model file is empty (0 bytes): $path"
            }
            return null
        }

        internal fun extractTextDelta(message: Message): String {
            val parts = message.contents.contents
            if (parts.isEmpty()) return ""
            val sb = StringBuilder()
            for (content in parts) {
                if (content is Content.Text) {
                    sb.append(content.text)
                }
            }
            return sb.toString()
        }

        internal fun computeEstimatedMetrics(
            startTimeNanos: Long,
            firstTokenNanos: Long,
            endTimeNanos: Long,
            totalChars: Int,
        ): Metrics {
            val decodeStart = if (firstTokenNanos > 0L) firstTokenNanos else startTimeNanos
            val decodeElapsedSec = ((endTimeNanos - decodeStart).coerceAtLeast(1L)) / 1_000_000_000.0
            val estTokens = totalChars / 4.0
            val tokPerSec = if (estTokens > 0.0) estTokens / decodeElapsedSec else 0.0
            val ttftSec = if (firstTokenNanos > 0L) {
                ((firstTokenNanos - startTimeNanos).coerceAtLeast(0L)) / 1_000_000_000.0
            } else {
                null
            }
            return Metrics(
                tokensPerSecond = tokPerSec,
                prefillTokensPerSecond = null,
                timeToFirstTokenSec = ttftSec,
                decodeTokenCount = estTokens.toInt(),
                isEstimated = true,
            )
        }

        internal fun metricsFromValuesOrEstimate(
            decodeTokensPerSecond: Double?,
            prefillTokensPerSecond: Double?,
            timeToFirstTokenSec: Double?,
            decodeTokenCount: Int,
            startTimeNanos: Long,
            firstTokenNanos: Long,
            endTimeNanos: Long,
            totalChars: Int,
        ): Metrics {
            if (decodeTokensPerSecond != null &&
                decodeTokensPerSecond.isFinite() &&
                decodeTokensPerSecond > 0.0
            ) {
                return Metrics(
                    tokensPerSecond = decodeTokensPerSecond,
                    prefillTokensPerSecond = prefillTokensPerSecond
                        ?.takeIf { it.isFinite() && it > 0.0 },
                    timeToFirstTokenSec = timeToFirstTokenSec
                        ?.takeIf { it.isFinite() && it >= 0.0 },
                    decodeTokenCount = decodeTokenCount,
                    isEstimated = false,
                )
            }
            return computeEstimatedMetrics(
                startTimeNanos = startTimeNanos,
                firstTokenNanos = firstTokenNanos,
                endTimeNanos = endTimeNanos,
                totalChars = totalChars,
            )
        }

        internal fun metricsFromBenchmarkOrEstimate(
            benchmark: BenchmarkInfo?,
            startTimeNanos: Long,
            firstTokenNanos: Long,
            endTimeNanos: Long,
            totalChars: Int,
        ): Metrics = metricsFromValuesOrEstimate(
            decodeTokensPerSecond = benchmark?.lastDecodeTokensPerSecond,
            prefillTokensPerSecond = benchmark?.lastPrefillTokensPerSecond,
            timeToFirstTokenSec = benchmark?.timeToFirstTokenInSecond,
            decodeTokenCount = benchmark?.lastDecodeTokenCount ?: 0,
            startTimeNanos = startTimeNanos,
            firstTokenNanos = firstTokenNanos,
            endTimeNanos = endTimeNanos,
            totalChars = totalChars,
        )

        internal fun shortErrorMessage(throwable: Throwable): String {
            val msg = throwable.message?.trim()
            return if (!msg.isNullOrEmpty()) msg else throwable.javaClass.simpleName
        }
    }
}
