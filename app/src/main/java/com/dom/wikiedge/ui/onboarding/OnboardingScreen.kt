package com.dom.wikiedge.ui.onboarding

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dom.wikiedge.llm.AiCoreProfile
import com.dom.wikiedge.llm.ImportProgress
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.storage.CatalogModel
import com.dom.wikiedge.storage.StorageFilterRules
import com.dom.wikiedge.ui.openAllFilesAccessSettings
import com.dom.wikiedge.ui.vault.BlockedZimFallbackDialog
import com.dom.wikiedge.ui.vault.VaultUiState
import com.dom.wikiedge.ui.vault.VaultViewModel
import com.dom.wikiedge.ui.vault.ZimCatalogContent

/**
 * Guided first-run setup flow for brand-new users who do not yet have a downloaded AI model,
 * `.zim` knowledge banks, or Kiwix installed.
 *
 * Respects WikiEdge's zero-`INTERNET` guarantee: explains why downloads happen in the phone's
 * browser (or Android System AICore), recommends the single cleanest AI path for the current
 * device, lets users browse and download any `.zim` knowledge bank without Kiwix, and
 * auto-loads / auto-enables finished downloads on return.
 */
@Composable
fun OnboardingScreen(
    viewModel: VaultViewModel,
    onFinished: (openVault: Boolean) -> Unit,
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var step by rememberSaveable { mutableStateOf(OnboardingStep.WELCOME) }
    var autoAdvancedFromStorage by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = step != OnboardingStep.WELCOME) {
        step = when (step) {
            OnboardingStep.WELCOME -> OnboardingStep.WELCOME
            OnboardingStep.STORAGE -> OnboardingStep.WELCOME
            OnboardingStep.MODEL -> if (state.hasAllFilesAccess) OnboardingStep.WELCOME else OnboardingStep.STORAGE
            OnboardingStep.KNOWLEDGE -> OnboardingStep.MODEL
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage
        if (!msg.isNullOrBlank()) {
            onShowSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    // If user grants All-files access while on Step 1, smoothly advance straight to Step 2.
    LaunchedEffect(step, state.hasAllFilesAccess) {
        if (step == OnboardingStep.STORAGE && state.hasAllFilesAccess && !autoAdvancedFromStorage) {
            autoAdvancedFromStorage = true
            step = OnboardingStep.MODEL
        }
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

    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colorScheme.background)
            .statusBarsPadding(),
    ) {
        // Top progress header
        OnboardingTopBar(
            step = step,
            onBack = {
                step = when (step) {
                    OnboardingStep.WELCOME -> OnboardingStep.WELCOME
                    OnboardingStep.STORAGE -> OnboardingStep.WELCOME
                    OnboardingStep.MODEL -> if (state.hasAllFilesAccess) OnboardingStep.WELCOME else OnboardingStep.STORAGE
                    OnboardingStep.KNOWLEDGE -> OnboardingStep.MODEL
                }
            },
            onSkip = {
                viewModel.skipOnboarding()
                onFinished(false)
            },
        )

        if (!state.bannerError.isNullOrBlank()) {
            Surface(
                color = colorScheme.errorContainer,
                contentColor = colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = state.bannerError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { viewModel.dismissBannerError() }) {
                        Text("Dismiss")
                    }
                }
            }
        }

        // Scrollable step body
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when (step) {
                OnboardingStep.WELCOME -> WelcomeStepContent(
                    hasAllFilesAccess = state.hasAllFilesAccess,
                    hasAiCore = state.aiCoreReadiness.aicoreInstalled,
                    onStart = {
                        step = if (state.hasAllFilesAccess) {
                            OnboardingStep.MODEL
                        } else {
                            OnboardingStep.STORAGE
                        }
                    },
                    onSkip = {
                        viewModel.skipOnboarding()
                        onFinished(false)
                    },
                )

                OnboardingStep.STORAGE -> StorageStepContent(
                    hasAllFilesAccess = state.hasAllFilesAccess,
                    onGrantAllFiles = {
                        openAllFilesAccessSettings(context)?.let { viewModel.reportUiError(it) }
                    },
                    onContinue = { step = OnboardingStep.MODEL },
                )

                OnboardingStep.MODEL -> ModelStepContent(
                    state = state,
                    onLoadAiCore = { viewModel.loadAiCoreProfile(it) },
                    onLoadLocalModel = { viewModel.loadModel(it) },
                    onDownloadCatalogModel = { model ->
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(model.downloadUrl))
                                    .addCategory(Intent.CATEGORY_BROWSABLE),
                            )
                            viewModel.onBrowserDownloadStarted(model)
                        } catch (t: Throwable) {
                            viewModel.reportUiError(
                                "No browser available to start download: ${t.message ?: t.javaClass.simpleName}",
                            )
                        }
                    },
                    onPickModelFile = {
                        try {
                            pickModelLauncher.launch(arrayOf("*/*"))
                        } catch (t: Throwable) {
                            viewModel.reportUiError("Could not open file picker: ${t.message ?: t.javaClass.simpleName}")
                        }
                    },
                    onCancelImport = { viewModel.cancelModelImport() },
                    onCheckNow = { viewModel.rescan(autoRestoreEnabledZims = false, includeSweep = false) },
                    onNext = { step = OnboardingStep.KNOWLEDGE },
                )

                OnboardingStep.KNOWLEDGE -> KnowledgeStepContent(
                    state = state,
                    onBrowseStarted = { viewModel.onZimCatalogBrowseStarted(it) },
                    onPickZimFile = {
                        try {
                            pickZimsLauncher.launch(arrayOf("*/*"))
                        } catch (t: Throwable) {
                            viewModel.reportUiError("Could not open ZIM picker: ${t.message ?: t.javaClass.simpleName}")
                        }
                    },
                    onGrantAllFiles = {
                        openAllFilesAccessSettings(context)?.let { viewModel.reportUiError(it) }
                    },
                    onCancelZimImport = { viewModel.cancelZimImport() },
                    onCheckNow = { viewModel.rescan(autoRestoreEnabledZims = false, includeSweep = false) },
                    onError = { viewModel.reportUiError(it) },
                    onFinish = {
                        val openVault = state.modelState !is ModelState.Ready
                        viewModel.completeOnboarding()
                        onFinished(openVault)
                    },
                )
            }
        }
    }

    // Blocked SAF ZIM fallback dialog right inside onboarding too!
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
}

