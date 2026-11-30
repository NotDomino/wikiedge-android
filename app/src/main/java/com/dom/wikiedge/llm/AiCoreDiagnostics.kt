package com.dom.wikiedge.llm

/**
 * Available Android AICore (Gemini Nano) model profiles selectable in WikiEdge.
 */
enum class AiCoreProfile(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val subtitle: String,
    val isPreview: Boolean,
    val isFull: Boolean,
) {
    NANO_4_FULL(
        id = "nano_4_full",
        displayName = "Gemini Nano 4 Full (Gemma 4 E4B)",
        shortLabel = "Nano 4 Full",
        subtitle = "Full Gemma 4 E4B on Tensor NPU · 0 GB app storage · Preview",
        isPreview = true,
        isFull = true,
    ),
    NANO_4_FAST(
        id = "nano_4_fast",
        displayName = "Gemini Nano 4 Fast (Gemma 4 E2B)",
        shortLabel = "Nano 4 Fast",
        subtitle = "Faster Gemma 4 E2B on Tensor NPU · 0 GB app storage · Preview",
        isPreview = true,
        isFull = false,
    ),
    NANO_STABLE(
        id = "nano_stable",
        displayName = "Gemini Nano (Stable)",
        shortLabel = "Nano Stable",
        subtitle = "Production AICore model · no Developer Preview required",
        isPreview = false,
        isFull = true,
    ),
}

enum class CheckStatus {
    PASS,
    ACTION_REQUIRED,
    WARNING,
    CHECKING,
    UNAVAILABLE,
}

enum class ChecklistAction {
    OPEN_DEVELOPER_OPTIONS,
    OPEN_AICORE_PLAY_STORE,
    TRIGGER_AICORE_DOWNLOAD,
    GRANT_ALL_FILES_ACCESS,
    REFRESH_CHECKS,
    OPEN_MODEL_PICKER,
    OPEN_ZIM_CATALOG,
}

data class SetupChecklistItem(
    val id: String,
    val title: String,
    val status: CheckStatus,
    val detail: String,
    val action: ChecklistAction? = null,
    val actionLabel: String? = null,
)

/**
 * Live probe result for one [AiCoreProfile].
 */
data class AiCoreProfileProbe(
    val profile: AiCoreProfile,
    /** Mirrors `com.google.mlkit.genai.common.FeatureStatus` (0=UNAVAILABLE, 1=DOWNLOADABLE, 2=DOWNLOADING, 3=AVAILABLE). */
    val featureStatus: Int = AiCoreDiagnostics.FEATURE_STATUS_UNAVAILABLE,
    val baseModelName: String? = null,
    val supportsFunctionCalling: Boolean = false,
    val supportsSystemPrompt: Boolean = false,
    val errorCode: Int? = null,
    val errorMessage: String? = null,
) {
    val isAvailable: Boolean
        get() = featureStatus == AiCoreDiagnostics.FEATURE_STATUS_AVAILABLE

    val isDownloadable: Boolean
        get() = featureStatus == AiCoreDiagnostics.FEATURE_STATUS_DOWNLOADABLE

    val isDownloading: Boolean
        get() = featureStatus == AiCoreDiagnostics.FEATURE_STATUS_DOWNLOADING
}

/**
 * Combined device-level AICore readiness snapshot built by [AiCoreEngine.probeReadiness].
 */
data class AiCoreReadinessSnapshot(
    val aicoreInstalled: Boolean = false,
    val aicoreVersion: String? = null,
    val aicoreEnabled: Boolean = false,
    val profiles: Map<AiCoreProfile, AiCoreProfileProbe> = emptyMap(),
    val isChecking: Boolean = false,
) {
    fun probeFor(profile: AiCoreProfile): AiCoreProfileProbe =
        profiles[profile] ?: AiCoreProfileProbe(profile = profile)
}

/**
 * Pure-JVM diagnostics, checklist builder, profile path codec, and error translator for
 * Android AICore / ML Kit GenAI Prompt (`com.google.mlkit:genai-prompt:1.0.0-beta5`).
 */
object AiCoreDiagnostics {
    const val AICORE_PACKAGE_NAME: String = "com.google.android.aicore"
    const val AICORE_PATH_PREFIX: String = "aicore:"

    // Mirrors com.google.mlkit.genai.common.FeatureStatus constants.
    const val FEATURE_STATUS_UNAVAILABLE: Int = 0
    const val FEATURE_STATUS_DOWNLOADABLE: Int = 1
    const val FEATURE_STATUS_DOWNLOADING: Int = 2
    const val FEATURE_STATUS_AVAILABLE: Int = 3

