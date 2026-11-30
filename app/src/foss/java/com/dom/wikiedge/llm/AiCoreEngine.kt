package com.dom.wikiedge.llm

import android.content.Context
import com.dom.wikiedge.zim.WikiToolEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Pure-FOSS stub for [AiCoreEngine].
 *
 * The `foss` product flavor excludes `com.google.mlkit:genai-prompt` and all Google Play Services
 * IPC dependencies completely so WikiEdge runs as a 100% standalone, Google-free APK on
 * GrapheneOS, LineageOS, and any arm64 Android 12+ device.
 */
@Suppress("UNUSED_PARAMETER")
class AiCoreEngine(
    context: Context,
    private val toolEngineProvider: () -> WikiToolEngine,
    private val systemPromptProvider: () -> String = { SYSTEM_PROMPT },
) : AutoCloseable {

    val isActive: Boolean = false

    suspend fun probeReadiness(): AiCoreReadinessSnapshot = AiCoreReadinessSnapshot(
        aicoreInstalled = false,
        aicoreVersion = null,
        aicoreEnabled = false,
        profiles = emptyMap(),
        isChecking = false,
    )

    suspend fun downloadProfile(
        profile: AiCoreProfile,
        onProgress: (message: String, progress: Float?) -> Unit,
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException(UNSUPPORTED_MESSAGE),
    )

    suspend fun activate(
        profile: AiCoreProfile,
        onProgress: (message: String, progress: Float?) -> Unit,
    ): Result<AiCoreProfileProbe> = Result.failure(
        UnsupportedOperationException(UNSUPPORTED_MESSAGE),
    )

    fun newConversation() = Unit

    fun onSystemPromptChanged() = Unit

    fun cancelActiveGeneration() = Unit

    fun sendMessage(
        text: String,
        onMetrics: (Metrics) -> Unit,
    ): Flow<ChatChunk> = flowOf(ChatChunk.Error(UNSUPPORTED_MESSAGE))

    suspend fun sendOneShot(prompt: String): Result<String> =
        Result.failure(UnsupportedOperationException(UNSUPPORTED_MESSAGE))

    override fun close() = Unit

    companion object {
        private const val UNSUPPORTED_MESSAGE =
            "This Google-free WikiEdge build uses standalone .litertlm models. Load a .litertlm model in Vault."
    }
}