@Composable
private fun OnboardingTopBar(
    step: OnboardingStep,
    onBack: () -> Unit,
    onSkip: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val stepIndex = when (step) {
        OnboardingStep.WELCOME -> 0
        OnboardingStep.STORAGE -> 1
        OnboardingStep.MODEL -> 2
        OnboardingStep.KNOWLEDGE -> 3
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (step != OnboardingStep.WELCOME) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(48.dp))
            }

            Text(
                text = if (stepIndex == 0) "WikiEdge Setup" else "Step $stepIndex of 3",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurfaceVariant,
            )

            TextButton(onClick = onSkip) {
                Text("Skip")
            }
        }

        if (stepIndex > 0) {
            LinearProgressIndicator(
                progress = { stepIndex / 3f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp),
            )
        }
    }
}

@Composable
private fun WelcomeStepContent(
    hasAllFilesAccess: Boolean,
    hasAiCore: Boolean,
    onStart: () -> Unit,
    onSkip: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(modifier = Modifier.height(8.dp))

        Icon(
            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(48.dp),
        )

        Text(
            text = "Private AI + Offline Knowledge Banks",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        Text(
            text = "WikiEdge runs completely on your phone with zero internet permission. Plug in any offline .zim knowledge bank — Wikipedia, medical guides, repair manuals, travel guides, or coding Q&A — and ask questions anywhere, even in airplane mode.",
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(4.dp))

        FeatureHighlightCard(
            icon = Icons.Rounded.CloudOff,
            title = "Zero Internet Permission",
            body = if (hasAiCore) {
                "Your chats never leave your phone. One-time downloads happen in your phone's browser (or built-in Pixel AI)."
            } else {
                "Your chats never leave your phone. One-time model and wiki downloads happen in your phone's browser."
            },
        )
        FeatureHighlightCard(
            icon = Icons.Rounded.Memory,
            title = "1. Activate an On-Device AI Brain",
            body = if (hasAiCore) {
                "Use built-in Pixel AI (0 GB extra storage) or download a free open-weights Gemma model directly in your browser."
            } else {
                "Download a free open-weights Gemma or Qwen .litertlm model directly in your browser — runs 100% locally with zero Google services."
            },
        )
        FeatureHighlightCard(
            icon = Icons.AutoMirrored.Rounded.MenuBook,
            title = "2. Add Any Offline Source (.zim)",
            body = "No Kiwix app needed. Download a compact starter wiki or full encyclopedias, and the AI cites exact articles.",
        )

        Spacer(modifier = Modifier.weight(1f))

        Button(
            onClick = onStart,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (hasAllFilesAccess) "Get Started" else "Set Up WikiEdge")
            Spacer(modifier = Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
        }

        TextButton(
            onClick = onSkip,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("I already have files — open app")
        }
    }
}