    // Mirrors com.google.mlkit.genai.common.GenAiException.ErrorCode constants.
    const val ERR_UNKNOWN: Int = 0
    const val ERR_REQUEST_PROCESSING: Int = 4
    const val ERR_CANCELLED: Int = 7
    const val ERR_NOT_AVAILABLE: Int = 8
    const val ERR_BUSY: Int = 9
    const val ERR_RESPONSE_PROCESSING: Int = 11
    const val ERR_REQUEST_TOO_LARGE: Int = 12
    const val ERR_RESPONSE_GENERATION: Int = 15
    const val ERR_NOT_SUPPORTED: Int = 16
    const val ERR_BATTERY_QUOTA_EXCEEDED: Int = 27
    const val ERR_BACKGROUND_USE_BLOCKED: Int = 30
    const val ERR_NOT_ENOUGH_DISK_SPACE: Int = 501
    const val ERR_NEEDS_SYSTEM_UPDATE: Int = 604
    const val ERR_AICORE_INCOMPATIBLE: Int = -101
    const val ERR_MAX_TURNS_EXCEEDED: Int = -112

    fun modelPathFor(profile: AiCoreProfile): String = "$AICORE_PATH_PREFIX${profile.id}"

    fun isAiCoreModelPath(path: String?): Boolean =
        path != null && path.startsWith(AICORE_PATH_PREFIX)

    fun profileFromModelPath(path: String?): AiCoreProfile? {
        if (!isAiCoreModelPath(path)) return null
        val id = path!!.removePrefix(AICORE_PATH_PREFIX)
        return AiCoreProfile.entries.firstOrNull { it.id == id }
    }

    /**
     * Picks the best available profile automatically if the preferred profile isn't available yet:
     * prefers [AiCoreProfile.NANO_4_FULL], then [AiCoreProfile.NANO_4_FAST], then [AiCoreProfile.NANO_STABLE].
     */
    fun bestAvailableProfile(snapshot: AiCoreReadinessSnapshot): AiCoreProfile? =
        AiCoreProfile.entries.firstOrNull { snapshot.probeFor(it).isAvailable }

