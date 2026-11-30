package com.dom.wikiedge.ui.onboarding

import com.dom.wikiedge.llm.AiCoreDiagnostics
import com.dom.wikiedge.llm.AiCoreProfile
import com.dom.wikiedge.llm.AiCoreProfileProbe
import com.dom.wikiedge.llm.AiCoreReadinessSnapshot
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.storage.CatalogModel
import com.dom.wikiedge.storage.DiscoveredModel
import com.dom.wikiedge.storage.StorageFilterRules

/**
 * Steps in the brand-new-user guided setup flow.
 */
enum class OnboardingStep {
    WELCOME,
    STORAGE,
    MODEL,
    KNOWLEDGE,
}

/**
 * Single clearest AI setup option recommended for the user's specific device right now.
 */
sealed interface RecommendedModelOption {
    /** A model is already loaded and ready to chat. */
    data class AlreadyActive(val displayName: String, val backend: String) : RecommendedModelOption

    /** A local `.litertlm` file was already found on device storage. */
    data class ExistingLocalFile(val model: DiscoveredModel) : RecommendedModelOption

    /** Built-in Android System AICore has a ready model with 0 GB extra app storage. */
    data class AiCoreReady(val profile: AiCoreProfile, val probe: AiCoreProfileProbe) : RecommendedModelOption

    /** Built-in Android System AICore supports downloading a model directly via the OS. */
    data class AiCoreDownloadable(val profile: AiCoreProfile, val probe: AiCoreProfileProbe) : RecommendedModelOption

    /** Built-in Android System AICore is already downloading a model in the background. */
    data class AiCoreDownloading(val profile: AiCoreProfile, val probe: AiCoreProfileProbe) : RecommendedModelOption

    /** Standalone zero-login Apache-2.0 `.litertlm` download via browser (GrapheneOS / non-AICore / universal). */
    data class BrowserDownload(val model: CatalogModel, val isTensorG5: Boolean) : RecommendedModelOption
}

/**
 * Pure-JVM recommendation and onboarding visibility logic so first-run flows are fully unit-tested.
 */
object OnboardingAdvisor {

    private const val FREE_SPACE_SAFETY_MARGIN_BYTES: Long = 512L * 1024L * 1024L // 512 MB buffer

    /**
     * Determines whether a launch should show the guided first-run setup flow.
     *
     * Shown only to genuinely new users who haven't completed or dismissed setup, have no saved
     * last model, have no active model loaded, and have no ZIMs enabled yet.
     */
    fun shouldShowOnboardingOnLaunch(
        hasCompletedInitialSetup: Boolean,
        hasDismissedOnboarding: Boolean,
        hasSavedLastModel: Boolean,
        modelState: ModelState,
        enabledZimCount: Int,
    ): Boolean {
        if (hasCompletedInitialSetup || hasDismissedOnboarding || hasSavedLastModel) return false
        if (modelState is ModelState.Ready || modelState is ModelState.Loading) return false
        if (enabledZimCount > 0) return false
        return true
    }

    /**
     * Picks the single smoothest AI model path for the current device without pushing Developer
     * Options or unavailable AICore preview profiles onto new users.
     *
     * Priority:
     * 1. Already active model.
     * 2. Existing supported `.litertlm` file already on device (zero download).
     * 3. Best `AVAILABLE` AICore profile (`NANO_4_FULL` -> `NANO_4_FAST` -> `NANO_STABLE`).
     * 4. Currently `DOWNLOADING` AICore profile.
     * 5. Best `DOWNLOADABLE` AICore profile (prefers `NANO_4_FULL` -> `NANO_4_FAST` -> `NANO_STABLE`).
     * 6. Recommended standalone `.litertlm` from [catalogModels] (Tensor G5 NPU or universal GPU/CPU).
     */
    fun recommendModelOption(
        modelState: ModelState,
        aiCoreReadiness: AiCoreReadinessSnapshot,
        discoveredModels: List<DiscoveredModel>,
        catalogModels: List<CatalogModel>,
        isTensorG5: Boolean,
    ): RecommendedModelOption {
        if (modelState is ModelState.Ready) {
            val label = AiCoreDiagnostics.profileFromModelPath(modelState.modelPath)?.displayName
                ?: modelState.modelPath.substringAfterLast('/')
            return RecommendedModelOption.AlreadyActive(displayName = label, backend = modelState.backend)
        }

        val readyAiCore = AiCoreDiagnostics.bestAvailableProfile(aiCoreReadiness)
        val localSupported = discoveredModels.firstOrNull { it.supported }

        // If a local .litertlm file is already on the phone, prefer it when AICore isn't ready;
        // if AICore IS already ready on Pixel, prefer zero-storage instant activation unless a local
        // model was specifically downloaded.
        if (localSupported != null && readyAiCore == null) {
            return RecommendedModelOption.ExistingLocalFile(localSupported)
        }

        if (readyAiCore != null) {
            return RecommendedModelOption.AiCoreReady(
                profile = readyAiCore,
                probe = aiCoreReadiness.probeFor(readyAiCore),
            )
        }

        val downloadingAiCore = AiCoreProfile.entries.firstOrNull {
            aiCoreReadiness.probeFor(it).isDownloading
        }
        if (downloadingAiCore != null) {
            return RecommendedModelOption.AiCoreDownloading(
                profile = downloadingAiCore,
                probe = aiCoreReadiness.probeFor(downloadingAiCore),
            )
        }

        val downloadableAiCore = AiCoreProfile.entries.firstOrNull {
            aiCoreReadiness.probeFor(it).isDownloadable
        }
        if (downloadableAiCore != null) {
            return RecommendedModelOption.AiCoreDownloadable(
                profile = downloadableAiCore,
                probe = aiCoreReadiness.probeFor(downloadableAiCore),
            )
        }

        val recommended = catalogModels.firstOrNull { it.recommended }
            ?: catalogModels.first()
        return RecommendedModelOption.BrowserDownload(model = recommended, isTensorG5 = isTensorG5)
    }

    /**
     * Returns true when [freeBytes] is unknown (`<= 0`) or has at least [requiredBytes] plus a
     * 512 MB safety buffer.
     */
    fun hasEnoughFreeSpace(requiredBytes: Long, freeBytes: Long): Boolean {
        if (freeBytes <= 0L || requiredBytes <= 0L) return true
        return freeBytes >= requiredBytes + FREE_SPACE_SAFETY_MARGIN_BYTES
    }

    /**
     * Formats a concise free storage pill like `"142.3 GB free"` or null when unknown.
     */
    fun formatFreeStorageLabel(freeBytes: Long): String? {
        if (freeBytes <= 0L) return null
        return "${StorageFilterRules.formatByteSize(freeBytes)} free"
    }
}