@Composable
private fun StorageStepContent(
    hasAllFilesAccess: Boolean,
    onGrantAllFiles: () -> Unit,
    onContinue: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.FolderOpen,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(40.dp),
        )

        Text(
            text = "Detect downloads automatically",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        Text(
            text = "Because WikiEdge has zero internet permission, models and offline wikis download through your phone's browser into your Download folder.",
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant,
        )

        Surface(
            color = colorScheme.surface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Why All-files access helps:",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "• The instant a download finishes in your browser, WikiEdge detects and activates it automatically.\n" +
                        "• Multi-GB models and .zim archives open directly in place without copying them twice.\n" +
                        "• WikiEdge only reads files and has no network access to send anything off your phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }

        Text(
            text = "On the next screen, switch on \"Allow access to manage all files\", then press Back — setup will continue automatically.",
            style = MaterialTheme.typography.labelMedium,
            color = colorScheme.primary,
        )

        Spacer(modifier = Modifier.weight(1f))

        if (hasAllFilesAccess) {
            Button(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Access Granted — Continue")
            }
        } else {
            Button(
                onClick = onGrantAllFiles,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Allow Automatic Detection")
            }
            OutlinedButton(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Skip — I'll pick files manually")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelStepContent(
    state: VaultUiState,
    onLoadAiCore: (AiCoreProfile) -> Unit,
    onLoadLocalModel: (com.dom.wikiedge.storage.DiscoveredModel) -> Unit,
    onDownloadCatalogModel: (CatalogModel) -> Unit,
    onPickModelFile: () -> Unit,
    onCancelImport: () -> Unit,
    onCheckNow: () -> Unit,
    onNext: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var showOtherOptions by rememberSaveable { mutableStateOf(false) }

    val recommendation = remember(
        state.modelState,
        state.aiCoreReadiness,
        state.discoveredModels,
        state.catalogModels,
        state.isTensorG5,
    ) {
        OnboardingAdvisor.recommendModelOption(
            modelState = state.modelState,
            aiCoreReadiness = state.aiCoreReadiness,
            discoveredModels = state.discoveredModels,
            catalogModels = state.catalogModels,
            isTensorG5 = state.isTensorG5,
        )
    }

    val isBusy = state.modelState is ModelState.Loading || state.importProgress != null
    val modelDownloads = state.activeDownloads.filter { it.isModel }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Activate your AI Brain",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            OnboardingAdvisor.formatFreeStorageLabel(state.freeStorageBytes)?.let { free ->
                Surface(
                    color = colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = free,
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }

        Text(
            text = "We picked the smoothest option for your phone. You can switch models anytime later in Vault.",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )

        // Loading / copying progress
        if (state.importProgress != null) {
            ImportProgressCard(
                label = "Copying model into WikiEdge storage…",
                progress = state.importProgress,
                onCancel = onCancelImport,
            )
        } else if (state.modelState is ModelState.Loading) {
            Surface(
                color = colorScheme.primaryContainer.copy(alpha = 0.35f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = state.modelState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    val p = state.modelState.progress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    }
                }
            }
        }

        // Single tailored recommendation card
        when (recommendation) {
            is RecommendedModelOption.AlreadyActive -> {
                Surface(
                    color = colorScheme.secondaryContainer.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colorScheme.secondary.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = colorScheme.secondary,
                            modifier = Modifier.size(28.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "AI Model Ready!",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${recommendation.displayName} · ${recommendation.backend}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            is RecommendedModelOption.ExistingLocalFile -> {
                RecommendedActionCard(
                    badge = "Found on device · Ready now",
                    title = recommendation.model.name,
                    subtitle = "${StorageFilterRules.formatByteSize(recommendation.model.sizeBytes)} · Already downloaded in ${recommendation.model.folderHint}.",
                    buttonLabel = "Load Model",
                    buttonIcon = Icons.Rounded.AutoAwesome,
                    enabled = !isBusy,
                    onClick = { onLoadLocalModel(recommendation.model) },
                )
            }

            is RecommendedModelOption.AiCoreReady -> {
                RecommendedActionCard(
                    badge = "Recommended · 0 GB extra storage",
                    title = recommendation.profile.displayName,
                    subtitle = "Built into your Pixel's NPU — activates in seconds with zero extra download.",
                    buttonLabel = "Activate Built-in AI",
                    buttonIcon = Icons.Rounded.AutoAwesome,
                    enabled = !isBusy,
                    onClick = { onLoadAiCore(recommendation.profile) },
                )
            }

            is RecommendedModelOption.AiCoreDownloadable -> {
                RecommendedActionCard(
                    badge = "Recommended · 0 GB app storage",
                    title = recommendation.profile.displayName,
                    subtitle = "Managed by Android System AICore on your NPU. One tap downloads and activates it directly.",
                    buttonLabel = "Download Built-in AI",
                    buttonIcon = Icons.Rounded.Download,
                    enabled = !isBusy,
                    onClick = { onLoadAiCore(recommendation.profile) },
                )
            }

            is RecommendedModelOption.AiCoreDownloading -> {
                RecommendedActionCard(
                    badge = "System AICore syncing",
                    title = recommendation.profile.displayName,
                    subtitle = "Android is downloading the built-in model in the background. Tap below to track progress and activate.",
                    buttonLabel = "Track & Activate",
                    buttonIcon = Icons.Rounded.AutoAwesome,
                    enabled = !isBusy,
                    onClick = { onLoadAiCore(recommendation.profile) },
                )
            }

            is RecommendedModelOption.BrowserDownload -> {
                val model = recommendation.model
                val enoughSpace = OnboardingAdvisor.hasEnoughFreeSpace(model.sizeBytes, state.freeStorageBytes)
                val badge = if (recommendation.isTensorG5 && model.requiresTensorG5) {
                    "Recommended for Pixel 10 · ${model.sizeLabel}"
                } else {
                    "Recommended · ${model.sizeLabel} · Zero login"
                }
                RecommendedActionCard(
                    badge = badge,
                    title = model.name,
                    subtitle = "${model.subtitle}. Opens in your browser — WikiEdge auto-detects and loads it the moment it finishes.",
                    warning = if (!enoughSpace) {
                        "Low free space detected — consider picking a smaller model under \"Other AI options\" below."
                    } else {
                        null
                    },
                    buttonLabel = "Download in Browser (${model.sizeLabel})",
                    buttonIcon = Icons.Rounded.Download,
                    enabled = !isBusy,
                    onClick = { onDownloadCatalogModel(model) },
                )
            }
        }

        // Live browser download watcher card
        if (state.awaitingModelDownload || modelDownloads.isNotEmpty()) {
            Surface(
                color = colorScheme.primaryContainer.copy(alpha = 0.28f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.4f)),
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                text = if (modelDownloads.isNotEmpty()) {
                                    "Downloading in browser…"
                                } else {
                                    "Watching Download/ for your model…"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(
                            onClick = onCheckNow,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("Check now", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    for (dl in modelDownloads) {
                        Text(
                            text = "${dl.name} (${StorageFilterRules.formatByteSize(dl.sizeBytes)})",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (state.hasAllFilesAccess) {
                            "You don't have to wait here — tap Next below to pick your offline knowledge banks while it downloads!"
                        } else {
                            "When the browser finishes, tap \"Pick existing .litertlm file\" under Other AI options (or tap the file in Downloads → Open with WikiEdge)."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Expandable "Other AI options"
        TextButton(
            onClick = { showOtherOptions = !showOtherOptions },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = if (showOtherOptions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(if (showOtherOptions) "Hide other AI options" else "Other AI models or pick a local file")
        }

        AnimatedVisibility(visible = showOtherOptions) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (model in state.catalogModels) {
                    val alreadyLocal = state.discoveredModels.firstOrNull {
                        it.supported && it.name.equals(model.fileName, ignoreCase = true)
                    }
                    Surface(
                        color = colorScheme.surface,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${model.name} (${model.sizeLabel})",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = model.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colorScheme.onSurfaceVariant,
                                )
                            }
                            if (alreadyLocal != null) {
                                FilledTonalButton(
                                    onClick = { onLoadLocalModel(alreadyLocal) },
                                    enabled = !isBusy,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("Load", style = MaterialTheme.typography.labelMedium)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onDownloadCatalogModel(model) },
                                    enabled = !isBusy,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("Get", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onPickModelFile,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Pick existing .litertlm file")
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.3f))

        val isModelReady = state.modelState is ModelState.Ready
        if (isModelReady) {
            Button(
                onClick = onNext,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Next: Add Knowledge Banks")
                Spacer(modifier = Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        } else {
            FilledTonalButton(
                onClick = onNext,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (state.awaitingModelDownload || modelDownloads.isNotEmpty()) {
                        "Continue while downloading →"
                    } else {
                        "Skip model for now →"
                    },
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun KnowledgeStepContent(
    state: VaultUiState,
    onBrowseStarted: (String) -> Unit,
    onPickZimFile: () -> Unit,
    onGrantAllFiles: () -> Unit,
    onCancelZimImport: () -> Unit,
    onCheckNow: () -> Unit,
    onError: (String) -> Unit,
    onFinish: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val enabledZims = state.discoveredZims.filter { it.isEnabled }
    val zimDownloads = state.activeDownloads.filter { !it.isModel }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Add Offline Knowledge",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            OnboardingAdvisor.formatFreeStorageLabel(state.freeStorageBytes)?.let { free ->
                Surface(
                    color = colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = free,
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }

        // Copying fallback progress when user skipped All-files access
        state.zimImportProgress?.let { progress ->
            ImportProgressCard(
                label = "Copying archive into WikiEdge storage…",
                progress = progress,
                onCancel = onCancelZimImport,
            )
        }

        // Enabled archives celebration card
        if (enabledZims.isNotEmpty()) {
            Surface(
                color = colorScheme.secondaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colorScheme.secondary.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = colorScheme.secondary,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = if (enabledZims.size == 1) {
                                "1 Knowledge Bank Ready!"
                            } else {
                                "${enabledZims.size} Knowledge Banks Ready!"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    for (zim in enabledZims.take(4)) {
                        Text(
                            text = "• ${zim.sourceLabel} — ${zim.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Live ZIM browser download watcher
        if (state.awaitingZimDownload || zimDownloads.isNotEmpty()) {
            Surface(
                color = colorScheme.primaryContainer.copy(alpha = 0.28f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.4f)),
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                text = if (zimDownloads.isNotEmpty()) {
                                    "Downloading .zim in browser…"
                                } else {
                                    "Watching Download/ for your .zim…"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(
                            onClick = onCheckNow,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("Check now", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    for (dl in zimDownloads) {
                        Text(
                            text = "${dl.name} (${StorageFilterRules.formatByteSize(dl.sizeBytes)})",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (state.hasAllFilesAccess) {
                            "Finished .zim files in Download/ will automatically appear and enable here."
                        } else {
                            "Once downloaded, tap \"Pick existing .zim\" below (or tap the file in Downloads → Open with WikiEdge)."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        ZimCatalogContent(
            shelves = state.zimCatalogShelves,
            hasAllFilesAccess = state.hasAllFilesAccess,
            compactInitially = true,
            onBrowseStarted = onBrowseStarted,
            onPickZimFile = onPickZimFile,
            onGrantAllFiles = if (!state.hasAllFilesAccess) onGrantAllFiles else null,
            onError = onError,
        )

        Spacer(modifier = Modifier.height(6.dp))

        val isReadyToChat = state.modelState is ModelState.Ready
        Button(
            onClick = onFinish,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                when {
                    isReadyToChat && enabledZims.isNotEmpty() -> "Start Chatting"
                    isReadyToChat -> "Start Chatting (add wikis later)"
                    else -> "Finish & Open Vault"
                },
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun FeatureHighlightCard(
    icon: ImageVector,
    title: String,
    body: String,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RecommendedActionCard(
    badge: String,
    title: String,
    subtitle: String,
    buttonLabel: String,
    buttonIcon: ImageVector,
    enabled: Boolean,
    warning: String? = null,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                color = colorScheme.secondaryContainer,
                contentColor = colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
            if (!warning.isNullOrBlank()) {
                Text(
                    text = warning,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.tertiary,
                )
            }
            Button(
                onClick = onClick,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(buttonIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(buttonLabel)
            }
        }
    }
}

@Composable
private fun ImportProgressCard(
    label: String,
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
                    text = "$label (${progress.fileName})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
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
                text = "$copiedText$totalText (copied once into app storage)",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}