    /**
     * Builds the provable on-device Setup Checklist shown in the Vault screen so any new user
     * sees exactly what is verified vs what needs enabling on their phone.
     *
     * Backend-aware: when a standalone `.litertlm` model is active (or available on a device without
     * Android System AICore, such as GrapheneOS), builds a clean 3-step standalone checklist so
     * users are never blocked by unavailable AICore checks.
     */
    fun buildChecklist(
        snapshot: AiCoreReadinessSnapshot,
        selectedProfile: AiCoreProfile,
        hasAllFilesAccess: Boolean,
        enabledZimCount: Int,
        hasLocalModelFile: Boolean,
        isLocalModelActive: Boolean = false,
        activeLocalModelName: String? = null,
    ): List<SetupChecklistItem> {
        val useStandaloneChecklist = isLocalModelActive ||
            (!snapshot.isChecking && !snapshot.aicoreInstalled && hasLocalModelFile)

        if (useStandaloneChecklist) {
            return buildStandaloneChecklist(
                hasAllFilesAccess = hasAllFilesAccess,
                enabledZimCount = enabledZimCount,
                hasLocalModelFile = hasLocalModelFile,
                isLocalModelActive = isLocalModelActive,
                activeLocalModelName = activeLocalModelName,
            )
        }

        val items = ArrayList<SetupChecklistItem>(5)
        val effectiveProfile = if (snapshot.probeFor(selectedProfile).isAvailable) {
            selectedProfile
        } else {
            bestAvailableProfile(snapshot) ?: selectedProfile
        }
        val probe = snapshot.probeFor(effectiveProfile)

        // 1. Android System AICore package presence & version.
        items += when {
            snapshot.isChecking && !snapshot.aicoreInstalled && snapshot.profiles.isEmpty() -> SetupChecklistItem(
                id = "aicore_pkg",
                title = "Android AICore system service",
                status = CheckStatus.CHECKING,
                detail = "Checking whether Android System AICore is installed…",
            )
            snapshot.aicoreInstalled && snapshot.aicoreEnabled -> SetupChecklistItem(
                id = "aicore_pkg",
                title = "Android AICore system service",
                status = CheckStatus.PASS,
                detail = buildString {
                    append("Installed & enabled")
                    if (!snapshot.aicoreVersion.isNullOrBlank()) {
                        append(" (v")
                        append(snapshot.aicoreVersion.substringBefore(".release"))
                        append(")")
                    }
                },
            )
            snapshot.aicoreInstalled && !snapshot.aicoreEnabled -> SetupChecklistItem(
                id = "aicore_pkg",
                title = "Android AICore system service",
                status = CheckStatus.ACTION_REQUIRED,
                detail = "AICore is installed but disabled. Enable Android System AICore in Settings or Play Store, or download a standalone .litertlm model.",
                action = ChecklistAction.OPEN_AICORE_PLAY_STORE,
                actionLabel = "Open AICore",
            )
            else -> SetupChecklistItem(
                id = "aicore_pkg",
                title = "Android AICore system service",
                status = CheckStatus.UNAVAILABLE,
                detail = "Not installed on this OS (e.g. GrapheneOS or non-Pixel device). Download a standalone .litertlm model instead.",
                action = ChecklistAction.OPEN_MODEL_PICKER,
                actionLabel = "Get model",
            )
        }

        // 2. Selected AICore model availability (Nano 4 Full / Fast / Stable) + Preview check.
        items += when {
            snapshot.isChecking -> SetupChecklistItem(
                id = "aicore_model",
                title = "${effectiveProfile.shortLabel} model readiness",
                status = CheckStatus.CHECKING,
                detail = "Probing AICore for ${effectiveProfile.displayName}…",
            )
            !snapshot.aicoreInstalled || !snapshot.aicoreEnabled -> SetupChecklistItem(
                id = "aicore_model",
                title = "On-device AI model",
                status = CheckStatus.ACTION_REQUIRED,
                detail = "Download a standalone .litertlm model (zero login, runs 100% locally).",
                action = ChecklistAction.OPEN_MODEL_PICKER,
                actionLabel = "Get model",
            )
            probe.isAvailable -> SetupChecklistItem(
                id = "aicore_model",
                title = "${effectiveProfile.shortLabel} model readiness",
                status = CheckStatus.PASS,
                detail = buildString {
                    append("Ready on NPU")
                    if (!probe.baseModelName.isNullOrBlank()) {
                        append(" · ")
                        append(probe.baseModelName)
                    }
                },
            )
            probe.isDownloadable -> SetupChecklistItem(
                id = "aicore_model",
                title = "${effectiveProfile.shortLabel} model readiness",
                status = CheckStatus.ACTION_REQUIRED,
                detail = "Supported on this phone, not downloaded into AICore yet. Tap Download via AICore (system-managed, zero app storage).",
                action = ChecklistAction.TRIGGER_AICORE_DOWNLOAD,
                actionLabel = "Download via AICore",
            )
            probe.isDownloading -> SetupChecklistItem(
                id = "aicore_model",
                title = "${effectiveProfile.shortLabel} model readiness",
                status = CheckStatus.CHECKING,
                detail = "System AICore is downloading the model in the background. Tap Re-check in a moment.",
                action = ChecklistAction.REFRESH_CHECKS,
                actionLabel = "Re-check",
            )
            else -> unavailableModelChecklistItem(effectiveProfile, probe)
        }

        // 3. Native wiki tool calling & system instructions verification.
        items += when {
            snapshot.isChecking -> SetupChecklistItem(
                id = "aicore_tools",
                title = "Wiki tool calling & system prompt",
                status = CheckStatus.CHECKING,
                detail = "Checking AICore feature capabilities…",
            )
            probe.isAvailable && probe.supportsFunctionCalling && probe.supportsSystemPrompt -> SetupChecklistItem(
                id = "aicore_tools",
                title = "Wiki tool calling & system prompt",
                status = CheckStatus.PASS,
                detail = "Verified: native search_wiki / outline / section tool calling enabled.",
            )
            probe.isAvailable -> SetupChecklistItem(
                id = "aicore_tools",
                title = "Wiki tool calling & system prompt",
                status = CheckStatus.WARNING,
                detail = buildString {
                    val missing = buildList {
                        if (!probe.supportsFunctionCalling) add("native function calling")
                        if (!probe.supportsSystemPrompt) add("system instructions")
                    }
                    append("AICore did not report ${missing.joinToString(" and ")}. ")
                    append("WikiEdge will still try tool calls; use a .litertlm model if tools don't trigger.")
                },
            )
            else -> SetupChecklistItem(
                id = "aicore_tools",
                title = "Wiki tool calling & system prompt",
                status = CheckStatus.WARNING,
                detail = "Will be verified automatically once a model is active.",
            )
        }

        // 4. All-files access for offline ZIM archives.
        items += buildAllFilesChecklistItem(hasAllFilesAccess)

        // 5. Offline ZIM knowledge banks enabled.
        items += buildZimChecklistItem(enabledZimCount)

        return items
    }

