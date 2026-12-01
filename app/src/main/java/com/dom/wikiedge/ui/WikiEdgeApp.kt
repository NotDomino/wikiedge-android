package com.dom.wikiedge.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.ui.chat.ChatScreen
import com.dom.wikiedge.ui.chat.ChatViewModel
import com.dom.wikiedge.ui.history.HistoryScreen
import com.dom.wikiedge.ui.history.HistoryViewModel
import com.dom.wikiedge.ui.onboarding.OnboardingScreen
import com.dom.wikiedge.ui.vault.VaultScreen
import com.dom.wikiedge.ui.vault.VaultViewModel
import kotlinx.coroutines.launch

private const val PAGE_HISTORY = 0
private const val PAGE_CHAT = 1
private const val PAGE_VAULT = 2

@Composable
fun WikiEdgeApp(
    chatViewModel: ChatViewModel,
    historyViewModel: HistoryViewModel,
    vaultViewModel: VaultViewModel,
) {
    val pagerState = rememberPagerState(initialPage = PAGE_CHAT, pageCount = { 3 })
    var handledVaultNonce by rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val vaultState by vaultViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // System Back from History or Vault glides cleanly back to the center Chat screen.
    BackHandler(enabled = pagerState.currentPage != PAGE_CHAT) {
        scope.launch { pagerState.animateScrollToPage(PAGE_CHAT) }
    }

    // Switch to Vault when an external ACTION_VIEW / ACTION_SEND file intent arrives.
    LaunchedEffect(vaultState.switchToVaultNonce) {
        if (vaultState.switchToVaultNonce > handledVaultNonce) {
            handledVaultNonce = vaultState.switchToVaultNonce
            pagerState.animateScrollToPage(PAGE_VAULT)
        }
    }

    // App start and every return (e.g. from Settings or browser): re-check permissions & downloads.
    var isAppResumed by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isAppResumed = true
                    vaultViewModel.onAppResumed()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    isAppResumed = false
                    vaultViewModel.onAppPaused()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (vaultState.showPermissionSheet && !vaultState.showOnboarding) {
        AllFilesAccessSheet(
            onGrant = {
                openAllFilesAccessSettings(context)?.let { vaultViewModel.reportUiError(it) }
            },
            onNotNow = { vaultViewModel.snoozePermissionSheet() },
        )
    }

    val vaultNeedsAttention = vaultState.modelState !is ModelState.Ready ||
        vaultState.shouldShowSetupChecklistInline

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.navigationBars,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        if (vaultState.showOnboarding) {
            OnboardingScreen(
                viewModel = vaultViewModel,
                onFinished = { openVault ->
                    scope.launch {
                        pagerState.scrollToPage(if (openVault) PAGE_VAULT else PAGE_CHAT)
                    }
                },
                onShowSnackbar = { msg ->
                    scope.launch { snackbarHostState.showSnackbar(msg) }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
            )
        } else {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding(),
            ) { page ->
                when (page) {
                    PAGE_HISTORY -> {
                        HistoryScreen(
                            viewModel = historyViewModel,
                            onOpenLinkedChat = { sessionId ->
                                chatViewModel.openSession(sessionId)
                                scope.launch { pagerState.animateScrollToPage(PAGE_CHAT) }
                            },
                            onShowSnackbar = { msg ->
                                scope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    PAGE_CHAT -> {
                        ChatScreen(
                            viewModel = chatViewModel,
                            onNavigateToHistory = {
                                scope.launch { pagerState.animateScrollToPage(PAGE_HISTORY) }
                            },
                            onNavigateToVault = {
                                scope.launch { pagerState.animateScrollToPage(PAGE_VAULT) }
                            },
                            vaultNeedsAttention = vaultNeedsAttention,
                            backgroundStyle = vaultState.chatBackgroundStyle,
                            pageOffsetProvider = {
                                (pagerState.currentPage - PAGE_CHAT) + pagerState.currentPageOffsetFraction
                            },
                            isChatPageActive = isAppResumed &&
                                (pagerState.currentPage == PAGE_CHAT || pagerState.targetPage == PAGE_CHAT),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    PAGE_VAULT -> {
                        VaultScreen(
                            viewModel = vaultViewModel,
                            onBackToChat = {
                                scope.launch { pagerState.animateScrollToPage(PAGE_CHAT) }
                            },
                            onShowSnackbar = { msg ->
                                scope.launch { snackbarHostState.showSnackbar(msg) }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}
