package com.dom.wikiedge.ui.vault

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dom.wikiedge.llm.AiCoreDiagnostics
import com.dom.wikiedge.llm.AiCoreProfile
import com.dom.wikiedge.llm.AiCoreReadinessSnapshot
import com.dom.wikiedge.llm.CheckStatus
import com.dom.wikiedge.llm.ChecklistAction
import com.dom.wikiedge.llm.ImportProgress
import com.dom.wikiedge.llm.Metrics
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.llm.SetupChecklistItem
import com.dom.wikiedge.storage.CatalogModel
import com.dom.wikiedge.storage.ChatBackgroundStyle
import com.dom.wikiedge.storage.DiscoveredModel
import com.dom.wikiedge.storage.GrantedFolder
import com.dom.wikiedge.storage.InProgressDownload
import com.dom.wikiedge.storage.IncomingFileKind
import com.dom.wikiedge.storage.ScanProgress
import com.dom.wikiedge.storage.StorageFilterRules
import com.dom.wikiedge.ui.openAllFilesAccessSettings
import com.dom.wikiedge.update.AppReleaseInfo
import com.dom.wikiedge.update.AppUpdateState
import com.dom.wikiedge.update.UpdateReleaseParser
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultScreen(
    viewModel: VaultViewModel,
    onBackToChat: () -> Unit,
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showModelPickerSheet by rememberSaveable { mutableStateOf(false) }
    var showZimCatalogSheet by rememberSaveable { mutableStateOf(false) }
    var showSetupAndStorageSheet by rememberSaveable { mutableStateOf(false) }
    var showPersonalitySheet by rememberSaveable { mutableStateOf(false) }
    var showChatBackgroundSheet by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage
        if (!msg.isNullOrBlank()) {
            onShowSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    LaunchedEffect(state.pendingUpdateIntent) {
        val pending = state.pendingUpdateIntent ?: return@LaunchedEffect
        viewModel.consumePendingUpdateIntent()
        try {
            context.startActivity(viewModel.createUpdateIntent(pending))
        } catch (t: Throwable) {
            viewModel.reportUiError(
                "Could not launch Android installer: ${t.message ?: t.javaClass.simpleName}",
            )
        }
    }

    // SAF Launchers
    val openFolderTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        viewModel.onTreeFolderSelected(uri)
    }

    val pickModelLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        viewModel.onManualModelPicked(uri)
    }

    val pickZimsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        viewModel.onManualZimsPicked(uris)
    }

    val handleChecklistAction: (ChecklistAction) -> Unit = { action ->
        when (action) {
            ChecklistAction.OPEN_DEVELOPER_OPTIONS ->
                openDeveloperOptionsSettings(context)?.let { viewModel.reportUiError(it) }
            ChecklistAction.OPEN_AICORE_PLAY_STORE ->
                openAiCorePlayStoreOrSettings(context)?.let { viewModel.reportUiError(it) }
            ChecklistAction.TRIGGER_AICORE_DOWNLOAD ->
                viewModel.loadAiCoreProfile(state.selectedAiCoreProfile)
            ChecklistAction.GRANT_ALL_FILES_ACCESS ->
                viewModel.showPermissionSheet()
            ChecklistAction.REFRESH_CHECKS ->
                viewModel.refreshAiCoreReadiness()
            ChecklistAction.OPEN_MODEL_PICKER ->
                showModelPickerSheet = true
            ChecklistAction.OPEN_ZIM_CATALOG ->
                showZimCatalogSheet = true
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TopAppBar(
            navigationIcon = {
                IconButton(onClick = onBackToChat) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back to Chat",
                    )
                }
            },
            title = {
                Column {
                    Text(
                        text = "Vault",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val modelCount = state.availableModelCount
                    Text(
                        text = "$modelCount model${if (modelCount == 1) "" else "s"} · ${state.enabledZimCount}/${state.discoveredZims.size} ZIMs enabled",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            actions = {
                if (state.isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 16.dp)
                            .size(20.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    TextButton(onClick = { viewModel.rescan(autoRestoreEnabledZims = true) }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Rescan",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Rescan")
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
        )

        AnimatedVisibility(
            visible = !state.bannerError.isNullOrBlank(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            VaultErrorBanner(
                message = state.bannerError.orEmpty(),
                onDismiss = { viewModel.dismissBannerError() },
            )
        }

        if (state.safBlocked && !state.hasAllFilesAccess) {
            ActionBanner(
                text = "Android blocks opening this file through the folder picker — grant All-files access.",
                actionLabel = "Grant",
                isError = true,
                onAction = { viewModel.showPermissionSheet() },
                onDismiss = { viewModel.dismissSafBlocked() },
            )
        } else if (!state.hasAllFilesAccess) {
            ActionBanner(
                text = "All-files access is off: WikiEdge can't find your Kiwix library automatically.",
                actionLabel = "Grant",
                isError = false,
                onAction = { viewModel.showPermissionSheet() },
                onDismiss = null,
            )
        }

        state.scanProgress?.let { progress ->
            ScanProgressRow(progress)
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Active Model & performance (tok/s) hero card — with direct Load CTA when idle + local model exists
            item(key = "active_model_card") {
                val quickLoadModel = state.discoveredModels.firstOrNull { it.supported }
                ActiveModelCard(
                    modelState = state.modelState,
                    metrics = state.metrics,
                    importProgress = state.importProgress,
                    quickLoadModel = quickLoadModel,
                    hasAiCore = state.aiCoreReadiness.aicoreInstalled,
                    gpuDisabled = state.gpuDisabled,
                    npuDisabled = state.npuDisabled,
                    onQuickLoadModel = { quickLoadModel?.let { viewModel.loadModel(it) } },
                    onChangeModel = { showModelPickerSheet = true },
                    onCancelImport = { viewModel.cancelModelImport() },
                    onRetryNpu = { viewModel.retryNpu() },
                    onRetryGpu = { viewModel.retryGpu() },
                )
            }

            state.zimImportProgress?.let { zimCopy ->
                item(key = "zim_import_progress") {
                    ZimImportProgressCard(
                        progress = zimCopy,
                        onCancel = { viewModel.cancelZimImport() },
                    )
                }
            }

            if (state.activeDownloads.isNotEmpty()) {
                item(key = "active_downloads") {
                    ActiveDownloadsCard(
                        downloads = state.activeDownloads,
                        isScanning = state.isScanning,
                        onCheckNow = { viewModel.rescan(autoRestoreEnabledZims = false, includeSweep = false) },
                    )
                }
            }

            // 2. Setup Checklist — ONLY shown inline on first-time setup or if a check needs attention.
            if (state.shouldShowSetupChecklistInline) {
                item(key = "inline_setup_checklist") {
                    InlineSetupChecklistCard(
                        checklist = state.setupChecklist,
                        allPassed = state.allSetupChecksPassed,
                        isChecking = state.aiCoreReadiness.isChecking,
                        onRefreshChecks = { viewModel.refreshAiCoreReadiness() },
                        onChecklistAction = handleChecklistAction,
                        onMarkDone = { viewModel.markInitialSetupCompleted() },
                    )
                }
            }

            // 3. Offline Knowledge (.zim Archives) — immediately reachable without scrolling walls of text
            item(key = "zims_header") {
                OfflineKnowledgeHeaderRow(
                    countLabel = "${state.enabledZimCount} of ${state.discoveredZims.size} ZIMs enabled",
                    onGetWikis = { showZimCatalogSheet = true },
                    onAddZim = {
                        try {
                            pickZimsLauncher.launch(arrayOf("*/*"))
                        } catch (t: Throwable) {
                            viewModel.reportUiError("Could not open ZIM picker: ${t.message ?: t.javaClass.simpleName}")
                        }
                    },
                )
            }

            if (state.discoveredZims.isEmpty()) {
                item(key = "zims_empty") {
                    EmptyKnowledgeCard(
                        isScanning = state.isScanning,
                        hasAllFilesAccess = state.hasAllFilesAccess,
                        onBrowseKnowledgeBanks = { showZimCatalogSheet = true },
                        onPickZim = {
                            try {
                                pickZimsLauncher.launch(arrayOf("*/*"))
                            } catch (t: Throwable) {
                                viewModel.reportUiError("Could not open ZIM picker: ${t.message ?: t.javaClass.simpleName}")
                            }
                        },
                    )
                }
            } else {
                items(
                    items = state.discoveredZims,
                    key = { "zim_${it.id}" },
                ) { zim ->
                    DiscoveredZimRow(
                        item = zim,
                        onToggle = { enabled -> viewModel.toggleZim(zim, enabled) },
                    )
                }
            }

            // 4. Assistant Personality selector (injected into system prompt)
            item(key = "personality_row") {
                AssistantPersonalityRow(
                    personality = state.assistantPersonality,
                    customNote = state.assistantCustomNote,
                    onClick = { showPersonalitySheet = true },
                )
            }

            // 4b. Chat Background ambient animation selector
            item(key = "chat_background_row") {
                ChatBackgroundRow(
                    currentStyle = state.chatBackgroundStyle,
                    onClick = { showChatBackgroundSheet = true },
                )
            }

            // 5. Tucked-away compact Setup & Storage entry point
            item(key = "setup_storage_row") {
                TuckedSetupAndStorageRow(
                    checklist = state.setupChecklist,
                    allPassed = state.allSetupChecksPassed,
                    hasAllFilesAccess = state.hasAllFilesAccess,
                    grantedFoldersCount = state.grantedFolders.size,
                    onClick = { showSetupAndStorageSheet = true },
                )
            }

            // 6. Manual-only GitHub Releases update checker (offline until user taps)
            item(key = "app_updates_card") {
                AppUpdatesCard(
                    currentVersion = state.currentAppVersion,
                    updateState = state.appUpdateState,
                    onCheckForUpdates = { viewModel.checkForAppUpdate() },
                    onDownloadAndInstall = { release -> viewModel.downloadAndInstallUpdate(release) },
                    onCancelDownload = { viewModel.cancelUpdateDownload() },
                    onInstallDownloaded = { viewModel.installDownloadedUpdate() },
                    onOpenReleasePage = { url ->
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                    .addCategory(Intent.CATEGORY_BROWSABLE),
                            )
                        } catch (t: Throwable) {
                            viewModel.reportUiError(
                                "No browser available to open GitHub Releases: ${t.message ?: t.javaClass.simpleName}",
                            )
                        }
                    },
                )
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    // Model Picker Bottom Sheet ("Change model")
    if (showModelPickerSheet) {
        ModelPickerSheet(
            state = state,
            onDismiss = { showModelPickerSheet = false },
            onUseAiCoreProfile = { profile ->
                viewModel.loadAiCoreProfile(profile)
                showModelPickerSheet = false
            },
            onLoadLocalModel = { model ->
                viewModel.loadModel(model)
                showModelPickerSheet = false
            },
            onPickModelFile = {
                showModelPickerSheet = false
                try {
                    pickModelLauncher.launch(arrayOf("*/*"))
                } catch (t: Throwable) {
                    viewModel.reportUiError("Could not open file picker: ${t.message ?: t.javaClass.simpleName}")
                }
            },
            onRefreshAiCore = { viewModel.refreshAiCoreReadiness() },
            onGrantAllFiles = {
                showModelPickerSheet = false
                viewModel.showPermissionSheet()
            },
            onDownloadStarted = { viewModel.onBrowserDownloadStarted(it) },
            onToggleAutoLoad = { viewModel.setAutoLoadLastModel(it) },
            onError = { viewModel.reportUiError(it) },
        )
    }

    // Knowledge Bank Catalog Bottom Sheet ("Get wikis")
    if (showZimCatalogSheet) {
        ZimCatalogSheet(
            shelves = state.zimCatalogShelves,
            freeStorageBytes = state.freeStorageBytes,
            hasAllFilesAccess = state.hasAllFilesAccess,
            onDismiss = { showZimCatalogSheet = false },
            onBrowseStarted = { viewModel.onZimCatalogBrowseStarted(it) },
            onPickZimFile = {
                try {
                    pickZimsLauncher.launch(arrayOf("*/*"))
                } catch (t: Throwable) {
                    viewModel.reportUiError("Could not open ZIM picker: ${t.message ?: t.javaClass.simpleName}")
                }
            },
            onGrantAllFiles = { viewModel.showPermissionSheet() },
            onError = { viewModel.reportUiError(it) },
        )
    }

    // Assistant Personality Picker Sheet
    if (showPersonalitySheet) {
        PersonalityPickerSheet(
            currentPersonality = state.assistantPersonality,
            currentCustomNote = state.assistantCustomNote,
            onSelect = { personality, customNote ->
                viewModel.setAssistantPersonality(personality, customNote)
            },
            onDismiss = { showPersonalitySheet = false },
        )
    }

    // Chat Background Picker Sheet
    if (showChatBackgroundSheet) {
        ChatBackgroundPickerSheet(
            currentStyle = state.chatBackgroundStyle,
            onSelect = { style ->
                viewModel.setChatBackgroundStyle(style)
                showChatBackgroundSheet = false
            },
            onDismiss = { showChatBackgroundSheet = false },
        )
    }

    // Tucked-away Setup Checklist & Storage Sheet
    if (showSetupAndStorageSheet) {
        SetupAndStorageSheet(
            state = state,
            onDismiss = { showSetupAndStorageSheet = false },
            onRefreshChecks = { viewModel.refreshAiCoreReadiness() },
            onChecklistAction = { action ->
                if (action == ChecklistAction.GRANT_ALL_FILES_ACCESS ||
                    action == ChecklistAction.OPEN_MODEL_PICKER ||
                    action == ChecklistAction.OPEN_ZIM_CATALOG
                ) {
                    showSetupAndStorageSheet = false
                }
                handleChecklistAction(action)
            },
            onConnectKiwix = {
                try {
                    openFolderTreeLauncher.launch(Uri.parse(StorageFilterRules.KIWIX_INITIAL_URI))
                } catch (t: Throwable) {
                    viewModel.reportUiError("Could not open folder picker: ${t.message ?: t.javaClass.simpleName}")
                }
            },
            onAddFolder = {
                try {
                    openFolderTreeLauncher.launch(null)
                } catch (t: Throwable) {
                    viewModel.reportUiError("Could not open folder picker: ${t.message ?: t.javaClass.simpleName}")
                }
            },
            onOpenAllFilesSettings = {
                if (state.hasAllFilesAccess) {
                    openAllFilesAccessSettings(context)?.let { viewModel.reportUiError(it) }
                } else {
                    showSetupAndStorageSheet = false
                    viewModel.showPermissionSheet()
                }
            },
            onRemoveFolder = { viewModel.removeGrantedFolder(it) },
            onToggleAutoLoad = { viewModel.setAutoLoadLastModel(it) },
            onReopenGuidedSetup = {
                showSetupAndStorageSheet = false
                viewModel.reopenOnboarding()
            },
        )
    }

    // SAF-blocked ZIM fallback dialog: Grant All-files OR Copy into WikiEdge storage
    state.pendingBlockedZim?.let { blocked ->
        BlockedZimFallbackDialog(
            displayName = blocked.displayName,
            sizeBytes = blocked.sizeBytes,
            freeStorageBytes = state.freeStorageBytes,
            onGrantAllFiles = {
                openAllFilesAccessSettings(context)?.let { viewModel.reportUiError(it) }
            },
            onCopyIntoAppStorage = { viewModel.importPendingBlockedZim() },
            onDismiss = { viewModel.dismissPendingBlockedZim() },
        )
    }

    // Confirmation dialog before opening/enabling externally shared files (ACTION_VIEW / ACTION_SEND)
    state.pendingExternalFile?.let { pending ->
        val isModel = pending.kind == IncomingFileKind.MODEL
        val sizeText = if (pending.sizeBytes > 0L) {
            StorageFilterRules.formatByteSize(pending.sizeBytes)
        } else {
            "Unknown size"
        }
        AlertDialog(
            onDismissRequest = { viewModel.dismissPendingExternalFile() },
            title = {
                Text(
                    text = if (isModel) "Load external AI model?" else "Add external ZIM archive?",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isModel) {
                            "An external app requested to load this model in WikiEdge:"
                        } else {
                            "An external app requested to add and enable this offline archive in WikiEdge:"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "${pending.displayName} ($sizeText)\nSource: ${pending.sourceLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isModel && pending.hasExistingModelNameCollision) {
                        Text(
                            text = "A model with this filename already exists in app storage. Confirming will import it under a separate filename so your existing model is kept intact.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    Text(
                        text = "Only confirm files from sources you trust.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.confirmPendingExternalFile() }) {
                    Text(if (isModel) "Load model" else "Add archive")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissPendingExternalFile() }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveModelCard(
    modelState: ModelState,
    metrics: Metrics,
    importProgress: ImportProgress.Copying?,
    quickLoadModel: DiscoveredModel?,
    hasAiCore: Boolean,
    gpuDisabled: Boolean,
    npuDisabled: Boolean,
    onQuickLoadModel: () -> Unit,
    onChangeModel: () -> Unit,
    onCancelImport: () -> Unit,
    onRetryNpu: () -> Unit,
    onRetryGpu: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isBusy = modelState is ModelState.Loading || importProgress != null

    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            1.dp,
            if (modelState is ModelState.Ready) {
                colorScheme.secondary.copy(alpha = 0.55f)
            } else {
                colorScheme.outline.copy(alpha = 0.5f)
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "AI Model",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }

                when (modelState) {
                    is ModelState.Ready -> StatusBadge(
                        text = "Ready · ${modelState.backend}",
                        bg = colorScheme.secondaryContainer,
                        fg = colorScheme.onSecondaryContainer,
                    )
                    is ModelState.Loading -> StatusBadge(
                        text = "Loading…",
                        bg = colorScheme.primaryContainer,
                        fg = colorScheme.onPrimaryContainer,
                    )
                    is ModelState.Error -> StatusBadge(
                        text = "Error",
                        bg = colorScheme.errorContainer,
                        fg = colorScheme.onErrorContainer,
                    )
                    ModelState.Idle -> StatusBadge(
                        text = "Not selected",
                        bg = colorScheme.surfaceVariant,
                        fg = colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Copy progress bar when importing SAF model
            if (importProgress != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Copying ${importProgress.fileName}…",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onCancelImport,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("Cancel", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    val fraction = importProgress.fraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    }
                    val copiedText = StorageFilterRules.formatByteSize(importProgress.bytesCopied)
                    val totalText = if (importProgress.totalBytes > 0L) {
                        " / ${StorageFilterRules.formatByteSize(importProgress.totalBytes)}"
                    } else {
                        ""
                    }
                    Text(
                        text = "$copiedText$totalText (copied once into app storage)",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }

            when (modelState) {
                is ModelState.Ready -> {
                    val modelDisplayName = AiCoreDiagnostics.profileFromModelPath(modelState.modelPath)?.displayName
                        ?: File(modelState.modelPath).name
                    Text(
                        text = modelDisplayName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val tokStr = if (metrics.tokensPerSecond > 0.0) {
                            val prefix = if (metrics.isEstimated) "~" else ""
                            "${prefix}${String.format(Locale.US, "%.1f", metrics.tokensPerSecond)} tok/s"
                        } else {
                            "—"
                        }
                        MetricPill("Speed", tokStr)
                        metrics.prefillTokensPerSecond?.let { prefill ->
                            MetricPill("Prefill", "${String.format(Locale.US, "%.1f", prefill)} tok/s")
                        }
                        metrics.timeToFirstTokenSec?.let { ttft ->
                            MetricPill("TTFT", "${String.format(Locale.US, "%.2f", ttft)}s")
                        }
                        MetricPill("Backend", modelState.backend)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (npuDisabled) {
                            TextButton(onClick = onRetryNpu) {
                                Text("Retry NPU")
                            }
                        }
                        if (gpuDisabled) {
                            TextButton(onClick = onRetryGpu) {
                                Text("Retry GPU")
                            }
                        }
                        FilledTonalButton(
                            onClick = onChangeModel,
                            enabled = !isBusy,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Change model")
                        }
                    }
                }

                is ModelState.Loading -> {
                    Text(
                        text = modelState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                    val p = modelState.progress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                    }
                }

                is ModelState.Error -> {
                    Text(
                        text = modelState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.error,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        if (npuDisabled) {
                            TextButton(onClick = onRetryNpu) { Text("Retry NPU") }
                        }
                        if (gpuDisabled) {
                            TextButton(onClick = onRetryGpu) { Text("Retry GPU") }
                        }
                        Button(onClick = onChangeModel) {
                            Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Change model")
                        }
                    }
                }

                ModelState.Idle -> {
                    if (quickLoadModel != null) {
                        Text(
                            text = "Found ${quickLoadModel.name} (${StorageFilterRules.formatByteSize(quickLoadModel.sizeBytes)}) on device — ready to load.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (npuDisabled) {
                                TextButton(onClick = onRetryNpu) { Text("Retry NPU") }
                            }
                            if (gpuDisabled) {
                                TextButton(onClick = onRetryGpu) { Text("Retry GPU") }
                            }
                            OutlinedButton(onClick = onChangeModel) {
                                Text("Other models")
                            }
                            Button(onClick = onQuickLoadModel) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Load model")
                            }
                        }
                    } else {
                        Text(
                            text = if (hasAiCore) {
                                "Choose built-in Pixel AI (0 GB extra storage) or download a free standalone .litertlm model."
                            } else {
                                "Download or select a free standalone .litertlm model to run 100% on-device."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        ) {
                            if (npuDisabled) {
                                TextButton(onClick = onRetryNpu) { Text("Retry NPU") }
                            }
                            if (gpuDisabled) {
                                TextButton(onClick = onRetryGpu) { Text("Retry GPU") }
                            }
                            Button(onClick = onChangeModel) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Choose model")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineSetupChecklistCard(
    checklist: List<SetupChecklistItem>,
    allPassed: Boolean,
    isChecking: Boolean,
    onRefreshChecks: () -> Unit,
    onChecklistAction: (ChecklistAction) -> Unit,
    onMarkDone: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val passedCount = checklist.count { it.status == CheckStatus.PASS }

    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            1.dp,
            if (allPassed) colorScheme.secondary.copy(alpha = 0.6f) else colorScheme.primary.copy(alpha = 0.5f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Checklist,
                        contentDescription = null,
                        tint = if (allPassed) colorScheme.secondary else colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Setup Checklist ($passedCount/${checklist.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (isChecking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else if (allPassed) {
                    FilledTonalButton(
                        onClick = onMarkDone,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text("Done", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    TextButton(
                        onClick = onRefreshChecks,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Re-check", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            for (item in checklist) {
                ChecklistItemRow(item = item, onAction = onChecklistAction)
            }
        }
    }
}

@Composable
private fun AssistantPersonalityRow(
    personality: com.dom.wikiedge.llm.AssistantPersonality,
    customNote: String,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val subtitle = if (personality == com.dom.wikiedge.llm.AssistantPersonality.CUSTOM && customNote.isNotBlank()) {
        "Custom · $customNote"
    } else {
        personality.displayName
    }
    Surface(
        color = colorScheme.surface.copy(alpha = 0.75f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Personality",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Choose assistant personality",
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun TuckedSetupAndStorageRow(
    checklist: List<SetupChecklistItem>,
    allPassed: Boolean,
    hasAllFilesAccess: Boolean,
    grantedFoldersCount: Int,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val passedCount = checklist.count { it.status == CheckStatus.PASS }

    Surface(
        color = colorScheme.surface.copy(alpha = 0.75f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (allPassed) Icons.Rounded.CheckCircle else Icons.Rounded.Tune,
                contentDescription = null,
                tint = if (allPassed) colorScheme.secondary else colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Setup & Storage",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                val statusText = buildString {
                    if (allPassed) {
                        append("All ${checklist.size} checks passed")
                    } else {
                        append("$passedCount/${checklist.size} checks passed")
                    }
                    append(if (hasAllFilesAccess) " · All-files ON" else " · All-files OFF")
                    if (grantedFoldersCount > 0) {
                        append(" · $grantedFoldersCount folder${if (grantedFoldersCount == 1) "" else "s"}")
                    }
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Open Setup and Storage",
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppUpdatesCard(
    currentVersion: String,
    updateState: AppUpdateState,
    onCheckForUpdates: () -> Unit,
    onDownloadAndInstall: (AppReleaseInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onInstallDownloaded: () -> Unit,
    onOpenReleasePage: (String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isHighlighted = updateState is AppUpdateState.Available ||
        updateState is AppUpdateState.Downloading ||
        updateState is AppUpdateState.ReadyToInstall

    Surface(
        color = colorScheme.surface.copy(alpha = 0.75f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (isHighlighted) colorScheme.primary.copy(alpha = 0.55f) else colorScheme.outline.copy(alpha = 0.35f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val (icon, tint) = when (updateState) {
                    is AppUpdateState.UpToDate -> Icons.Rounded.CheckCircle to colorScheme.secondary
                    is AppUpdateState.Error -> Icons.Rounded.ErrorOutline to colorScheme.error
                    is AppUpdateState.Available,
                    is AppUpdateState.Downloading,
                    is AppUpdateState.ReadyToInstall -> Icons.Rounded.SystemUpdate to colorScheme.primary
                    AppUpdateState.Idle,
                    AppUpdateState.Checking -> Icons.Rounded.SystemUpdate to colorScheme.onSurfaceVariant
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    val titleText = when (updateState) {
                        is AppUpdateState.Available -> "Update available · ${updateState.release.tagName}"
                        is AppUpdateState.Downloading -> "Downloading ${updateState.release.tagName}…"
                        is AppUpdateState.ReadyToInstall -> "Ready to install · ${updateState.release.tagName}"
                        else -> "App Updates"
                    }
                    val subtitleText = when (updateState) {
                        AppUpdateState.Idle -> "v$currentVersion · Offline until you check"
                        AppUpdateState.Checking -> "Checking GitHub Releases…"
                        is AppUpdateState.UpToDate -> "v$currentVersion · Up to date"
                        is AppUpdateState.Available -> buildString {
                            append("Installed v$currentVersion")
                            val size = updateState.release.apkAsset?.sizeBytes ?: -1L
                            if (size > 0L) {
                                append(" · ")
                                append(StorageFilterRules.formatByteSize(size))
                            }
                        }
                        is AppUpdateState.Downloading -> {
                            val got = StorageFilterRules.formatByteSize(updateState.bytesDownloaded)
                            if (updateState.totalBytes > 0L) {
                                "$got / ${StorageFilterRules.formatByteSize(updateState.totalBytes)}"
                            } else {
                                got
                            }
                        }
                        is AppUpdateState.ReadyToInstall -> if (updateState.sha256Verified) {
                            "SHA-256 verified · Tap Install to update"
                        } else {
                            "Downloaded · Tap Install to update"
                        }
                        is AppUpdateState.Error -> "v$currentVersion · Check failed"
                    }
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                when (updateState) {
                    AppUpdateState.Idle -> {
                        FilledTonalButton(
                            onClick = onCheckForUpdates,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Check for updates", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    AppUpdateState.Checking -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    is AppUpdateState.UpToDate -> {
                        TextButton(
                            onClick = onCheckForUpdates,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Check again", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    is AppUpdateState.Downloading -> {
                        TextButton(
                            onClick = onCancelDownload,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Cancel", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    is AppUpdateState.Error -> {
                        TextButton(
                            onClick = onCheckForUpdates,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Retry", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    is AppUpdateState.Available,
                    is AppUpdateState.ReadyToInstall -> {
                        // Primary actions rendered cleanly below.
                    }
                }
            }

            when (updateState) {
                is AppUpdateState.Available -> {
                    if (updateState.release.shortNotes.isNotBlank()) {
                        Text(
                            text = updateState.release.shortNotes,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (updateState.release.apkAsset != null) {
                            Button(onClick = { onDownloadAndInstall(updateState.release) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Download & install")
                            }
                        }
                        OutlinedButton(onClick = { onOpenReleasePage(updateState.release.htmlUrl) }) {
                            Text("View on GitHub")
                        }
                    }
                }
                is AppUpdateState.Downloading -> {
                    val fraction = updateState.fraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    }
                    Text(
                        text = if (updateState.release.apkAsset?.sha256Hex != null) {
                            "Verifying SHA-256 digest automatically when download finishes."
                        } else {
                            "Android will verify the app signing key before installing."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
                is AppUpdateState.ReadyToInstall -> {
                    if (updateState.awaitingInstallPermission) {
                        Text(
                            text = "Allow \"Install unknown apps\" for WikiEdge in Settings, then return here to finish installing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.tertiary,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onInstallDownloaded) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Install ${updateState.release.tagName}")
                        }
                        OutlinedButton(onClick = { onOpenReleasePage(updateState.release.htmlUrl) }) {
                            Text("View on GitHub")
                        }
                    }
                }
                is AppUpdateState.Error -> {
                    Text(
                        text = updateState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.error,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val failedRelease = updateState.release
                        if (failedRelease?.apkAsset != null) {
                            FilledTonalButton(onClick = { onDownloadAndInstall(failedRelease) }) {
                                Text("Retry download")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                onOpenReleasePage(
                                    failedRelease?.htmlUrl ?: UpdateReleaseParser.RELEASES_PAGE_URL,
                                )
                            },
                        ) {
                            Text("Open Releases")
                        }
                    }
                }
                AppUpdateState.Idle,
                AppUpdateState.Checking,
                is AppUpdateState.UpToDate -> Unit
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPickerSheet(
    state: VaultUiState,
    onDismiss: () -> Unit,
    onUseAiCoreProfile: (AiCoreProfile) -> Unit,
    onLoadLocalModel: (DiscoveredModel) -> Unit,
    onPickModelFile: () -> Unit,
    onRefreshAiCore: () -> Unit,
    onGrantAllFiles: () -> Unit,
    onDownloadStarted: (CatalogModel) -> Unit,
    onToggleAutoLoad: (Boolean) -> Unit,
    onError: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme
    val isBusy = state.modelState is ModelState.Loading || state.importProgress != null
    val hasAvailableAiCore = state.aiCoreReadiness.profiles.values.any { it.isAvailable }
    var showCatalog by rememberSaveable { mutableStateOf(!hasAvailableAiCore && state.discoveredModels.none { it.supported }) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Choose AI Model",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (state.aiCoreReadiness.isChecking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(
                        onClick = onRefreshAiCore,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Refresh", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            // 1. Built-in Pixel AICore (only shown when AICore is installed or still probing)
            if (state.aiCoreReadiness.aicoreInstalled || state.aiCoreReadiness.isChecking) {
                Text(
                    text = "Built-in Pixel AI (AICore · 0 GB app storage)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Runs on-device via Google's Android System AICore service. For strictly in-process inference with zero system IPC, use a standalone .litertlm model below.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                )

                for (profile in AiCoreProfile.entries) {
                    val probe = state.aiCoreReadiness.probeFor(profile)
                    val isActive = state.activeModelPath == AiCoreDiagnostics.modelPathFor(profile)
                    Surface(
                        color = colorScheme.background,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isActive) colorScheme.secondary.copy(alpha = 0.7f) else colorScheme.outline.copy(alpha = 0.4f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = profile.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = probe.baseModelName?.let { "$it · ${profile.subtitle}" } ?: profile.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colorScheme.onSurfaceVariant,
                                )
                            }
                            when {
                                isActive -> StatusBadge(
                                    text = "Active",
                                    bg = colorScheme.secondaryContainer,
                                    fg = colorScheme.onSecondaryContainer,
                                )
                                probe.isAvailable -> Button(
                                    onClick = { onUseAiCoreProfile(profile) },
                                    enabled = !isBusy,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    Text("Use")
                                }
                                probe.isDownloadable || probe.isDownloading -> FilledTonalButton(
                                    onClick = { onUseAiCoreProfile(profile) },
                                    enabled = !isBusy,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(if (probe.isDownloading) "Syncing…" else "Download")
                                }
                                else -> OutlinedButton(
                                    onClick = { onUseAiCoreProfile(profile) },
                                    enabled = !isBusy && state.aiCoreReadiness.aicoreInstalled,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text("Try")
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))
            }

            // 2. Local Standalone .litertlm Models
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Local Model Files (.litertlm)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = onPickModelFile,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Pick file")
                }
            }

            if (state.discoveredModels.isNotEmpty()) {
                for (model in state.discoveredModels) {
                    val activePath = state.activeModelPath
                    val isActive = activePath != null && (
                        activePath == model.uriOrPath ||
                            (!model.isFilePath && activePath.substringAfterLast('/') == model.name)
                        )
                    DiscoveredModelRow(
                        model = model,
                        isActive = isActive,
                        isBusy = isBusy,
                        onLoad = { onLoadLocalModel(model) },
                    )
                }
            } else {
                Text(
                    text = "No standalone .litertlm files found on device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }

            // 3. Collapsible Download Catalog (quota-free / GrapheneOS backup)
            OutlinedButton(
                onClick = { showCatalog = !showCatalog },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = if (showCatalog) Icons.Rounded.ExpandLess else Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (showCatalog) "Hide standalone downloads" else "Download standalone .litertlm model")
            }

            AnimatedVisibility(visible = showCatalog) {
                ModelCatalogCard(
                    catalogModels = state.catalogModels,
                    discoveredModels = state.discoveredModels,
                    isTensorG5 = state.isTensorG5,
                    hasAllFilesAccess = state.hasAllFilesAccess,
                    isScanning = state.isScanning,
                    onGrant = onGrantAllFiles,
                    onDownloadStarted = onDownloadStarted,
                    onError = onError,
                )
            }

            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-load last model on startup",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Restore your active model automatically",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.autoLoadLastModel,
                    onCheckedChange = onToggleAutoLoad,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SetupAndStorageSheet(
    state: VaultUiState,
    onDismiss: () -> Unit,
    onRefreshChecks: () -> Unit,
    onChecklistAction: (ChecklistAction) -> Unit,
    onConnectKiwix: () -> Unit,
    onAddFolder: () -> Unit,
    onOpenAllFilesSettings: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onToggleAutoLoad: (Boolean) -> Unit,
    onReopenGuidedSetup: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme
    val passedCount = state.setupChecklist.count { it.status == CheckStatus.PASS }
    var showStorageHelp by rememberSaveable { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Setup & Storage",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (state.aiCoreReadiness.isChecking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(
                        onClick = onRefreshChecks,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Re-check", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Text(
                text = "Setup Checklist ($passedCount/${state.setupChecklist.size} verified)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurfaceVariant,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in state.setupChecklist) {
                    ChecklistItemRow(item = item, onAction = onChecklistAction)
                }
            }

            if (state.aiCoreReadiness.aicoreInstalled) {
                Text(
                    text = "Note: Pixel AICore runs locally on the NPU (0 GB app storage) with a daily battery quota and built-in safety filters. Switch to any standalone .litertlm model anytime via Change model.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = "Standalone .litertlm models run 100% inside WikiEdge with zero Google services, zero daily quota, and automatic NPU → GPU → CPU acceleration.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Storage & Library Folders",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant,
                )
                StatusBadge(
                    text = if (state.hasAllFilesAccess) "All-files ON" else "All-files OFF",
                    bg = if (state.hasAllFilesAccess) colorScheme.secondaryContainer else colorScheme.surfaceVariant,
                    fg = if (state.hasAllFilesAccess) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onOpenAllFilesSettings) {
                    Icon(Icons.Rounded.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.hasAllFilesAccess) "Manage all-files" else "Grant all-files")
                }
                OutlinedButton(onClick = onConnectKiwix) {
                    Icon(Icons.Rounded.FolderSpecial, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Kiwix folder")
                }
                FilledTonalButton(onClick = onAddFolder) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add folder")
                }
            }

            if (state.grantedFolders.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (folder in state.grantedFolders) {
                        GrantedFolderRow(folder = folder, onRemove = { onRemoveFolder(folder.uri) })
                    }
                }
            }

            TextButton(
                onClick = { showStorageHelp = !showStorageHelp },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            ) {
                Text("How Android storage access works", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = if (showStorageHelp) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }

            AnimatedVisibility(visible = showStorageHelp) {
                Text(
                    text = "• With All-files access, WikiEdge scans Kiwix, Download, Documents, and Models automatically.\n" +
                        "• Without it, Android restricts direct file paths for libzim — folder picking is a fallback.\n" +
                        "• Android/data (app-private storage, e.g. AI Edge Gallery) cannot be read by other apps.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-load last model on startup",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Automatically restore your active model on launch",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.autoLoadLastModel,
                    onCheckedChange = onToggleAutoLoad,
                )
            }

            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))

            OutlinedButton(
                onClick = onReopenGuidedSetup,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Open Guided Setup Walkthrough")
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun GrantedFolderRow(
    folder: GrantedFolder,
    onRemove: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (folder.accessible) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = if (folder.accessible) colorScheme.secondary else colorScheme.error,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.displayName,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!folder.accessible) {
                Text(
                    text = "Permission revoked — reconnect folder",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.error,
                )
            }
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Remove folder",
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun VaultErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Dismiss error", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun OfflineKnowledgeHeaderRow(
    countLabel: String,
    onGetWikis: () -> Unit,
    onAddZim: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Offline Knowledge",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = countLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onGetWikis,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Get wikis")
            }
            TextButton(
                onClick = onAddZim,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Add .zim")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyKnowledgeCard(
    isScanning: Boolean,
    hasAllFilesAccess: Boolean,
    onBrowseKnowledgeBanks: () -> Unit,
    onPickZim: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surface.copy(alpha = 0.75f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = when {
                    isScanning -> "Looking for offline .zim knowledge banks…"
                    hasAllFilesAccess ->
                        "No offline .zim sources found yet. Add Wikipedia, WikiMed, iFixit repair guides, travel guides, coding Q&A, or any .zim file — WikiEdge searches across all of them."
                    else ->
                        "Add any .zim file as an offline knowledge bank — download directly in your browser (no Kiwix app needed) or pick an existing .zim file."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
            if (!isScanning) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(onClick = onBrowseKnowledgeBanks) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Get offline wikis")
                    }
                    OutlinedButton(onClick = onPickZim) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Pick .zim file")
                    }
                }
            }
        }
    }
}

@Composable
private fun ZimImportProgressCard(
    progress: ImportProgress.Copying,
    onCancel: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Copying ${progress.fileName} into WikiEdge…",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onCancel,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("Cancel", style = MaterialTheme.typography.labelSmall)
                }
            }
            val fraction = progress.fraction
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }
            val copiedText = StorageFilterRules.formatByteSize(progress.bytesCopied)
            val totalText = if (progress.totalBytes > 0L) {
                " / ${StorageFilterRules.formatByteSize(progress.totalBytes)}"
            } else {
                ""
            }
            Text(
                text = "$copiedText$totalText (copied once into app storage so no extra permission is needed)",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Shown when a user declines All-files access and picks/opens a `.zim` file whose SAF descriptor
 * Android refuses to re-open. Gives a clean two-path choice: grant All-files (opens in place)
 * OR copy the `.zim` into WikiEdge app storage (zero extra permissions).
 */
@Composable
fun BlockedZimFallbackDialog(
    displayName: String,
    sizeBytes: Long,
    freeStorageBytes: Long,
    onGrantAllFiles: () -> Unit,
    onCopyIntoAppStorage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sizeLabel = if (sizeBytes > 0L) StorageFilterRules.formatByteSize(sizeBytes) else "Unknown size"
    val freeLabel = if (freeStorageBytes > 0L) StorageFilterRules.formatByteSize(freeStorageBytes) else null
    val isLarge = sizeBytes > 2L * 1024L * 1024L * 1024L // > 2 GB

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Choose how to open $displayName",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Android blocks opening .zim files directly through the file picker without All-files access. You have two options:",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "• Grant All-files access (recommended for large archives): opens \"$displayName\" ($sizeLabel) in place with zero extra disk space.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = buildString {
                        append("• Copy into WikiEdge storage (no extra permission): copies ")
                        append(sizeLabel)
                        append(" into app storage once")
                        if (freeLabel != null) {
                            append(" ($freeLabel free)")
                        }
                        append(".")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isLarge) {
                    Text(
                        text = "Tip: Because this archive is over 2 GB, granting All-files access avoids duplicating it on your phone.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onCopyIntoAppStorage) {
                Text("Copy into app")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
                FilledTonalButton(onClick = onGrantAllFiles) {
                    Text("Grant all-files")
                }
            }
        },
    )
}

@Composable
private fun DiscoveredModelRow(
    model: DiscoveredModel,
    isActive: Boolean,
    isBusy: Boolean,
    onLoad: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.background,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (isActive) colorScheme.secondary.copy(alpha = 0.7f) else colorScheme.outline.copy(alpha = 0.4f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (model.supported) 1f else 0.55f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = model.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusBadge(
                        text = StorageFilterRules.formatByteSize(model.sizeBytes),
                        bg = colorScheme.surfaceVariant,
                        fg = colorScheme.onSurfaceVariant,
                    )
                    StatusBadge(
                        text = if (model.isFilePath) model.origin.badge else "${model.origin.badge} · copies once",
                        bg = colorScheme.primaryContainer.copy(alpha = 0.6f),
                        fg = colorScheme.onPrimaryContainer,
                    )
                }
                if (!model.supported) {
                    Text(
                        text = "Not supported by LiteRT-LM (MediaPipe .task format)",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.error,
                    )
                }
            }

            if (!model.supported) {
                // Unsupported format
            } else if (isActive) {
                StatusBadge(
                    text = "Active",
                    bg = colorScheme.secondaryContainer,
                    fg = colorScheme.onSecondaryContainer,
                )
            } else {
                FilledTonalButton(
                    onClick = onLoad,
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Use")
                }
            }
        }
    }
}

@Composable
private fun DiscoveredZimRow(
    item: VaultZimItem,
    onToggle: (Boolean) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isMed = item.sourceLabel.contains("med", ignoreCase = true)

    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (item.isEnabled) colorScheme.primary.copy(alpha = 0.55f) else colorScheme.outline.copy(alpha = 0.4f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                contentDescription = null,
                tint = if (item.isEnabled) colorScheme.primary else colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusBadge(
                        text = item.sourceLabel,
                        bg = if (isMed) colorScheme.secondaryContainer else colorScheme.primaryContainer,
                        fg = if (isMed) colorScheme.onSecondaryContainer else colorScheme.onPrimaryContainer,
                    )
                    StatusBadge(
                        text = StorageFilterRules.formatByteSize(item.sizeBytes),
                        bg = colorScheme.surfaceVariant,
                        fg = colorScheme.onSurfaceVariant,
                    )
                    if (item.isLoaded && item.articleCount > 0) {
                        Text(
                            text = "${formatCompactCount(item.articleCount)} articles",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (item.isOpening) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.5.dp,
                )
            } else {
                Switch(
                    checked = item.isEnabled,
                    onCheckedChange = onToggle,
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(
    text: String,
    bg: androidx.compose.ui.graphics.Color,
    fg: androidx.compose.ui.graphics.Color,
) {
    Surface(
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun MetricPill(label: String, value: String) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$label:",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
        }
    }
}

private fun formatCompactCount(count: Int): String = when {
    count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
    count >= 1_000 -> String.format(Locale.US, "%.1fK", count / 1_000.0)
    else -> count.toString()
}

@Composable
private fun ActionBanner(
    text: String,
    actionLabel: String,
    isError: Boolean,
    onAction: () -> Unit,
    onDismiss: (() -> Unit)?,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = if (isError) colorScheme.errorContainer else colorScheme.tertiaryContainer,
        contentColor = if (isError) colorScheme.onErrorContainer else colorScheme.onTertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isError) Icons.Rounded.WarningAmber else Icons.Rounded.AdminPanelSettings,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAction) {
                Text(actionLabel, fontWeight = FontWeight.Bold)
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun ScanProgressRow(progress: ScanProgress) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "Scanning… ${String.format(Locale.US, "%,d", progress.foldersScanned)} folders · ${progress.phase}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun ActiveDownloadsCard(
    downloads: List<InProgressDownload>,
    isScanning: Boolean,
    onCheckNow: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.primaryContainer.copy(alpha = 0.35f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        text = "Downloading in browser…",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TextButton(
                    onClick = onCheckNow,
                    enabled = !isScanning,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("Check now", style = MaterialTheme.typography.labelMedium)
                }
            }
            for (dl in downloads) {
                Text(
                    text = "${dl.name} (${StorageFilterRules.formatByteSize(dl.sizeBytes)})",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelCatalogCard(
    catalogModels: List<CatalogModel>,
    discoveredModels: List<DiscoveredModel>,
    isTensorG5: Boolean,
    hasAllFilesAccess: Boolean,
    isScanning: Boolean,
    onGrant: () -> Unit,
    onDownloadStarted: (CatalogModel) -> Unit,
    onError: (String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val context = LocalContext.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!hasAllFilesAccess) {
            Surface(
                color = colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Grant All-files access so downloaded models in Download/ appear automatically.",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onGrant,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("Grant", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        for (model in catalogModels) {
            val isDownloaded = discoveredModels.any {
                it.supported && it.name.equals(model.fileName, ignoreCase = true)
            }
            CatalogModelRow(
                model = model,
                isTensorG5 = isTensorG5,
                isDownloaded = isDownloaded,
                onDownload = {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(model.downloadUrl))
                                .addCategory(Intent.CATEGORY_BROWSABLE),
                        )
                        onDownloadStarted(model)
                    } catch (t: Throwable) {
                        onError("No browser available to start download: ${t.message ?: t.javaClass.simpleName}")
                    }
                },
            )
        }

        Text(
            text = if (isScanning) {
                "Scanning Download/… Downloads open in your browser (zero login, Apache-2.0) and appear automatically."
            } else {
                "Downloads open in your browser (zero login, Apache-2.0) straight to Download/. WikiEdge stays 100% offline."
            },
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogModelRow(
    model: CatalogModel,
    isTensorG5: Boolean,
    isDownloaded: Boolean,
    onDownload: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.background,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            1.dp,
            if (model.recommended) colorScheme.primary.copy(alpha = 0.55f) else colorScheme.outline.copy(alpha = 0.35f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = model.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (model.recommended) {
                        StatusBadge(
                            text = if (isTensorG5 && model.requiresTensorG5) "Recommended · Pixel 10" else "Recommended",
                            bg = colorScheme.secondaryContainer,
                            fg = colorScheme.onSecondaryContainer,
                        )
                    }
                    StatusBadge(
                        text = model.sizeLabel,
                        bg = colorScheme.surfaceVariant,
                        fg = colorScheme.onSurfaceVariant,
                    )
                    StatusBadge(
                        text = model.backendHint,
                        bg = colorScheme.primaryContainer.copy(alpha = 0.7f),
                        fg = colorScheme.onPrimaryContainer,
                    )
                }
                Text(
                    text = model.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }

            if (isDownloaded) {
                StatusBadge(
                    text = "Downloaded",
                    bg = colorScheme.secondaryContainer,
                    fg = colorScheme.onSecondaryContainer,
                )
            } else {
                FilledTonalButton(
                    onClick = onDownload,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Get", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun ChecklistItemRow(
    item: SetupChecklistItem,
    onAction: (ChecklistAction) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(colorScheme.background)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (item.status) {
            CheckStatus.PASS -> Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Verified",
                tint = colorScheme.secondary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp),
            )
            CheckStatus.ACTION_REQUIRED -> Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = "Action required",
                tint = colorScheme.error,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp),
            )
            CheckStatus.WARNING -> Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = "Warning",
                tint = colorScheme.tertiary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp),
            )
            CheckStatus.UNAVAILABLE -> Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = "Unavailable",
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp),
            )
            CheckStatus.CHECKING -> CircularProgressIndicator(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(16.dp),
                strokeWidth = 2.dp,
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Text(
                text = item.detail,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
            )
        }

        val action = item.action
        val actionLabel = item.actionLabel
        if (action != null && !actionLabel.isNullOrBlank()) {
            TextButton(
                onClick = { onAction(action) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun ChatBackgroundRow(
    currentStyle: ChatBackgroundStyle,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surface.copy(alpha = 0.75f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Chat Background",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = currentStyle.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Choose chat background",
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatBackgroundPickerSheet(
    currentStyle: ChatBackgroundStyle,
    onSelect: (ChatBackgroundStyle) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Chat Background",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Choose the ambient background animation behind your main chat screen.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
            for (style in ChatBackgroundStyle.entries) {
                val isSelected = style == currentStyle
                Surface(
                    onClick = { onSelect(style) },
                    color = if (isSelected) colorScheme.primaryContainer.copy(alpha = 0.35f) else colorScheme.background,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        width = if (isSelected) 1.25.dp else 1.dp,
                        color = if (isSelected) colorScheme.primary else colorScheme.outline.copy(alpha = 0.4f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = style.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSelected) colorScheme.primary else colorScheme.onSurface,
                            )
                            Text(
                                text = style.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Selected",
                                tint = colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
        }
    }
}

private fun openDeveloperOptionsSettings(context: Context): String? {
    return try {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        null
    } catch (_: Throwable) {
        try {
            context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            "Developer options not enabled yet — tap Build number 7 times in About phone, then open System → Developer options → AICore Settings."
        } catch (t: Throwable) {
            "Open Settings → System → Developer options → AICore Settings (${t.message ?: t.javaClass.simpleName})."
        }
    }
}

private fun openAiCorePlayStoreOrSettings(context: Context): String? {
    val pkg = AiCoreDiagnostics.AICORE_PACKAGE_NAME
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
        null
    } catch (_: Throwable) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")),
            )
            null
        } catch (t: Throwable) {
            "Could not open Android System AICore: ${t.message ?: t.javaClass.simpleName}"
        }
    }
}