    private fun buildStandaloneChecklist(
        hasAllFilesAccess: Boolean,
        enabledZimCount: Int,
        hasLocalModelFile: Boolean,
        isLocalModelActive: Boolean,
        activeLocalModelName: String?,
    ): List<SetupChecklistItem> {
        val modelItem = when {
            isLocalModelActive -> SetupChecklistItem(
                id = "local_model",
                title = "Standalone AI model (.litertlm)",
                status = CheckStatus.PASS,
                detail = buildString {
                    append("Loaded locally")
                    if (!activeLocalModelName.isNullOrBlank()) {
                        append(" · ")
                        append(activeLocalModelName)
                    }
                },
            )
            hasLocalModelFile -> SetupChecklistItem(
                id = "local_model",
                title = "Standalone AI model (.litertlm)",
                status = CheckStatus.PASS,
                detail = "Model file found on device — tap Load in AI Model above to start chatting.",
                action = ChecklistAction.OPEN_MODEL_PICKER,
                actionLabel = "Choose",
            )
            else -> SetupChecklistItem(
                id = "local_model",
                title = "Standalone AI model (.litertlm)",
                status = CheckStatus.ACTION_REQUIRED,
                detail = "Download a zero-login .litertlm model to run AI 100% locally.",
                action = ChecklistAction.OPEN_MODEL_PICKER,
                actionLabel = "Get model",
            )
        }
        return listOf(
            modelItem,
            buildAllFilesChecklistItem(hasAllFilesAccess),
            buildZimChecklistItem(enabledZimCount),
        )
    }

    private fun buildAllFilesChecklistItem(hasAllFilesAccess: Boolean): SetupChecklistItem =
        if (hasAllFilesAccess) {
            SetupChecklistItem(
                id = "all_files",
                title = "Automatic download detection",
                status = CheckStatus.PASS,
                detail = "All-files access granted — .zim archives and models open directly in place.",
            )
        } else {
            SetupChecklistItem(
                id = "all_files",
                title = "Automatic download detection",
                status = CheckStatus.ACTION_REQUIRED,
                detail = "Recommended so WikiEdge auto-detects downloads in Download/ and opens large .zim files without copying them.",
                action = ChecklistAction.GRANT_ALL_FILES_ACCESS,
                actionLabel = "Grant",
            )
        }

    private fun buildZimChecklistItem(enabledZimCount: Int): SetupChecklistItem =
        if (enabledZimCount > 0) {
            SetupChecklistItem(
                id = "zim_archives",
                title = "Offline knowledge banks (.zim)",
                status = CheckStatus.PASS,
                detail = if (enabledZimCount == 1) {
                    "1 offline archive enabled and ready for citations."
                } else {
                    "$enabledZimCount offline archives enabled and ready for cross-checked citations."
                },
            )
        } else {
            SetupChecklistItem(
                id = "zim_archives",
                title = "Offline knowledge banks (.zim)",
                status = CheckStatus.WARNING,
                detail = "No .zim sources enabled yet. Download Wikipedia, WikiMed, iFixit, or any .zim file to turn it into a searchable knowledge bank.",
                action = ChecklistAction.OPEN_ZIM_CATALOG,
                actionLabel = "Get wikis",
            )
        }

