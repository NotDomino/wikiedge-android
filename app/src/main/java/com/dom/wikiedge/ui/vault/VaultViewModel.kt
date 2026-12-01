package com.dom.wikiedge.ui.vault

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dom.wikiedge.BuildConfig
import com.dom.wikiedge.llm.AiCoreDiagnostics
import com.dom.wikiedge.llm.AiCoreProfile
import com.dom.wikiedge.llm.AiCoreReadinessSnapshot
import com.dom.wikiedge.llm.AssistantPersonality
import com.dom.wikiedge.llm.CheckStatus
import com.dom.wikiedge.llm.ImportProgress
import com.dom.wikiedge.llm.LlmManager
import com.dom.wikiedge.llm.Metrics
import com.dom.wikiedge.llm.ModelFileImporter
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.llm.SetupChecklistItem
import com.dom.wikiedge.storage.CatalogModel
import com.dom.wikiedge.storage.ChatBackgroundStyle
import com.dom.wikiedge.storage.DiscoveredModel
import com.dom.wikiedge.storage.DiscoveredZim
import com.dom.wikiedge.storage.GrantedFolder
import com.dom.wikiedge.storage.InProgressDownload
import com.dom.wikiedge.storage.IncomingFileKind
import com.dom.wikiedge.storage.LibraryScanResult
import com.dom.wikiedge.storage.ModelCatalog
import com.dom.wikiedge.storage.ScanProgress
import com.dom.wikiedge.storage.ScanUpdate
import com.dom.wikiedge.storage.StorageDiscovery
import com.dom.wikiedge.storage.StorageFilterRules
import com.dom.wikiedge.storage.StorageOrigin
import com.dom.wikiedge.storage.ZimCatalog
import com.dom.wikiedge.storage.ZimCatalogShelf
import com.dom.wikiedge.ui.onboarding.OnboardingAdvisor
import com.dom.wikiedge.update.AppReleaseInfo
import com.dom.wikiedge.update.AppUpdateManager
import com.dom.wikiedge.update.AppUpdateState
import com.dom.wikiedge.zim.LoadedArchive
import com.dom.wikiedge.zim.SafAccessBlockedException
import com.dom.wikiedge.zim.ZimFileImporter
import com.dom.wikiedge.zim.ZimRepository
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Combined UI model for a ZIM archive in the Vault list.
 */
data class VaultZimItem(
    val id: String,
    val name: String,
    val sourceLabel: String,
    val sizeBytes: Long,
    val uriOrPath: String,
    val isFilePath: Boolean,
    val origin: StorageOrigin,
    val folderHint: String,
    val isEnabled: Boolean,
    val isLoaded: Boolean,
    val isOpening: Boolean,
    val articleCount: Int,
    val hasFulltextIndex: Boolean,
    /** Id of the open archive backing this row (may differ from [id], e.g. SAF row opened by real path). */
    val loadedArchiveId: String? = null,
)

/**
 * External file received via `ACTION_VIEW` or `ACTION_SEND` awaiting explicit user confirmation
 * before mounting a `.zim` archive or importing/loading a `.litertlm` model.
 */
data class PendingExternalFile(
    val uriString: String,
    val kind: IncomingFileKind,
    val displayName: String,
    val sizeBytes: Long,
    val validatedDirectPath: String?,
    val sourceLabel: String,
    val hasExistingModelNameCollision: Boolean = false,
)

/**
 * A SAF `.zim` file that Android blocked from opening via `/dev/fd` without All-files access.
 * Offers the user a clean 1-tap choice: grant All-files access (opens in place) OR copy the
 * `.zim` into WikiEdge app storage (zero extra permissions).
 */
data class PendingBlockedZim(
    val uriString: String,
    val displayName: String,
    val sizeBytes: Long,
)

/**
 * One-shot Activity intent queued by [VaultViewModel] for launching either the Android
 * "Install unknown apps" settings page or the system package installer for a verified update APK.
 */
sealed interface PendingUpdateIntent {
    data object RequestInstallPermission : PendingUpdateIntent
    data class InstallApk(val apkFilePath: String) : PendingUpdateIntent
}

data class VaultUiState(
    val modelState: ModelState = ModelState.Idle,
    val metrics: Metrics = Metrics(),
    val isScanning: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val autoLoadLastModel: Boolean = true,
    val grantedFolders: List<GrantedFolder> = emptyList(),
    val discoveredModels: List<DiscoveredModel> = emptyList(),
    val discoveredZims: List<VaultZimItem> = emptyList(),
    val activeDownloads: List<InProgressDownload> = emptyList(),
    val importProgress: ImportProgress.Copying? = null,
    val zimImportProgress: ImportProgress.Copying? = null,
    val bannerError: String? = null,
    val snackbarMessage: String? = null,
    val gpuDisabled: Boolean = false,
    val npuDisabled: Boolean = false,
    val catalogModels: List<CatalogModel> = emptyList(),
    val zimCatalogShelves: List<ZimCatalogShelf> = ZimCatalog.ALL_SHELVES,
    val isTensorG5: Boolean = false,
    /** Approximate free bytes on external storage for guiding download choices (-1 if unknown). */
    val freeStorageBytes: Long = -1L,
    /** Live Android System AICore probe results (Gemini Nano 4 E4B / E2B / Stable). */
    val aiCoreReadiness: AiCoreReadinessSnapshot = AiCoreReadinessSnapshot(isChecking = true),
    /** Profile currently focused in the Vault AICore card & Setup Checklist. */
    val selectedAiCoreProfile: AiCoreProfile = AiCoreProfile.NANO_4_FULL,
    /** Incremented when an external ACTION_VIEW / ACTION_SEND file arrives so WikiEdgeApp opens Vault. */
    val switchToVaultNonce: Int = 0,
    /** External ACTION_VIEW / ACTION_SEND file waiting for explicit user confirmation. */
    val pendingExternalFile: PendingExternalFile? = null,
    /** Blocked SAF `.zim` waiting for user choice (grant All-files OR copy into WikiEdge storage). */
    val pendingBlockedZim: PendingBlockedZim? = null,
    /** Non-null while a scan streams results ("Scanning… 1,234 folders"). */
    val scanProgress: ScanProgress? = null,
    /** All-files access explainer sheet (auto-shown while not granted, unless snoozed or onboarding is visible). */
    val showPermissionSheet: Boolean = false,
    /** A SAF zim failed because Android refused the descriptor re-open; All-files access or local copy fixes it. */
    val safBlocked: Boolean = false,
    /** Persisted flag indicating the user has already completed initial setup at least once. */
    val hasCompletedInitialSetup: Boolean = false,
    /** Whether the brand-new-user guided setup experience is currently displayed. */
    val showOnboarding: Boolean = false,
    /** True after user initiates a browser model download until a new model is detected. */
    val awaitingModelDownload: Boolean = false,
    /** True after user opens a knowledge bank shelf until a new `.zim` is detected. */
    val awaitingZimDownload: Boolean = false,
    /** Active assistant personality preset injected into the on-device system prompt. */
    val assistantPersonality: AssistantPersonality = AssistantPersonality.FRIENDLY,
    /** Optional short user style preference appended to the system prompt. */
    val assistantCustomNote: String = "",
    /** Selected ambient chat background animation style. */
    val chatBackgroundStyle: ChatBackgroundStyle = ChatBackgroundStyle.DEFAULT,
    /** Currently installed WikiEdge version string (from BuildConfig). */
    val currentAppVersion: String = BuildConfig.VERSION_NAME,
    /** Strictly user-initiated GitHub Releases update status (always Idle until user taps Check). */
    val appUpdateState: AppUpdateState = AppUpdateState.Idle,
    /** One-shot Activity intent to launch install permission settings or the APK installer. */
    val pendingUpdateIntent: PendingUpdateIntent? = null,
) {
    val activeModelPath: String?
        get() = (modelState as? ModelState.Ready)?.modelPath

    val enabledZimCount: Int
        get() = discoveredZims.count { it.isEnabled }

    val isLocalModelActive: Boolean
        get() {
            val ready = modelState as? ModelState.Ready ?: return false
            return !AiCoreDiagnostics.isAiCoreModelPath(ready.modelPath)
        }

    val activeLocalModelName: String?
        get() {
            if (!isLocalModelActive) return null
            val ready = modelState as? ModelState.Ready ?: return null
            return File(ready.modelPath).name
        }

    /**
     * Total ready-to-use models across both local `.litertlm` files and built-in Android AICore
     * profiles (never 0 while a model is actively loaded).
     */
    val availableModelCount: Int
        get() {
            val localSupported = discoveredModels.count { it.supported }
            val aicoreAvailable = aiCoreReadiness.profiles.values.count { it.isAvailable }
            val total = localSupported + aicoreAvailable
            return if (modelState is ModelState.Ready) maxOf(total, 1) else total
        }

    val setupChecklist: List<SetupChecklistItem>
        get() = AiCoreDiagnostics.buildChecklist(
            snapshot = aiCoreReadiness,
            selectedProfile = selectedAiCoreProfile,
            hasAllFilesAccess = hasAllFilesAccess,
            enabledZimCount = enabledZimCount,
            hasLocalModelFile = discoveredModels.any { it.supported },
            isLocalModelActive = isLocalModelActive,
            activeLocalModelName = activeLocalModelName,
        )

    val allSetupChecksPassed: Boolean
        get() = setupChecklist.isNotEmpty() && setupChecklist.all { it.status == CheckStatus.PASS }

    /**
     * Shows the Setup Checklist inline for first-time setup or whenever a check actually needs
     * attention; stays tucked away once the user has set up and all checks are green.
     */
    val shouldShowSetupChecklistInline: Boolean
        get() {
            if (!hasCompletedInitialSetup) return true
            if (!hasAllFilesAccess) return true
            if (aiCoreReadiness.isChecking && !isLocalModelActive) return false
            return !allSetupChecksPassed
        }
}