    private fun unavailableModelChecklistItem(
        profile: AiCoreProfile,
        probe: AiCoreProfileProbe,
    ): SetupChecklistItem {
        val code = probe.errorCode
        return when {
            code == ERR_NEEDS_SYSTEM_UPDATE || code == ERR_AICORE_INCOMPATIBLE -> SetupChecklistItem(
                id = "aicore_model",
                title = "${profile.shortLabel} model readiness",
                status = CheckStatus.ACTION_REQUIRED,
                detail = "Android System AICore needs an update. Open Play Store to update Android System AICore, then tap Re-check.",
                action = ChecklistAction.OPEN_AICORE_PLAY_STORE,
                actionLabel = "Update AICore",
            )
            code == ERR_NOT_ENOUGH_DISK_SPACE -> SetupChecklistItem(
                id = "aicore_model",
                title = "${profile.shortLabel} model readiness",
                status = CheckStatus.ACTION_REQUIRED,
                detail = "Not enough free storage space for AICore to provision ${profile.shortLabel}. Free up a few GB and tap Re-check.",
                action = ChecklistAction.REFRESH_CHECKS,
                actionLabel = "Re-check",
            )
            code == ERR_BATTERY_QUOTA_EXCEEDED -> SetupChecklistItem(
                id = "aicore_model",
                title = "${profile.shortLabel} model readiness",
                status = CheckStatus.WARNING,
                detail = "AICore daily per-app battery quota reached. Wait for quota reset or load a standalone .litertlm model below (no quota).",
            )
            profile.isPreview -> SetupChecklistItem(
                id = "aicore_model",
                title = "${profile.shortLabel} model readiness",
                status = CheckStatus.ACTION_REQUIRED,
                detail = "Preview model not active yet. Enable Developer options → AICore Settings → Enable AICore Persistent / Preview (or install AICore Preview), then tap Re-check. Or use Stable / .litertlm below.",
                action = ChecklistAction.OPEN_DEVELOPER_OPTIONS,
                actionLabel = "Dev Options",
            )
            else -> SetupChecklistItem(
                id = "aicore_model",
                title = "${profile.shortLabel} model readiness",
                status = CheckStatus.UNAVAILABLE,
                detail = buildString {
                    append("AICore reports ${profile.shortLabel} is unavailable on this device")
                    if (!probe.errorMessage.isNullOrBlank()) {
                        append(" (").append(probe.errorMessage).append(")")
                    }
                    append(". Download a standalone .litertlm model below instead.")
                },
            )
        }
    }

    /**
     * Translates ML Kit `GenAiException.ErrorCode` values into clear, actionable guidance.
     */
    fun formatGenAiError(errorCode: Int, rawMessage: String? = null): String {
        val base = when (errorCode) {
            ERR_BATTERY_QUOTA_EXCEEDED ->
                "AICore daily battery quota exceeded for WikiEdge. Wait for it to reset, or switch to a standalone .litertlm model in Vault (zero quota limits)."
            ERR_BUSY ->
                "AICore is busy with another request (or device is thermally throttled). Wait a few seconds and try again."
            ERR_RESPONSE_PROCESSING, ERR_RESPONSE_GENERATION ->
                "AICore blocked or could not finish this reply (often AICore's built-in safety filter on medical/first-aid topics). Try rephrasing, or load a standalone .litertlm model in Vault for unfiltered WikiMed answers."
            ERR_REQUEST_TOO_LARGE ->
                "Conversation exceeded AICore's context limit. Tap New Chat to start a fresh thread."
            ERR_MAX_TURNS_EXCEEDED ->
                "AICore reached its maximum turns for this session. Tap New Chat to continue."
            ERR_NEEDS_SYSTEM_UPDATE, ERR_AICORE_INCOMPATIBLE ->
                "Android System AICore needs an update (Play Store → Android System AICore / System Update)."
            ERR_NOT_ENOUGH_DISK_SPACE ->
                "Not enough free storage space for AICore."
            ERR_BACKGROUND_USE_BLOCKED ->
                "AICore requires WikiEdge to stay in the foreground during generation."
            ERR_NOT_AVAILABLE, ERR_NOT_SUPPORTED ->
                "This AICore model is not available right now. Check the Setup Checklist in Vault (or switch to a .litertlm model)."
            ERR_CANCELLED ->
                "Generation cancelled."
            else ->
                rawMessage?.trim()?.takeIf { it.isNotEmpty() } ?: "AICore error (code $errorCode)."
        }
        return base
    }
}

/**
 * Streaming filter that strips raw Gemma 4 / AICore control blocks from `candidate.text` deltas
 * across arbitrary chunk boundaries:
 * - Internal reasoning blocks: `<ctrl94>thought ... <ctrl95>`
 * - Raw wire function-call blocks: `<ctrl42>call:...<ctrl43>`
 * - Any stray `<ctrlNN>` control tokens.
 *
 * Pure JVM and unit-tested.
 */
class GemmaControlTokenFilter {
    private enum class Mode { NORMAL, IN_THOUGHT, IN_CALL }

    private var mode: Mode = Mode.NORMAL
    private var pending = StringBuilder()
    private var hasEmittedVisibleText = false

    fun feed(chunk: String): String {
        if (chunk.isEmpty()) return ""
        pending.append(chunk)
        return drain(finalFlush = false)
    }

    fun flush(): String = drain(finalFlush = true)

    private fun drain(finalFlush: Boolean): String {
        val out = StringBuilder()
        while (pending.isNotEmpty()) {
            when (mode) {
                Mode.IN_THOUGHT -> {
                    val endIdx = pending.indexOf(THOUGHT_END)
                    val callIdx = pending.indexOf(CALL_START)
                    if (endIdx >= 0 && (callIdx < 0 || endIdx <= callIdx)) {
                        pending.delete(0, endIdx + THOUGHT_END.length)
                        mode = Mode.NORMAL
                    } else if (callIdx >= 0) {
                        pending.delete(0, callIdx + CALL_START.length)
                        mode = Mode.IN_CALL
                    } else {
                        keepTrailingPrefix(maxOf(THOUGHT_END.length, CALL_START.length) - 1)
                        break
                    }
                }
                Mode.IN_CALL -> {
                    val endIdx = pending.indexOf(CALL_END)
                    if (endIdx >= 0) {
                        pending.delete(0, endIdx + CALL_END.length)
                        mode = Mode.NORMAL
                    } else {
                        keepTrailingPrefix(CALL_END.length - 1)
                        break
                    }
                }
                Mode.NORMAL -> {
                    val ltIdx = pending.indexOf('<')
                    if (ltIdx < 0) {
                        appendVisible(out, pending.toString())
                        pending.setLength(0)
                        break
                    }
                    if (ltIdx > 0) {
                        appendVisible(out, pending.substring(0, ltIdx))
                        pending.delete(0, ltIdx)
                    }
                    // pending now starts with '<'. Check if another '<' appears before '>'
                    // (e.g. "below < 35 °C <ctrl94>thought...") so literal '<' never swallows a control tag.
                    val gtIdx = pending.indexOf('>')
                    val nextLtIdx = pending.indexOf('<', 1)
                    if (nextLtIdx > 0 && (gtIdx < 0 || nextLtIdx < gtIdx)) {
                        appendVisible(out, pending.substring(0, nextLtIdx))
                        pending.delete(0, nextLtIdx)
                        continue
                    }
                    if (gtIdx < 0) {
                        if (!finalFlush && isPotentialControlPrefix(pending)) {
                            break // wait for more chars
                        }
                        appendVisible(out, pending.toString())
                        pending.setLength(0)
                        break
                    }
                    val tag = pending.substring(0, gtIdx + 1)
                    when {
                        tag == THOUGHT_START -> {
                            pending.delete(0, gtIdx + 1)
                            mode = Mode.IN_THOUGHT
                        }
                        tag == CALL_START -> {
                            pending.delete(0, gtIdx + 1)
                            mode = Mode.IN_CALL
                        }
                        CONTROL_TAG_REGEX.matches(tag) -> {
                            pending.delete(0, gtIdx + 1)
                        }
                        else -> {
                            appendVisible(out, tag)
                            pending.delete(0, gtIdx + 1)
                        }
                    }
                }
            }
        }
        return out.toString()
    }

    private fun appendVisible(out: StringBuilder, text: String) {
        if (text.isEmpty()) return
        if (!hasEmittedVisibleText) {
            val trimmed = text.trimStart()
            if (trimmed.isEmpty()) return
            hasEmittedVisibleText = true
            out.append(trimmed)
        } else {
            out.append(text)
        }
    }

    private fun keepTrailingPrefix(maxKeep: Int) {
        if (pending.length > maxKeep) {
            pending.delete(0, pending.length - maxKeep)
        }
    }

    private fun isPotentialControlPrefix(buf: CharSequence): Boolean {
        if (buf.length > MAX_CONTROL_TAG_LEN) return false
        val s = buf.toString()
        if ("<ctrl".startsWith(s)) return true
        if (!s.startsWith("<ctrl")) return false
        for (i in 5 until s.length) {
            if (!s[i].isDigit()) return false
        }
        return true
    }

    companion object {
        private const val THOUGHT_START = "<ctrl94>"
        private const val THOUGHT_END = "<ctrl95>"
        private const val CALL_START = "<ctrl42>"
        private const val CALL_END = "<ctrl43>"
        private const val MAX_CONTROL_TAG_LEN = 12
        private val CONTROL_TAG_REGEX = Regex("^<ctrl\\d+>$")
    }
}