class VaultViewModel(
    private val appContext: Context,
    private val zimRepository: ZimRepository,
    private val llmManager: LlmManager,
    private val modelFileImporter: ModelFileImporter,
    private val zimFileImporter: ZimFileImporter,
    private val storageDiscovery: StorageDiscovery,
    private val appUpdateManager: AppUpdateManager,
) : ViewModel() {

    private val preferences = storageDiscovery.preferences
    private val deviceSocModel: String? = runCatching { Build.SOC_MODEL }.getOrNull()
    private val deviceTotalRamBytes: Long = runCatching {
        val am = appContext.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        info.totalMem.takeIf { it > 0L } ?: -1L
    }.getOrDefault(-1L)

    private val initialOnboarding = OnboardingAdvisor.shouldShowOnboardingOnLaunch(
        hasCompletedInitialSetup = preferences.hasCompletedInitialSetup(),
        hasDismissedOnboarding = preferences.hasDismissedOnboarding(),
        hasSavedLastModel = preferences.getLastModel() != null,
        modelState = llmManager.modelState.value,
        enabledZimCount = preferences.getEnabledZimIds().size,
    )

    private val _uiState = MutableStateFlow(
        VaultUiState(
            modelState = llmManager.modelState.value,
            metrics = llmManager.metrics.value,
            hasAllFilesAccess = storageDiscovery.hasAllFilesAccess(),
            autoLoadLastModel = preferences.isAutoLoadLastModelEnabled(),
            gpuDisabled = llmManager.isGpuDisabled,
            npuDisabled = llmManager.isNpuDisabled,
            catalogModels = ModelCatalog.forDevice(deviceSocModel, deviceTotalRamBytes),
            isTensorG5 = ModelCatalog.isTensorG5(deviceSocModel),
            showPermissionSheet = !storageDiscovery.hasAllFilesAccess() &&
                !storageDiscovery.permissionSheetSnoozed &&
                !initialOnboarding,
            hasCompletedInitialSetup = preferences.hasCompletedInitialSetup() || preferences.getLastModel() != null,
            showOnboarding = initialOnboarding,
            assistantPersonality = AssistantPersonality.fromId(preferences.getAssistantPersonalityId()),
            assistantCustomNote = preferences.getAssistantCustomNote(),
            chatBackgroundStyle = preferences.getChatBackgroundStyle(),
            currentAppVersion = appUpdateManager.currentVersionName,
        )
    )
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private var lastScannedZims: List<DiscoveredZim> = emptyList()
    private var loadedArchives: List<LoadedArchive> = emptyList()
    private var openingZimIds: Set<String> = emptySet()

    private var scanJob: Job? = null
    private var modelLoadJob: Job? = null
    private var zimImportJob: Job? = null
    private var aiCoreProbeJob: Job? = null
    private var downloadWatcherJob: Job? = null
    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var startupCompleted: Boolean = false
    private var awaitingModelDownload: Boolean = false
    private var awaitingZimDownload: Boolean = false
    private var modelIdsBeforeDownload: Set<String> = emptySet()
    private var zimIdsBeforeDownload: Set<String> = emptySet()
    private var scanGeneration: Int = 0

    /** One archive open at a time (a 13 GB zim must not compete with another open). */
    private val openMutex = Mutex()

    init {
        viewModelScope.launch {
            llmManager.modelState.collect { state ->
                _uiState.update { current ->
                    val nextError = if (state is ModelState.Error) state.message else current.bannerError
                    current.copy(
                        modelState = state,
                        bannerError = nextError,
                        gpuDisabled = llmManager.isGpuDisabled,
                        npuDisabled = llmManager.isNpuDisabled,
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
                loadedArchives = archives
                publishZimItems()
            }
        }

        viewModelScope.launch {
            zimRepository.lastError.collect { err ->
                if (!err.isNullOrBlank()) {
                    _uiState.update { it.copy(bannerError = err) }
                }
            }
        }

        restoreOnStartup()
    }

    fun restoreOnStartup() {
        if (startupCompleted) return
        startupCompleted = true

        viewModelScope.launch {
            refreshPermissionState()
            refreshFreeStorageSpace()
            launch { appUpdateManager.cleanupStaleDownloads() }

            // 1. Show the cached library instantly (no disk walk, no archive opened).
            val cached = withContext(Dispatchers.IO) { runCatching { preferences.loadScanCache() }.getOrNull() }
            if (cached != null && lastScannedZims.isEmpty()) {
                lastScannedZims = cached.zims
                _uiState.update { it.copy(discoveredModels = cached.models) }
                publishZimItems()
            }

            // 2. Probe Android AICore (Gemini Nano 4 E4B/E2B) & model auto-load independently of sweep.
            refreshAiCoreReadiness()
            launch { autoLoadModelOnStartup() }

            // 3. Background refresh; enabled zims are reopened sequentially on IO once the
            //    priority folders (Kiwix, Download, ...) are scanned.
            rescan(autoRestoreEnabledZims = true)
        }
    }

    private suspend fun autoLoadModelOnStartup() {
        // Crash-loop protection: if the previous process died inside native model init,
        // don't blindly auto-load again.
        val crashedBackend = llmManager.crashedBackendLastRun
        if (crashedBackend == LlmManager.BACKEND_NPU) {
            _uiState.update {
                it.copy(
                    bannerError = "WikiEdge closed while initialising the NPU last time. " +
                        "NPU is now disabled and the model will fall back to GPU/CPU (tap \"Retry NPU\" to try again).",
                    npuDisabled = true,
                )
            }
        }
        if (crashedBackend == LlmManager.BACKEND_GPU) {
            _uiState.update {
                it.copy(
                    bannerError = "WikiEdge closed while initialising the GPU last time. " +
                        "GPU is now disabled and the model will load on CPU (tap \"Retry GPU\" to try again).",
                    gpuDisabled = true,
                )
            }
        }
        if (crashedBackend == LlmManager.BACKEND_CPU) {
            _uiState.update {
                it.copy(
                    bannerError = "WikiEdge closed while loading the model on CPU last time " +
                        "(probably out of memory). Auto-load was skipped: close other apps, then tap Load.",
                )
            }
            return
        }

        if (preferences.isAutoLoadLastModelEnabled() &&
            llmManager.modelState.value is ModelState.Idle
        ) {
            val lastModel = preferences.getLastModel()
            if (lastModel != null) {
                loadLastPersistedModel(lastModel.uriOrPath, lastModel.isFilePath, lastModel.displayName)
            }
        }
    }

    fun onAppPaused() {
        downloadWatcherJob?.cancel()
        downloadWatcherJob = null
    }

    fun setChatBackgroundStyle(style: ChatBackgroundStyle) {
        preferences.setChatBackgroundStyle(style)
        _uiState.update {
            it.copy(
                chatBackgroundStyle = style,
                snackbarMessage = "Chat background set to ${style.label}.",
            )
        }
    }

    /**
     * Called from the Activity's ON_RESUME (app start and every return, e.g. from Settings or browser).
     * When All-files access has just been granted: the sheet disappears, discovery re-runs, any
     * blocked SAF ZIM opens immediately by direct path, and enabled zims reopen in place.
     * When returning from a browser download (or while waiting for a model/ZIM), runs a fast
     * priority-root rescan so finished files in Download/ appear and auto-activate immediately.
     */
    fun onAppResumed() {
        refreshFreeStorageSpace()
        val previous = _uiState.value.hasAllFilesAccess
        val current = refreshPermissionState()
        if (current && !previous) {
            val blocked = _uiState.value.pendingBlockedZim
            _uiState.update {
                it.copy(
                    safBlocked = false,
                    pendingBlockedZim = null,
                    snackbarMessage = "All-files access granted — finding your library…",
                )
            }
            if (blocked != null) {
                viewModelScope.launch {
                    val uri = runCatching { Uri.parse(blocked.uriString) }.getOrNull()
                    if (uri != null) {
                        onManualZimsPicked(
                            uris = listOf(uri),
                            displayNameOverrides = mapOf(uri to blocked.displayName),
                            isExternalIntent = true,
                        )
                    }
                }
            }
            rescan(autoRestoreEnabledZims = true)
        } else if (!current && previous) {
            _uiState.update { it.copy(snackbarMessage = "All-files access revoked — using granted folders only.") }
            rescan(autoRestoreEnabledZims = true)
        } else {
            val state = _uiState.value
            val shouldFastRescan = awaitingModelDownload ||
                awaitingZimDownload ||
                state.activeDownloads.isNotEmpty() ||
                state.discoveredModels.none { it.supported } ||
                state.discoveredZims.isEmpty()
            if (shouldFastRescan && scanJob?.isActive != true) {
                rescan(autoRestoreEnabledZims = false, includeSweep = false)
            }
        }
        // Always re-probe AICore on resume so changes in Developer Options / Play Store reflect immediately.
        refreshAiCoreReadiness()
        ensureDownloadWatcherIfNeeded()

        // If the user just granted "Install unknown apps" after downloading a verified update APK,
        // automatically resume the system installer prompt on return.
        val updateState = _uiState.value.appUpdateState
        if (updateState is AppUpdateState.ReadyToInstall &&
            updateState.awaitingInstallPermission &&
            appUpdateManager.canRequestPackageInstalls()
        ) {
            val apkFile = File(updateState.apkFilePath)
            if (apkFile.exists()) {
                _uiState.update {
                    it.copy(
                        appUpdateState = updateState.copy(awaitingInstallPermission = false),
                        pendingUpdateIntent = PendingUpdateIntent.InstallApk(updateState.apkFilePath),
                    )
                }
            } else {
                _uiState.update {
                    it.copy(appUpdateState = AppUpdateState.Available(updateState.release))
                }
            }
        }
    }

    private fun refreshFreeStorageSpace() {
        viewModelScope.launch {
            val freeBytes = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = appContext.getExternalFilesDir(null)
                        ?: Environment.getExternalStorageDirectory()
                    StatFs(dir.absolutePath).availableBytes
                }.getOrDefault(-1L)
            }
            _uiState.update { it.copy(freeStorageBytes = freeBytes) }
        }
    }

    private fun ensureDownloadWatcherIfNeeded() {
        val state = _uiState.value
        val needsWatcher = state.hasAllFilesAccess && (
            awaitingModelDownload ||
                awaitingZimDownload ||
                state.activeDownloads.isNotEmpty()
            )
        if (!needsWatcher) {
            downloadWatcherJob?.cancel()
            downloadWatcherJob = null
            return
        }
        if (downloadWatcherJob?.isActive == true) return
        downloadWatcherJob = viewModelScope.launch {
            while (isActive) {
                delay(DOWNLOAD_WATCH_INTERVAL_MS)
                val current = _uiState.value
                val stillNeeds = current.hasAllFilesAccess && (
                    awaitingModelDownload ||
                        awaitingZimDownload ||
                        current.activeDownloads.isNotEmpty()
                    )
                if (!stillNeeds) break
                if (scanJob?.isActive != true) {
                    rescan(autoRestoreEnabledZims = false, includeSweep = false)
                }
            }
        }
    }

    fun refreshAiCoreReadiness() {
        if (aiCoreProbeJob?.isActive == true) return
        aiCoreProbeJob = viewModelScope.launch {
            _uiState.update { it.copy(aiCoreReadiness = it.aiCoreReadiness.copy(isChecking = true)) }
            val snapshot = runCatching { llmManager.probeAiCoreReadiness() }
                .getOrElse { AiCoreReadinessSnapshot(isChecking = false) }
            _uiState.update { current ->
                val updated = current.copy(aiCoreReadiness = snapshot)
                if (updated.allSetupChecksPassed && (updated.hasCompletedInitialSetup || preferences.getLastModel() != null)) {
                    preferences.markInitialSetupCompleted()
                    updated.copy(hasCompletedInitialSetup = true)
                } else {
                    updated
                }
            }
        }
    }

    fun selectAiCoreProfile(profile: AiCoreProfile) {
        _uiState.update { it.copy(selectedAiCoreProfile = profile) }
    }

    fun loadAiCoreProfile(profile: AiCoreProfile) {
        modelLoadJob?.cancel()
        modelLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedAiCoreProfile = profile,
                    bannerError = null,
                    importProgress = null,
                )
            }
            try {
                llmManager.loadAiCore(profile)
                if (llmManager.modelState.value is ModelState.Ready) {
                    preferences.saveLastModel(
                        uriOrPath = AiCoreDiagnostics.modelPathFor(profile),
                        isFilePath = false,
                        displayName = profile.displayName,
                    )
                    awaitingModelDownload = false
                    _uiState.update {
                        it.copy(
                            awaitingModelDownload = false,
                            snackbarMessage = "Ready: ${profile.displayName}",
                        )
                    }
                }
                refreshAiCoreReadiness()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(bannerError = "Could not load ${profile.shortLabel}: ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    fun onBrowserDownloadStarted(model: CatalogModel) {
        modelIdsBeforeDownload = _uiState.value.discoveredModels
            .filter { it.supported }
            .map { it.id }
            .toSet()
        awaitingModelDownload = true
        _uiState.update {
            it.copy(
                awaitingModelDownload = true,
                snackbarMessage = "Downloading ${model.name} in browser — switch back when done and WikiEdge will load it automatically.",
            )
        }
        ensureDownloadWatcherIfNeeded()
    }

    fun onZimCatalogBrowseStarted(shelfTitle: String) {
        zimIdsBeforeDownload = lastScannedZims.map { it.id }.toSet()
        awaitingZimDownload = true
        _uiState.update {
            it.copy(
                awaitingZimDownload = true,
                snackbarMessage = "Opened $shelfTitle in browser — tap Download on any .zim and switch back to WikiEdge.",
            )
        }
        ensureDownloadWatcherIfNeeded()
    }

    fun completeOnboarding() {
        preferences.markOnboardingDismissed()
        if (_uiState.value.modelState is ModelState.Ready && _uiState.value.enabledZimCount > 0) {
            preferences.markInitialSetupCompleted()
        }
        storageDiscovery.permissionSheetSnoozed = true
        _uiState.update {
            it.copy(
                showOnboarding = false,
                showPermissionSheet = false,
                hasCompletedInitialSetup = preferences.hasCompletedInitialSetup() || it.hasCompletedInitialSetup,
            )
        }
    }

    fun skipOnboarding() {
        preferences.markOnboardingDismissed()
        storageDiscovery.permissionSheetSnoozed = true
        _uiState.update {
            it.copy(
                showOnboarding = false,
                showPermissionSheet = false,
            )
        }
    }

    fun reopenOnboarding() {
        _uiState.update {
            it.copy(
                showOnboarding = true,
                showPermissionSheet = false,
            )
        }
    }

    /**
     * Handles an incoming external file from `ACTION_VIEW` (Open with) or `ACTION_SEND` (Share).
     *
     * Validates path safety and queues a confirmation prompt ([VaultUiState.pendingExternalFile])
     * so external apps cannot silently inject ZIM archives or swap the active model without the
     * user's approval.
     */
    fun onIncomingExternalFile(uri: Uri) {
        _uiState.update {
            it.copy(
                showOnboarding = false,
                switchToVaultNonce = it.switchToVaultNonce + 1,
            )
        }
        viewModelScope.launch {
            val metadata = withContext(Dispatchers.IO) { queryExternalMetadata(uri) }
            val displayName = metadata.first
            val kind = ModelCatalog.classifyIncomingFile(displayName, uri.toString())
            when (kind) {
                IncomingFileKind.MODEL, IncomingFileKind.ZIM -> {
                    val isFileScheme = uri.scheme.equals("file", ignoreCase = true)
                    val validatedDirect = if (isFileScheme) {
                        val rawPath = uri.path.orEmpty()
                        val checked = withContext(Dispatchers.IO) {
                            storageDiscovery.validateExternalDirectPath(rawPath)
                        }
                        if (checked == null) {
                            _uiState.update {
                                it.copy(
                                    bannerError = "Blocked opening external file path: only readable files in shared storage are allowed.",
                                )
                            }
                            return@launch
                        }
                        checked
                    } else {
                        null
                    }

                    val resolvedName = displayName
                        ?: validatedDirect?.let { File(it).name }
                        ?: uri.lastPathSegment?.substringAfterLast('/')
                        ?: if (kind == IncomingFileKind.MODEL) ModelFileImporter.DEFAULT_MODEL_FILENAME else "archive.zim"

                    val resolvedSize = if (metadata.second > 0L) {
                        metadata.second
                    } else if (validatedDirect != null) {
                        withContext(Dispatchers.IO) {
                            runCatching { File(validatedDirect).length() }.getOrDefault(-1L)
                        }
                    } else {
                        -1L
                    }

                    val hasCollision = if (kind == IncomingFileKind.MODEL && validatedDirect == null) {
                        withContext(Dispatchers.IO) { modelFileImporter.hasExistingModelWithName(resolvedName) }
                    } else {
                        false
                    }

                    val sourceLabel = when {
                        validatedDirect != null -> File(validatedDirect).parent ?: "Device storage"
                        !uri.authority.isNullOrBlank() -> uri.authority!!
                        else -> "External app"
                    }

                    _uiState.update {
                        it.copy(
                            pendingExternalFile = PendingExternalFile(
                                uriString = uri.toString(),
                                kind = kind,
                                displayName = resolvedName,
                                sizeBytes = resolvedSize,
                                validatedDirectPath = validatedDirect,
                                sourceLabel = sourceLabel,
                                hasExistingModelNameCollision = hasCollision,
                            ),
                        )
                    }
                }
                IncomingFileKind.UNSUPPORTED_MODEL -> {
                    val label = displayName ?: "This file"
                    _uiState.update {
                        it.copy(
                            bannerError = "'$label' is a MediaPipe .task bundle, which LiteRT-LM cannot load. " +
                                "Download a .litertlm model from \"Get a Model\" below.",
                        )
                    }
                }
                IncomingFileKind.UNKNOWN -> {
                    _uiState.update {
                        it.copy(
                            bannerError = "Unsupported file — WikiEdge opens .litertlm models and .zim archives.",
                        )
                    }
                }
            }
        }
    }

    /** Dismisses a pending external file confirmation without mounting or importing it. */
    fun dismissPendingExternalFile() {
        _uiState.update { it.copy(pendingExternalFile = null) }
    }

    /** Proceeds with loading or enabling the user-confirmed external file. */
    fun confirmPendingExternalFile() {
        val pending = _uiState.value.pendingExternalFile ?: return
        _uiState.update { it.copy(pendingExternalFile = null) }
        val uri = runCatching { Uri.parse(pending.uriString) }.getOrNull() ?: return

        viewModelScope.launch {
            when (pending.kind) {
                IncomingFileKind.MODEL -> {
                    val directPath = pending.validatedDirectPath
                    if (directPath != null) {
                        val directModel = DiscoveredModel(
                            id = directPath,
                            name = pending.displayName,
                            sizeBytes = pending.sizeBytes,
                            uriOrPath = directPath,
                            isFilePath = true,
                            origin = StorageOrigin.ALL_FILES,
                            folderHint = "Opened file",
                            supported = true,
                        )
                        loadModel(directModel)
                        rescan(autoRestoreEnabledZims = false, includeSweep = false)
                    } else {
                        onManualModelPicked(
                            uri = uri,
                            resolvedDisplayName = pending.displayName,
                            isExternalIntent = true,
                        )
                    }
                }
                IncomingFileKind.ZIM -> {
                    val directPath = pending.validatedDirectPath
                    if (directPath != null) {
                        openExternalDirectZim(directPath, pending.displayName)
                    } else {
                        onManualZimsPicked(
                            uris = listOf(uri),
                            displayNameOverrides = mapOf(uri to pending.displayName),
                            isExternalIntent = true,
                        )
                    }
                }
                else -> Unit
            }
        }
    }

    private fun queryExternalMetadata(uri: Uri): Pair<String?, Long> {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val name = uri.lastPathSegment?.substringAfterLast('/')
            return name to -1L
        }
        var displayName: String? = null
        var sizeBytes = -1L
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        val resolvedName = displayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
        return resolvedName to sizeBytes
    }

    private suspend fun openExternalDirectZim(filePath: String, displayName: String?) {
        val name = displayName ?: File(filePath).name
        preferences.setZimEnabled(filePath, true)
        setZimOpening(filePath, true)
        val result = openMutex.withLock {
            openZimSafely(uriOrPath = filePath, isFilePath = true, displayName = name)
        }
        setZimOpening(filePath, false)
        if (result.isSuccess) {
            val opened = result.getOrNull()
            if (opened != null) {
                preferences.setZimEnabled(
                    zimId = filePath,
                    enabled = true,
                    name = opened.displayName,
                    sizeBytes = opened.fileSizeBytes,
                )
            }
            _uiState.update { it.copy(snackbarMessage = "Added and enabled 1 ZIM archive.") }
        } else {
            preferences.setZimEnabled(filePath, false)
            val ex = result.exceptionOrNull()
            _uiState.update { it.copy(bannerError = ex?.message ?: "Could not open ZIM file '$name'.") }
        }
        runScanInternal(autoRestoreEnabledZims = false, includeSweep = false)
    }

    /** Backwards-compatible alias. */
    fun refreshAllFilesAccessStatus() = onAppResumed()

    /** "Not now": hide the sheet for this process (it returns on the next cold start). */
    fun snoozePermissionSheet() {
        storageDiscovery.permissionSheetSnoozed = true
        refreshPermissionState()
    }

    /** Re-open the sheet from the Vault banner / SAF-blocked banner. */
    fun showPermissionSheet() {
        storageDiscovery.permissionSheetSnoozed = false
        refreshPermissionState()
    }

    private fun refreshPermissionState(): Boolean {
        val granted = storageDiscovery.hasAllFilesAccess()
        _uiState.update {
            it.copy(
                hasAllFilesAccess = granted,
                showPermissionSheet = !granted && !storageDiscovery.permissionSheetSnoozed && !it.showOnboarding,
                safBlocked = it.safBlocked && !granted,
            )
        }
        return granted
    }

    fun rescan(autoRestoreEnabledZims: Boolean = false, includeSweep: Boolean = true) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            runScanInternal(
                autoRestoreEnabledZims = autoRestoreEnabledZims,
                includeSweep = includeSweep,
            )
        }
    }

    fun onTreeFolderSelected(treeUri: Uri?) {
        if (treeUri == null) return
        val warning = storageDiscovery.persistTreeGrant(treeUri)
        if (warning != null) {
            _uiState.update { it.copy(bannerError = warning) }
        } else {
            _uiState.update { it.copy(snackbarMessage = "Folder connected — scanning library...") }
        }
        rescan(autoRestoreEnabledZims = true)
    }

    fun removeGrantedFolder(treeUriString: String) {
        storageDiscovery.removeTreeGrant(treeUriString)
        _uiState.update { it.copy(snackbarMessage = "Folder removed.") }
        rescan(autoRestoreEnabledZims = false)
    }

    fun onManualZimsPicked(
        uris: List<Uri>,
        displayNameOverrides: Map<Uri, String?> = emptyMap(),
        isExternalIntent: Boolean = false,
    ) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            var openedCount = 0
            val errors = ArrayList<String>()

            for (uri in uris) {
                val uriString = uri.toString()
                val resolvedDirect = if (isExternalIntent) {
                    withContext(Dispatchers.IO) { storageDiscovery.resolveSafUriToPath(uriString) }
                } else {
                    null
                }
                if (resolvedDirect == null) {
                    val permWarning = storageDiscovery.persistManualZimGrant(uri)
                    if (permWarning != null && !isExternalIntent) {
                        errors.add(permWarning)
                    }
                }
                val id = resolvedDirect ?: uriString
                val isFilePath = resolvedDirect != null
                preferences.setZimEnabled(id, true)
                setZimOpening(id, true)
                val result = openMutex.withLock {
                    openZimSafely(
                        uriOrPath = id,
                        isFilePath = isFilePath,
                        displayName = displayNameOverrides[uri],
                    )
                }
                setZimOpening(id, false)
                if (result.isSuccess) {
                    val opened = result.getOrNull()
                    if (opened != null) {
                        preferences.setZimEnabled(
                            zimId = id,
                            enabled = true,
                            name = opened.displayName,
                            sizeBytes = opened.fileSizeBytes,
                        )
                    }
                    openedCount++
                } else {
                    preferences.setZimEnabled(id, false)
                    val ex = result.exceptionOrNull()
                    if (isSafBlocked(ex)) {
                        val meta = withContext(Dispatchers.IO) { queryExternalMetadata(uri) }
                        val resolvedName = displayNameOverrides[uri]?.takeIf { it.isNotBlank() }
                            ?: meta.first
                            ?: uri.lastPathSegment?.substringAfterLast('/')
                            ?: ZimFileImporter.DEFAULT_ZIM_FILENAME
                        _uiState.update {
                            it.copy(
                                safBlocked = true,
                                pendingBlockedZim = PendingBlockedZim(
                                    uriString = uriString,
                                    displayName = resolvedName,
                                    sizeBytes = meta.second,
                                ),
                            )
                        }
                    } else {
                        errors.add(ex?.message ?: "Could not open selected ZIM file.")
                    }
                }
            }

            if (errors.isNotEmpty()) {
                _uiState.update { it.copy(bannerError = errors.joinToString("\n")) }
            }
            if (openedCount > 0) {
                _uiState.update {
                    it.copy(
                        snackbarMessage = if (openedCount == 1) {
                            "Added and enabled 1 ZIM archive."
                        } else {
                            "Added and enabled $openedCount ZIM archives."
                        }
                    )
                }
            }
            runScanInternal(autoRestoreEnabledZims = false, includeSweep = !isExternalIntent)
        }
    }

    fun onManualModelPicked(
        uri: Uri?,
        resolvedDisplayName: String? = null,
        isExternalIntent: Boolean = false,
    ) {
        if (uri == null) return
        if (!isExternalIntent) {
            val warning = storageDiscovery.persistManualModelGrant(uri)
            if (warning != null) {
                _uiState.update { it.copy(bannerError = warning) }
            }
        }
        val uriString = uri.toString()
        val displayName = resolvedDisplayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: ModelFileImporter.DEFAULT_MODEL_FILENAME
        val pickedModel = DiscoveredModel(
            id = uriString,
            name = displayName,
            sizeBytes = -1L,
            uriOrPath = uriString,
            isFilePath = false,
            origin = StorageOrigin.SAF_DOCUMENT,
            folderHint = if (isExternalIntent) "Opened file" else "Picked file",
            supported = !StorageFilterRules.isUnsupportedModelFileName(displayName),
        )
        loadModel(pickedModel)
        rescan(autoRestoreEnabledZims = false, includeSweep = !isExternalIntent)
    }

    fun loadModel(model: DiscoveredModel) {
        if (!model.supported) {
            _uiState.update {
                it.copy(
                    bannerError = "'${model.name}' is a MediaPipe .task bundle. LiteRT-LM only loads .litertlm " +
                        "files — download one from \"Get a Model\" below.",
                )
            }
            return
        }
        modelLoadJob?.cancel()
        modelLoadJob = viewModelScope.launch {
            _uiState.update { it.copy(bannerError = null, importProgress = null) }

            if (model.isFilePath) {
                loadModelFromDirectPath(model.uriOrPath, model.name)
            } else {
                // With All-files access a SAF model can be loaded in place (no multi-GB copy).
                val direct = withContext(Dispatchers.IO) { storageDiscovery.resolveSafUriToPath(model.uriOrPath) }
                if (direct != null) {
                    loadModelFromDirectPath(direct, model.name)
                } else {
                    importAndLoadSafModel(model.uriOrPath, model.name)
                }
            }
        }
    }

    fun cancelModelImport() {
        modelLoadJob?.cancel()
        _uiState.update {
            it.copy(
                importProgress = null,
                snackbarMessage = "Model import cancelled.",
            )
        }
    }

    fun unloadModel() {
        modelLoadJob?.cancel()
        viewModelScope.launch {
            runCatching { llmManager.unloadModelAsync() }
            _uiState.update {
                it.copy(
                    importProgress = null,
                    snackbarMessage = "Model unloaded.",
                )
            }
        }
    }

    fun retryGpu() {
        llmManager.resetGpuDisabled()
        _uiState.update {
            it.copy(
                gpuDisabled = false,
                snackbarMessage = "GPU will be tried again on the next model load.",
            )
        }
    }

    fun retryNpu() {
        llmManager.resetNpuDisabled()
        _uiState.update {
            it.copy(
                npuDisabled = false,
                snackbarMessage = "NPU will be tried again on the next model load.",
            )
        }
    }

    fun toggleZim(item: VaultZimItem, enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                preferences.setZimEnabled(item.id, true, item.name, item.sizeBytes)
                val loadedId = item.loadedArchiveId
                if (loadedId != null) {
                    zimRepository.setEnabled(loadedId, true)
                    publishZimItems()
                    return@launch
                }
                val discovered = DiscoveredZim(
                    id = item.id,
                    name = item.name,
                    sizeBytes = item.sizeBytes,
                    uriOrPath = item.uriOrPath,
                    isFilePath = item.isFilePath,
                    origin = item.origin,
                    sourceLabel = item.sourceLabel,
                    folderHint = item.folderHint,
                )
                val error = openOrSwap(discovered)
                if (error != null) {
                    preferences.setZimEnabled(item.id, false, item.name, item.sizeBytes)
                    if (error != SAF_BLOCKED) {
                        _uiState.update { it.copy(bannerError = error) }
                    }
                }
                publishZimItems()
            } else {
                preferences.setZimEnabled(
                    zimId = item.id,
                    enabled = false,
                    name = item.name,
                    sizeBytes = item.sizeBytes,
                    alternateIds = listOfNotNull(item.loadedArchiveId),
                )
                val target = item.loadedArchiveId ?: item.id
                withContext(Dispatchers.IO) {
                    runCatching { zimRepository.removeSource(target) }
                }
                publishZimItems()
            }
        }
    }

    fun markInitialSetupCompleted() {
        preferences.markInitialSetupCompleted()
        _uiState.update { it.copy(hasCompletedInitialSetup = true) }
    }

    fun setAutoLoadLastModel(enabled: Boolean) {
        preferences.setAutoLoadLastModelEnabled(enabled)
        _uiState.update { it.copy(autoLoadLastModel = enabled) }
    }

    /**
     * Persists a new [AssistantPersonality] and optional custom style note, then refreshes the
     * active LLM engine's cached prompt preface so the very next reply uses the new tone.
     */
    fun setAssistantPersonality(personality: AssistantPersonality, customNote: String) {
        val cleanNote = customNote.trim().take(AssistantPersonality.MAX_CUSTOM_NOTE_CHARS)
        preferences.setAssistantPersonalityId(personality.id)
        preferences.setAssistantCustomNote(cleanNote)
        _uiState.update {
            it.copy(
                assistantPersonality = personality,
                assistantCustomNote = cleanNote,
                snackbarMessage = "Personality set to ${personality.displayName}",
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { llmManager.onSystemPromptChanged() }
        }
    }

    fun createAllFilesAccessIntent() = storageDiscovery.createAllFilesAccessIntent()

    fun dismissPendingBlockedZim() {
        _uiState.update { it.copy(pendingBlockedZim = null) }
    }

    fun cancelZimImport() {
        zimImportJob?.cancel()
        _uiState.update {
            it.copy(
                zimImportProgress = null,
                snackbarMessage = "Archive copy cancelled.",
            )
        }
    }

    /**
     * Copies a SAF-blocked `.zim` archive into WikiEdge's app-specific storage (`getExternalFilesDir("zim")`)
     * so `libkiwix` can open it directly without requiring All-files access.
     */
    fun importPendingBlockedZim() {
        val pending = _uiState.value.pendingBlockedZim ?: return
        _uiState.update { it.copy(pendingBlockedZim = null, bannerError = null) }
        val uri = runCatching { Uri.parse(pending.uriString) }.getOrNull() ?: return

        zimImportJob?.cancel()
        zimImportJob = viewModelScope.launch {
            try {
                var importedFile: File? = null
                var skippedCopy = false
                zimFileImporter.importZim(
                    uri = uri,
                    displayNameOverride = pending.displayName,
                ).collect { progress ->
                    when (progress) {
                        is ImportProgress.Copying -> {
                            _uiState.update { it.copy(zimImportProgress = progress) }
                        }
                        is ImportProgress.Completed -> {
                            importedFile = progress.file
                            skippedCopy = progress.skipped
                            _uiState.update { it.copy(zimImportProgress = null) }
                        }
                        is ImportProgress.Failed -> {
                            _uiState.update {
                                it.copy(
                                    zimImportProgress = null,
                                    bannerError = progress.message,
                                )
                            }
                        }
                    }
                }

                val file = importedFile ?: return@launch
                openExternalDirectZim(file.absolutePath, file.name)
                if (!skippedCopy) {
                    _uiState.update {
                        it.copy(
                            safBlocked = false,
                            snackbarMessage = "Copied & enabled ${file.name} in WikiEdge storage.",
                        )
                    }
                }
                refreshFreeStorageSpace()
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(zimImportProgress = null) }
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        zimImportProgress = null,
                        bannerError = "Failed to copy ZIM file: ${t.message ?: t.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun dismissSafBlocked() {
        _uiState.update { it.copy(safBlocked = false, pendingBlockedZim = null) }
    }

    fun createAllFilesAccessFallbackIntent() = storageDiscovery.createAllFilesAccessFallbackIntent()

    fun reportUiError(message: String) {
        _uiState.update { it.copy(bannerError = message) }
    }

    fun dismissBannerError() {
        zimRepository.clearLastError()
        _uiState.update { it.copy(bannerError = null) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private suspend fun runScanInternal(
        autoRestoreEnabledZims: Boolean,
        includeSweep: Boolean = true,
    ) {
        val generation = ++scanGeneration
        var restoreLaunched = false
        _uiState.update {
            it.copy(
                isScanning = true,
                hasAllFilesAccess = storageDiscovery.hasAllFilesAccess(),
            )
        }

        val result = try {
            storageDiscovery.scanAll(includeSweep = includeSweep) { update: ScanUpdate ->
                // Called on the IO thread: hop to Main, drop updates from superseded scans.
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    if (generation != scanGeneration) return@launch
                    applyScanResult(update.result, update.progress, final = false)
                    if (autoRestoreEnabledZims && update.priorityDone && !restoreLaunched) {
                        restoreLaunched = true
                        launchRestore(update.result.zims)
                    }
                }
            }
        } catch (ce: CancellationException) {
            if (generation == scanGeneration) {
                _uiState.update { it.copy(isScanning = false, scanProgress = null) }
            }
            throw ce
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(
                    isScanning = false,
                    scanProgress = null,
                    bannerError = "Library scan failed: ${t.message ?: t.javaClass.simpleName}",
                )
            }
            return
        }

        if (generation != scanGeneration) return
        val previousZimCount = lastScannedZims.size
        applyScanResult(result, progress = null, final = true)
        if (includeSweep || result.zims.size >= previousZimCount) {
            withContext(Dispatchers.IO) {
                runCatching { preferences.saveScanCache(result.zims, result.models) }
            }
        }
        // Second pass picks up enabled zims that only the broad sweep found.
        if (autoRestoreEnabledZims) {
            launchRestore(result.zims)
        }
    }

    private fun applyScanResult(result: LibraryScanResult, progress: ScanProgress?, final: Boolean) {
        lastScannedZims = result.zims

        // Auto-load newly finished model download if the user initiated a browser download
        // and no model is currently loaded or loading.
        var autoLoadModelCandidate: DiscoveredModel? = null
        if (awaitingModelDownload) {
            val newSupported = result.models.firstOrNull {
                it.supported && it.id !in modelIdsBeforeDownload
            }
            if (newSupported != null) {
                awaitingModelDownload = false
                if (llmManager.modelState.value is ModelState.Idle && modelLoadJob?.isActive != true) {
                    autoLoadModelCandidate = newSupported
                }
            }
        }

        // Auto-enable newly finished ZIM download when the user browsed from our knowledge catalog.
        var autoEnableZimCandidates: List<DiscoveredZim> = emptyList()
        if (awaitingZimDownload) {
            val newZims = result.zims.filter { it.id !in zimIdsBeforeDownload }
            if (newZims.isNotEmpty()) {
                awaitingZimDownload = false
                autoEnableZimCandidates = newZims
            }
        }

        _uiState.update { current ->
            current.copy(
                isScanning = !final,
                scanProgress = if (final) null else progress,
                grantedFolders = result.grantedFolders,
                discoveredModels = result.models,
                activeDownloads = result.activeDownloads,
                awaitingModelDownload = awaitingModelDownload,
                awaitingZimDownload = awaitingZimDownload,
                bannerError = if (final) result.warnings.firstOrNull() ?: current.bannerError else current.bannerError,
            )
        }
        publishZimItems()

        if (autoLoadModelCandidate != null) {
            _uiState.update {
                it.copy(snackbarMessage = "Found ${autoLoadModelCandidate.name} — loading automatically…")
            }
            loadModel(autoLoadModelCandidate)
        }

        if (autoEnableZimCandidates.isNotEmpty()) {
            viewModelScope.launch {
                var enabledCount = 0
                var firstLabel: String? = null
                for (zim in autoEnableZimCandidates) {
                    preferences.setZimEnabled(zim.id, true, zim.name, zim.sizeBytes)
                    val err = openOrSwap(zim)
                    if (err == null) {
                        enabledCount++
                        if (firstLabel == null) firstLabel = zim.name
                    } else {
                        preferences.setZimEnabled(zim.id, false, zim.name, zim.sizeBytes)
                    }
                }
                publishZimItems()
                if (enabledCount > 0) {
                    _uiState.update {
                        it.copy(
                            snackbarMessage = if (enabledCount == 1) {
                                "Found & enabled $firstLabel."
                            } else {
                                "Found & enabled $enabledCount offline knowledge banks."
                            },
                        )
                    }
                }
            }
        }

        if (final) {
            ensureDownloadWatcherIfNeeded()
        }
    }

    private fun launchRestore(discovered: List<DiscoveredZim>) {
        viewModelScope.launch { restoreEnabledZims(discovered) }
    }

    /** Reopens enabled zims one at a time on IO (direct paths preferred by the scan's dedupe). */
    private suspend fun restoreEnabledZims(discovered: List<DiscoveredZim>) {
        val enabledIds = preferences.getEnabledZimIds()
        val enabledSigs = preferences.getEnabledZimSignatures()
        if (enabledIds.isEmpty() && enabledSigs.isEmpty()) return

        val restoreErrors = ArrayList<String>()
        for (zim in discovered) {
            if (!preferences.isZimEnabled(zim.id, zim.name, zim.sizeBytes)) continue
            val error = openOrSwap(zim)
            if (error != null && error != SAF_BLOCKED) restoreErrors.add(error)
        }

        if (restoreErrors.isNotEmpty()) {
            _uiState.update { it.copy(bannerError = restoreErrors.joinToString("\n")) }
        }
        publishZimItems()
    }

    /**
     * Opens [zim] unless it (or the same file via another route) is already open. If the same
     * name+size archive is open through SAF and [zim] is a direct path, the direct one replaces it.
     * Returns null on success / no-op, [SAF_BLOCKED], or an error message.
     */
    private suspend fun openOrSwap(zim: DiscoveredZim): String? = openMutex.withLock {
        val loaded = zimRepository.archives.value
        if (loaded.any { it.id == zim.id }) return@withLock null
        val twin = loaded.firstOrNull { matchesSignature(zim, it) }
        if (twin != null && (!zim.isFilePath || isDirectArchive(twin))) return@withLock null

        setZimOpening(zim.id, true)
        val result = try {
            openZimSafely(uriOrPath = zim.uriOrPath, isFilePath = zim.isFilePath, displayName = zim.name)
        } finally {
            setZimOpening(zim.id, false)
        }
        if (result.isSuccess) {
            val opened = result.getOrNull()
            if (twin != null && opened != null && opened.id != twin.id) {
                withContext(Dispatchers.IO) { runCatching { zimRepository.removeSource(twin.id) } }
            }
            if (opened != null) {
                preferences.setZimEnabled(zim.id, true, zim.name, opened.fileSizeBytes.takeIf { it > 0 } ?: zim.sizeBytes)
            }
            return@withLock null
        }
        val ex = result.exceptionOrNull()
        if (isSafBlocked(ex)) {
            val blocked = if (!zim.isFilePath) {
                PendingBlockedZim(
                    uriString = zim.uriOrPath,
                    displayName = zim.name,
                    sizeBytes = zim.sizeBytes,
                )
            } else {
                null
            }
            _uiState.update {
                it.copy(
                    safBlocked = true,
                    pendingBlockedZim = blocked ?: it.pendingBlockedZim,
                )
            }
            SAF_BLOCKED
        } else {
            ex?.message ?: "Failed to open '${zim.name}'."
        }
    }

    private fun isSafBlocked(t: Throwable?): Boolean =
        t != null && generateSequence(t) { it.cause }.any { it is SafAccessBlockedException }

    private fun isDirectArchive(archive: LoadedArchive): Boolean = archive.uriOrPath?.startsWith("/") == true

    private fun matchesSignature(zim: DiscoveredZim, archive: LoadedArchive): Boolean {
        if (zim.sizeBytes <= 0L || archive.fileSizeBytes != zim.sizeBytes) return false
        val archiveFileName = archive.uriOrPath?.takeIf { it.startsWith("/") }?.substringAfterLast('/')
        return archive.displayName.equals(zim.name, ignoreCase = true) ||
            archiveFileName.equals(zim.name, ignoreCase = true)
    }

    private suspend fun loadLastPersistedModel(
        uriOrPath: String,
        isFilePath: Boolean,
        displayName: String,
    ) {
        val aiCoreProfile = AiCoreDiagnostics.profileFromModelPath(uriOrPath)
        if (aiCoreProfile != null) {
            loadAiCoreProfile(aiCoreProfile)
            return
        }
        if (isFilePath) {
            val exists = withContext(Dispatchers.IO) {
                runCatching { File(uriOrPath).let { it.exists() && it.canRead() } }.getOrDefault(false)
            }
            if (exists) {
                loadModelFromDirectPath(uriOrPath, displayName)
            } else {
                _uiState.update {
                    it.copy(
                        bannerError = "Last model '$displayName' was not found at its saved path. Select a model in Vault.",
                    )
                }
            }
        } else {
            importAndLoadSafModel(uriOrPath, displayName)
        }
    }

    private suspend fun loadModelFromDirectPath(path: String, displayName: String) {
        try {
            llmManager.loadModel(path)
            if (llmManager.modelState.value is ModelState.Ready) {
                preferences.saveLastModel(
                    uriOrPath = path,
                    isFilePath = true,
                    displayName = displayName,
                )
                awaitingModelDownload = false
                _uiState.update { current ->
                    val next = current.copy(
                        awaitingModelDownload = false,
                        snackbarMessage = "Loaded $displayName.",
                    )
                    if (next.allSetupChecksPassed) {
                        preferences.markInitialSetupCompleted()
                        next.copy(hasCompletedInitialSetup = true)
                    } else {
                        next
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            _uiState.update {
                it.copy(bannerError = "Out of memory loading '$displayName': ${oom.message ?: "device RAM limit exceeded."}")
            }
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(bannerError = "Failed to load '$displayName': ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    private suspend fun importAndLoadSafModel(uriString: String, displayName: String) {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull()
        if (uri == null) {
            _uiState.update { it.copy(bannerError = "Invalid model URI.") }
            return
        }

        try {
            var importedFile: File? = null
            var skippedCopy = false
            modelFileImporter.importModel(uri).collect { progress ->
                when (progress) {
                    is ImportProgress.Copying -> {
                        _uiState.update { it.copy(importProgress = progress) }
                    }
                    is ImportProgress.Completed -> {
                        importedFile = progress.file
                        skippedCopy = progress.skipped
                        _uiState.update { it.copy(importProgress = null) }
                    }
                    is ImportProgress.Failed -> {
                        _uiState.update {
                            it.copy(
                                importProgress = null,
                                bannerError = progress.message,
                            )
                        }
                    }
                }
            }

            val file = importedFile ?: return
            if (!skippedCopy) {
                _uiState.update { it.copy(snackbarMessage = "Imported ${file.name} into app storage.") }
            }
            loadModelFromDirectPath(file.absolutePath, file.name)
            runScanInternal(autoRestoreEnabledZims = false)
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(importProgress = null) }
            throw ce
        } catch (se: SecurityException) {
            _uiState.update {
                it.copy(
                    importProgress = null,
                    bannerError = "Permission revoked for '$displayName'. Re-select the model or folder in Vault.",
                )
            }
        } catch (oom: OutOfMemoryError) {
            _uiState.update {
                it.copy(
                    importProgress = null,
                    bannerError = "Out of memory importing '$displayName'.",
                )
            }
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(
                    importProgress = null,
                    bannerError = "Model import failed: ${t.message ?: t.javaClass.simpleName}",
                )
            }
        }
    }

    private suspend fun openZimSafely(
        uriOrPath: String,
        isFilePath: Boolean,
        displayName: String?,
    ): Result<LoadedArchive> = withContext(Dispatchers.IO) {
        try {
            // SAF Uri + All-files access: open the real path (the fd route makes libzim re-open
            // /dev/fd/N, which Android refuses without All-files access).
            val directPath = if (isFilePath) uriOrPath else storageDiscovery.resolveSafUriToPath(uriOrPath)
            if (directPath != null) {
                zimRepository.addFromPath(
                    filePath = directPath,
                    context = appContext,
                    enabled = true,
                    displayNameOverride = displayName ?: File(directPath).name,
                )
            } else {
                val uri = Uri.parse(uriOrPath)
                zimRepository.addFromUri(
                    context = appContext,
                    uri = uri,
                    displayNameOverride = displayName,
                    enabled = true,
                )
            }
        } catch (blocked: SafAccessBlockedException) {
            Result.failure(blocked)
        } catch (se: SecurityException) {
            Result.failure(
                SecurityException("Permission revoked for ZIM file '${displayName ?: uriOrPath}'. Re-grant access in Vault.", se)
            )
        } catch (oom: OutOfMemoryError) {
            Result.failure(
                RuntimeException("Out of memory opening ZIM '${displayName ?: uriOrPath}'.", oom)
            )
        } catch (t: Throwable) {
            Result.failure(
                RuntimeException("Failed to open ZIM '${displayName ?: uriOrPath}': ${t.message ?: t.javaClass.simpleName}", t)
            )
        }
    }

    private fun setZimOpening(id: String, opening: Boolean) {
        openingZimIds = if (opening) openingZimIds + id else openingZimIds - id
        publishZimItems()
    }

    private fun publishZimItems() {
        val loadedById = loadedArchives.associateBy { it.id }
        val usedLoaded = HashSet<String>()
        val items = ArrayList<VaultZimItem>(lastScannedZims.size + loadedArchives.size)

        for (discovered in lastScannedZims) {
            val loaded = loadedById[discovered.id]
                ?: loadedArchives.firstOrNull { it.id !in usedLoaded && matchesSignature(discovered, it) }
            if (loaded != null) usedLoaded.add(loaded.id)
            items.add(
                VaultZimItem(
                    id = discovered.id,
                    name = discovered.name,
                    sourceLabel = loaded?.sourceLabel ?: discovered.sourceLabel,
                    sizeBytes = loaded?.fileSizeBytes?.takeIf { it > 0L } ?: discovered.sizeBytes,
                    uriOrPath = discovered.uriOrPath,
                    isFilePath = discovered.isFilePath,
                    origin = discovered.origin,
                    folderHint = discovered.folderHint,
                    isEnabled = loaded?.enabled
                        ?: preferences.isZimEnabled(discovered.id, discovered.name, discovered.sizeBytes),
                    isLoaded = loaded != null,
                    isOpening = discovered.id in openingZimIds,
                    articleCount = loaded?.articleCount ?: 0,
                    hasFulltextIndex = loaded?.hasFulltextIndex ?: false,
                    loadedArchiveId = loaded?.id,
                )
            )
        }

        // Include any opened archive that wasn't in the last scan snapshot.
        for (loaded in loadedArchives) {
            if (loaded.id in usedLoaded) continue
            val isPath = isDirectArchive(loaded)
            items.add(
                VaultZimItem(
                    id = loaded.id,
                    name = loaded.displayName,
                    sourceLabel = loaded.sourceLabel,
                    sizeBytes = loaded.fileSizeBytes,
                    uriOrPath = loaded.uriOrPath ?: loaded.id,
                    isFilePath = isPath,
                    origin = if (isPath) StorageOrigin.ALL_FILES else StorageOrigin.SAF_DOCUMENT,
                    folderHint = if (isPath) loaded.uriOrPath.orEmpty().substringBeforeLast('/') else "Opened archive",
                    isEnabled = loaded.enabled,
                    isLoaded = true,
                    isOpening = loaded.id in openingZimIds,
                    articleCount = loaded.articleCount,
                    hasFulltextIndex = loaded.hasFulltextIndex,
                    loadedArchiveId = loaded.id,
                )
            )
        }

        _uiState.update { it.copy(discoveredZims = items) }
    }

    // ─────────────────────────────────────────────────────────────────────────────────────────────
    // Manual GitHub Releases Update Check & Verified APK Download (offline until user taps)
    // ─────────────────────────────────────────────────────────────────────────────────────────────

    fun checkForAppUpdate() {
        val current = _uiState.value.appUpdateState
        if (current is AppUpdateState.Checking || current is AppUpdateState.Downloading) return
        updateCheckJob?.cancel()
        updateCheckJob = viewModelScope.launch {
            _uiState.update { it.copy(appUpdateState = AppUpdateState.Checking) }
            when (val result = appUpdateManager.checkLatestRelease()) {
                is AppUpdateManager.CheckResult.UpToDate -> {
                    _uiState.update {
                        it.copy(
                            appUpdateState = AppUpdateState.UpToDate(result.latestTag),
                            snackbarMessage = "WikiEdge v${appUpdateManager.currentVersionName} is up to date",
                        )
                    }
                }
                is AppUpdateManager.CheckResult.UpdateAvailable -> {
                    _uiState.update {
                        it.copy(
                            appUpdateState = AppUpdateState.Available(result.release),
                            snackbarMessage = "Update available: ${result.release.tagName}",
                        )
                    }
                }
                is AppUpdateManager.CheckResult.Failure -> {
                    _uiState.update {
                        it.copy(appUpdateState = AppUpdateState.Error(result.message))
                    }
                }
            }
        }
    }

    fun downloadAndInstallUpdate(release: AppReleaseInfo) {
        if (updateDownloadJob?.isActive == true) return
        updateDownloadJob = viewModelScope.launch {
            val total = release.apkAsset?.sizeBytes ?: -1L
            _uiState.update {
                it.copy(
                    appUpdateState = AppUpdateState.Downloading(
                        release = release,
                        bytesDownloaded = 0L,
                        totalBytes = total,
                    ),
                )
            }
            when (
                val result = appUpdateManager.downloadReleaseApk(release) { downloaded, expected ->
                    _uiState.update { current ->
                        if (current.appUpdateState is AppUpdateState.Downloading) {
                            current.copy(
                                appUpdateState = AppUpdateState.Downloading(
                                    release = release,
                                    bytesDownloaded = downloaded,
                                    totalBytes = expected,
                                ),
                            )
                        } else {
                            current
                        }
                    }
                }
            ) {
                is AppUpdateManager.DownloadResult.Success -> {
                    queueApkInstall(
                        release = release,
                        apkFilePath = result.apkFile.absolutePath,
                        sha256Verified = result.sha256Verified,
                    )
                }
                is AppUpdateManager.DownloadResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            appUpdateState = AppUpdateState.Error(
                                message = result.message,
                                release = release,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        val current = _uiState.value.appUpdateState
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        if (current is AppUpdateState.Downloading) {
            _uiState.update {
                it.copy(
                    appUpdateState = AppUpdateState.Available(current.release),
                    snackbarMessage = "Update download cancelled",
                )
            }
        }
    }

    fun installDownloadedUpdate() {
        val ready = _uiState.value.appUpdateState as? AppUpdateState.ReadyToInstall ?: return
        val file = File(ready.apkFilePath)
        if (!file.exists()) {
            downloadAndInstallUpdate(ready.release)
            return
        }
        queueApkInstall(
            release = ready.release,
            apkFilePath = ready.apkFilePath,
            sha256Verified = ready.sha256Verified,
        )
    }

    fun consumePendingUpdateIntent() {
        _uiState.update { it.copy(pendingUpdateIntent = null) }
    }

    fun createUpdateIntent(pending: PendingUpdateIntent): Intent = when (pending) {
        PendingUpdateIntent.RequestInstallPermission -> appUpdateManager.createInstallPermissionIntent()
        is PendingUpdateIntent.InstallApk -> appUpdateManager.createInstallApkIntent(File(pending.apkFilePath))
    }

    private fun queueApkInstall(
        release: AppReleaseInfo,
        apkFilePath: String,
        sha256Verified: Boolean,
    ) {
        val canInstall = appUpdateManager.canRequestPackageInstalls()
        _uiState.update {
            it.copy(
                appUpdateState = AppUpdateState.ReadyToInstall(
                    release = release,
                    apkFilePath = apkFilePath,
                    sha256Verified = sha256Verified,
                    awaitingInstallPermission = !canInstall,
                ),
                pendingUpdateIntent = if (canInstall) {
                    PendingUpdateIntent.InstallApk(apkFilePath)
                } else {
                    PendingUpdateIntent.RequestInstallPermission
                },
                snackbarMessage = if (!canInstall) {
                    "Enable \"Allow from this source\" to install ${release.tagName}"
                } else {
                    null
                },
            )
        }
    }

    private companion object {
        const val SAF_BLOCKED = "__saf_blocked__"
        const val DOWNLOAD_WATCH_INTERVAL_MS = 3_000L
    }
}
