package com.dom.wikiedge.ui.chat

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.storage.ChatBackgroundStyle
import com.dom.wikiedge.ui.markdown.MarkdownText
import com.dom.wikiedge.ui.markdown.normalizeCitationKey
import com.dom.wikiedge.ui.markdown.parseToolSourceEntry
import com.dom.wikiedge.zim.ToolEvent
import kotlin.math.roundToInt

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onNavigateToHistory: () -> Unit,
    onNavigateToVault: () -> Unit,
    modifier: Modifier = Modifier,
    vaultNeedsAttention: Boolean = false,
    backgroundStyle: ChatBackgroundStyle = ChatBackgroundStyle.DEFAULT,
    pageOffsetProvider: () -> Float = { 0f },
    isChatPageActive: Boolean = true,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var inputText by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val density = LocalDensity.current
    val waterController = remember { AsciiWaterController() }

    // Pull-up-at-bottom to start a New Chat (5 progressive haptic ticks + upward water wake)
    val pullThresholdPx = with(density) { 140.dp.toPx() }
    val maxPullPx = pullThresholdPx * 1.2f
    var pullUpPx by remember { mutableFloatStateOf(0f) }
    var lastHapticNotch by remember { mutableIntStateOf(0) }
    val latestHasMessages by rememberUpdatedState(state.messages.isNotEmpty())
    val latestIsGenerating by rememberUpdatedState(state.isGenerating)

    LaunchedEffect(state.messages.isEmpty()) {
        if (state.messages.isEmpty()) {
            pullUpPx = 0f
            lastHapticNotch = 0
        }
    }

    val pullUpNestedScroll = remember(pullThresholdPx, view, waterController) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pullUpPx > 0f && available.y > 0f) {
                    val relax = available.y.coerceAtMost(pullUpPx)
                    pullUpPx = (pullUpPx - relax).coerceAtLeast(0f)
                    val progress = (pullUpPx / pullThresholdPx).coerceIn(0f, 1f)
                    lastHapticNotch = (progress * 5f).toInt().coerceIn(0, 5)
                    return Offset(0f, relax)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput &&
                    latestHasMessages &&
                    !latestIsGenerating &&
                    available.y < 0f
                ) {
                    val prevNotch = lastHapticNotch
                    val delta = -available.y * 0.72f
                    pullUpPx = (pullUpPx + delta).coerceIn(0f, maxPullPx)
                    val progress = (pullUpPx / pullThresholdPx).coerceIn(0f, 1f)
                    val notch = (progress * 5f).toInt().coerceIn(0, 5)
                    val crossed = notch > prevNotch
                    if (crossed) {
                        val feedback = if (notch >= 5) {
                            HapticFeedbackConstants.CONFIRM
                        } else {
                            HapticFeedbackConstants.CLOCK_TICK
                        }
                        view.performHapticFeedback(feedback)
                        lastHapticNotch = notch
                    }
                    waterController.onPullUpProgress(progress, crossedNotch = crossed)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullUpPx >= pullThresholdPx && latestHasMessages && !latestIsGenerating) {
                    pullUpPx = 0f
                    lastHapticNotch = 0
                    inputText = ""
                    waterController.onNewChatSplash()
                    viewModel.clearChat()
                    return available
                }
                if (pullUpPx > 0f) {
                    pullUpPx = 0f
                    lastHapticNotch = 0
                }
                return Velocity.Zero
            }
        }
    }

    // Smart non-intrusive scroll:
    // - Only auto-follow the true bottom anchor if the user is ALREADY parked at the bottom and
    //   hasn't scrolled up to read.
    // - The instant the user touches/scrolls up, hands off completely until they scroll back down
    //   or tap the floating jump-to-bottom button.
    val isAtBottom by remember {
        derivedStateOf { !listState.canScrollForward }
    }
    var stickToBottom by remember { mutableStateOf(true) }
    var previousMessageCount by remember { mutableIntStateOf(state.messages.size) }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to !listState.canScrollForward }
            .collect { (inProgress, atBottom) ->
                if (inProgress && !atBottom) {
                    stickToBottom = false
                } else if (atBottom) {
                    stickToBottom = true
                }
            }
    }

    LaunchedEffect(state.messages.size) {
        val count = state.messages.size
        if (count > previousMessageCount && count > 0) {
            stickToBottom = true
            listState.animateScrollToItem(count)
        }
        previousMessageCount = count
    }

    val lastMessageTextLen = state.messages.lastOrNull()?.text?.length ?: 0
    val lastMessageTools = state.messages.lastOrNull()?.toolEvents?.size ?: 0
    LaunchedEffect(lastMessageTextLen, lastMessageTools) {
        if (state.messages.isNotEmpty() && stickToBottom && !listState.isScrollInProgress) {
            listState.scrollToItem(state.messages.size)
        }
    }

    val statusBarTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val displayTitle = state.chatTitle?.takeIf { it.isNotBlank() } ?: "WikiEdge"

    // Full-bleed edge-to-edge root so the ambient water canvas flows seamlessly behind both
    // the floating glass header pill and the floating see-through composer pill with zero edges.
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .pointerInput(waterController) {
                awaitPointerEventScope {
                    var lastPos: Offset? = null
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val active = event.changes.firstOrNull { it.pressed }
                        if (active != null) {
                            val pos = active.position
                            val prev = lastPos
                            if (prev == null) {
                                waterController.onFingerDown(pos.x / w, pos.y / h)
                            } else if ((pos - prev).getDistance() >= 4f) {
                                waterController.onFingerDrag(prev.x / w, prev.y / h, pos.x / w, pos.y / h)
                            }
                            lastPos = pos
                        } else {
                            lastPos = null
                        }
                    }
                }
            },
    ) {
        // 1. Full-bleed interactive ambient background
        ChatAmbientCanvas(
            style = backgroundStyle,
            isActiveChat = state.messages.isNotEmpty(),
            isAtBottom = isAtBottom,
            isGenerating = state.isGenerating,
            isAnimating = isChatPageActive,
            pageOffsetProvider = pageOffsetProvider,
            waterController = waterController,
            modifier = Modifier.fillMaxSize(),
        )

        // 2. Main content viewport (empty state or scrollable chat messages with pull-up-for-new-chat)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(pullUpNestedScroll),
        ) {
            if (state.messages.isEmpty()) {
                ChatEmptyState(
                    modelState = state.modelState,
                    enabledZimCount = state.enabledZimCount,
                    suggestedPrompts = state.suggestedPrompts,
                    topInset = statusBarTopPadding + 74.dp,
                    bottomInset = 82.dp,
                    onOpenVault = onNavigateToVault,
                    onRefreshSuggestions = { viewModel.refreshAiSuggestions() },
                    onPickPrompt = { prompt ->
                        if (state.isModelReady && !state.isGenerating) {
                            viewModel.sendMessage(prompt)
                        }
                    },
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .offset { IntOffset(0, -(pullUpPx * 0.22f).roundToInt()) },
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = statusBarTopPadding + 78.dp,
                        bottom = 92.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        items = state.messages,
                        key = { it.id },
                    ) { message ->
                        when (message.role) {
                            MessageRole.USER -> UserMessageBubble(message = message)
                            MessageRole.ASSISTANT -> AssistantMessageCard(
                                message = message,
                                onCitationClick = { source, title ->
                                    viewModel.openCitationArticle(source, title)
                                },
                            )
                        }
                    }
                    item(key = "bottom_anchor") {
                        Spacer(modifier = Modifier.height(1.dp))
                    }
                }

                // Subtle 5-notch haptic pull-up indicator right above the floating composer pill
                val showPullUpCue = pullUpPx > with(density) { 14.dp.toPx() }
                androidx.compose.animation.AnimatedVisibility(
                    visible = showPullUpCue,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(160)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 76.dp),
                ) {
                    val progress = (pullUpPx / pullThresholdPx).coerceIn(0f, 1f)
                    val activeNotches = (progress * 5f).toInt().coerceIn(0, 5)
                    PullUpNewChatPill(
                        activeNotches = activeNotches,
                        isReadyToRelease = pullUpPx >= pullThresholdPx,
                    )
                }

                // Centered jump-to-bottom pill above the floating composer pill
                androidx.compose.animation.AnimatedVisibility(
                    visible = !isAtBottom && !showPullUpCue,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 76.dp),
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            stickToBottom = true
                            scope.launch {
                                listState.animateScrollToItem(state.messages.size)
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.88f),
                        contentColor = MaterialTheme.colorScheme.primary,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Jump to bottom",
                        )
                    }
                }
            }
        }

        // 3. Floating polished translucent top bar pill + optional floating banners
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FloatingChatTopBar(
                title = displayTitle,
                modelState = state.modelState,
                vaultNeedsAttention = vaultNeedsAttention,
                onNavigateToHistory = onNavigateToHistory,
                onNavigateToVault = onNavigateToVault,
            )

            AnimatedVisibility(
                visible = !state.errorBanner.isNullOrBlank(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                ErrorBanner(
                    message = state.errorBanner.orEmpty(),
                    onDismiss = { viewModel.dismissError() },
                )
            }

            AnimatedVisibility(
                visible = state.isModelReady && state.enabledZimCount == 0,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                ZeroZimHintBanner(onOpenVault = onNavigateToVault)
            }
        }

        // 4. Floating see-through composer pill with integrated Send button inside
        FloatingChatInputPill(
            text = inputText,
            onTextChange = { inputText = it },
            isModelReady = state.isModelReady,
            isGenerating = state.isGenerating,
            enabledZimCount = state.enabledZimCount,
            onSend = {
                val trimmed = inputText.trim()
                if (trimmed.isNotEmpty() && state.isModelReady && !state.isGenerating) {
                    inputText = ""
                    viewModel.sendMessage(trimmed)
                }
            },
            onStop = { viewModel.stopGeneration() },
            onOpenVault = onNavigateToVault,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }

    state.articleReader?.let { readerState ->
        ArticleReaderSheet(
            state = readerState,
            canAskAi = state.isModelReady && !state.isGenerating,
            onAskAboutArticle = { prompt ->
                viewModel.dismissArticleReader()
                if (state.isModelReady && !state.isGenerating) {
                    viewModel.sendMessage(prompt)
                }
            },
            onDismiss = { viewModel.dismissArticleReader() },
        )
    }
}

@Composable
private fun FloatingChatTopBar(
    title: String,
    modelState: ModelState,
    vaultNeedsAttention: Boolean,
    onNavigateToHistory: () -> Unit,
    onNavigateToVault: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val mutedIconTint = colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
    val tapToVault = modelState is ModelState.Idle || modelState is ModelState.Error

    Surface(
        color = colorScheme.surface.copy(alpha = 0.64f),
        shape = RoundedCornerShape(26.dp),
        border = BorderStroke(0.85.dp, colorScheme.outline.copy(alpha = 0.34f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onNavigateToHistory,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = "History",
                    tint = mutedIconTint,
                    modifier = Modifier.size(21.dp),
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
                    .then(if (tapToVault) Modifier.clickable(onClick = onNavigateToVault) else Modifier),
            ) {
                AnimatedContent(
                    targetState = title,
                    transitionSpec = {
                        (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 3 })
                            .togetherWith(fadeOut(tween(150)))
                    },
                    label = "chat_dynamic_title",
                ) { titleText ->
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ModelAttentionSubtitle(modelState = modelState)
            }

            IconButton(
                onClick = onNavigateToVault,
                modifier = Modifier.size(40.dp),
            ) {
                BadgedBox(
                    badge = {
                        if (vaultNeedsAttention) {
                            Badge()
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "Vault",
                        tint = mutedIconTint,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelAttentionSubtitle(
    modelState: ModelState,
) {
    val colorScheme = MaterialTheme.colorScheme
    when (modelState) {
        is ModelState.Ready -> Unit
        is ModelState.Loading -> {
            Text(
                text = modelState.message,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.tertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        is ModelState.Error -> {
            Text(
                text = "Model error — tap to open Vault",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ModelState.Idle -> {
            Text(
                text = "No model loaded — tap to open Vault",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.92f),
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss error",
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ZeroZimHintBanner(onOpenVault: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surfaceVariant.copy(alpha = 0.80f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.75.dp, colorScheme.outline.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = colorScheme.tertiary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "No offline knowledge banks enabled — answers use unverified AI memory.",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onOpenVault,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("Add wikis", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun ChatEmptyState(
    modelState: ModelState,
    enabledZimCount: Int,
    suggestedPrompts: List<String>,
    topInset: androidx.compose.ui.unit.Dp,
    bottomInset: androidx.compose.ui.unit.Dp,
    onOpenVault: () -> Unit,
    onRefreshSuggestions: () -> Unit,
    onPickPrompt: (String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = topInset, bottom = bottomInset),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
            contentDescription = null,
            tint = colorScheme.primary.copy(alpha = 0.9f),
            modifier = Modifier.size(40.dp),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = if (modelState is ModelState.Ready) {
                "What are you curious about?"
            } else {
                "Offline Local Knowledge Agent"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onBackground,
        )

        val subtitle = when {
            modelState is ModelState.Loading -> modelState.message
            modelState !is ModelState.Ready ->
                "Open Vault to activate an AI model and add offline .zim knowledge banks."
            enabledZimCount == 0 ->
                "Add any offline .zim library in Vault for cited answers, or chat now."
            else -> null
        }
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        if (modelState !is ModelState.Ready) {
            OutlinedButton(onClick = onOpenVault) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open Vault")
            }
        } else {
            val suggestions = suggestedPrompts.ifEmpty {
                listOf(
                    "Why does ancient Roman marine concrete get stronger in saltwater while modern concrete crumbles?",
                    "How does a pistol shrimp snap its claw to create a cavitation bubble nearly as hot as the Sun's surface?",
                    "Why can rewarming a severely hypothermic person's arms and legs too fast trigger cardiac arrest?",
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                for (prompt in suggestions) {
                    Surface(
                        onClick = { onPickPrompt(prompt) },
                        color = colorScheme.surface.copy(alpha = 0.64f),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(0.85.dp, colorScheme.outline.copy(alpha = 0.34f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = prompt,
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                TextButton(
                    onClick = onRefreshSuggestions,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Shuffle ideas", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun UserMessageBubble(message: ChatMessage) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            color = colorScheme.primaryContainer,
            contentColor = colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = 18.dp,
                bottomEnd = 4.dp,
            ),
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            SelectionContainer {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun AssistantMessageCard(
    message: ChatMessage,
    onCitationClick: (source: String, title: String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val borderColor = if (message.isError) {
        colorScheme.error.copy(alpha = 0.7f)
    } else {
        colorScheme.outline.copy(alpha = 0.45f)
    }
    val verifiedCitations = remember(message.toolEvents) {
        message.toolEvents
            .flatMap { it.sources }
            .mapNotNull { parseToolSourceEntry(it) }
            .map { (src, title) -> normalizeCitationKey(src, title) }
            .toSet()
    }

    Surface(
        color = colorScheme.surface,
        shape = RoundedCornerShape(
            topStart = 16.dp,
            topEnd = 16.dp,
            bottomStart = 4.dp,
            bottomEnd = 16.dp,
        ),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (message.toolEvents.isNotEmpty()) {
                ToolEventsSection(
                    toolEvents = message.toolEvents,
                    onOpenSource = onCitationClick,
                )
            }

            if (message.text.isNotEmpty()) {
                val textColor = if (message.isError) colorScheme.error else colorScheme.onSurface
                if (message.isStreaming) {
                    MarkdownText(
                        markdown = message.text,
                        textColor = textColor,
                        verifiedCitations = verifiedCitations,
                        onCitationClick = onCitationClick,
                    )
                } else {
                    SelectionContainer {
                        MarkdownText(
                            markdown = message.text,
                            textColor = textColor,
                            verifiedCitations = verifiedCitations,
                            onCitationClick = onCitationClick,
                        )
                    }
                }
            } else if (message.isStreaming) {
                val statusText = if (message.toolEvents.isNotEmpty()) {
                    "Reading local sources…"
                } else {
                    "Thinking…"
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }

            if (message.isStreaming) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp)),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ToolEventsSection(
    toolEvents: List<ToolEvent>,
    onOpenSource: (source: String, title: String) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colorScheme = MaterialTheme.colorScheme
    val uniqueSources = remember(toolEvents) {
        toolEvents.flatMap { it.sources }.distinct()
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(
                onClick = { expanded = !expanded },
                label = {
                    val countLabel = if (toolEvents.size == 1) "1 tool call" else "${toolEvents.size} tool calls"
                    Text(
                        text = if (uniqueSources.isNotEmpty()) {
                            "Sources & tools ($countLabel)"
                        } else {
                            "Tool calls ($countLabel)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                },
                trailingIcon = {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        modifier = Modifier.size(16.dp),
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = colorScheme.surfaceVariant,
                    labelColor = colorScheme.primary,
                    leadingIconContentColor = colorScheme.primary,
                    trailingIconContentColor = colorScheme.primary,
                ),
            )

            for (source in uniqueSources.take(4)) {
                val isMed = source.startsWith("WikiMed", ignoreCase = true)
                val parsedSource = parseToolSourceEntry(source)
                AssistChip(
                    onClick = {
                        if (parsedSource != null) {
                            onOpenSource(parsedSource.first, parsedSource.second)
                        } else {
                            expanded = !expanded
                        }
                    },
                    label = {
                        Text(
                            text = source,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = if (isMed) {
                            colorScheme.secondaryContainer.copy(alpha = 0.85f)
                        } else {
                            colorScheme.primaryContainer.copy(alpha = 0.85f)
                        },
                        labelColor = if (isMed) {
                            colorScheme.onSecondaryContainer
                        } else {
                            colorScheme.onPrimaryContainer
                        },
                    ),
                )
            }
            if (uniqueSources.size > 4) {
                Text(
                    text = "+${uniqueSources.size - 4} more",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Surface(
                color = colorScheme.background,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    toolEvents.forEachIndexed { idx, event ->
                        if (idx > 0) {
                            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))
                        }
                        ToolEventDetailRow(event = event)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolEventDetailRow(event: ToolEvent) {
    val colorScheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                color = if (event.isError) colorScheme.errorContainer else colorScheme.surfaceVariant,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = event.toolName,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (event.isError) colorScheme.onErrorContainer else colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (event.arguments.isNotEmpty()) {
                val argsFormatted = event.arguments.entries.joinToString(", ") { (k, v) -> "$k=$v" }
                Text(
                    text = argsFormatted,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (event.sources.isNotEmpty()) {
            Text(
                text = "Sources: ${event.sources.joinToString(" · ")}",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.secondary,
            )
        }

        if (event.resultPreview.isNotBlank()) {
            Text(
                text = event.resultPreview,
                style = MaterialTheme.typography.bodySmall,
                color = if (event.isError) colorScheme.error else colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PullUpNewChatPill(
    activeNotches: Int,
    isReadyToRelease: Boolean,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = if (isReadyToRelease) {
            colorScheme.primaryContainer.copy(alpha = 0.92f)
        } else {
            colorScheme.surface.copy(alpha = 0.88f)
        },
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (isReadyToRelease) colorScheme.primary else colorScheme.outline.copy(alpha = 0.45f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (i in 1..5) {
                    val lit = i <= activeNotches
                    Box(
                        modifier = Modifier
                            .size(if (lit) 5.5.dp else 4.5.dp)
                            .clip(CircleShape)
                            .background(
                                if (lit) {
                                    if (isReadyToRelease) colorScheme.onPrimaryContainer else colorScheme.primary
                                } else {
                                    colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                },
                            ),
                    )
                }
            }
            Text(
                text = if (isReadyToRelease) "Release for new chat" else "Pull up for new chat",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (isReadyToRelease) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isReadyToRelease) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FloatingChatInputPill(
    text: String,
    onTextChange: (String) -> Unit,
    isModelReady: Boolean,
    isGenerating: Boolean,
    enabledZimCount: Int,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onOpenVault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    var isFocused by remember { mutableStateOf(false) }

    val placeholderText = when {
        !isModelReady -> "Choose a model in Vault to chat"
        enabledZimCount == 0 -> "Ask anything (base memory)…"
        else -> "Ask your offline wiki…"
    }

    val containerAlpha = when {
        isFocused -> 0.62f
        else -> 0.42f
    }
    val borderColor = when {
        !isModelReady -> colorScheme.outline.copy(alpha = 0.28f)
        isFocused -> colorScheme.primary.copy(alpha = 0.72f)
        else -> colorScheme.outline.copy(alpha = 0.36f)
    }

    Surface(
        color = colorScheme.surface.copy(alpha = containerAlpha),
        shape = RoundedCornerShape(28.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .padding(vertical = 6.dp),
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = placeholderText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    enabled = isModelReady && !isGenerating,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(colorScheme.primary),
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isFocused = it.isFocused },
                )
            }

            when {
                isGenerating -> {
                    FilledIconButton(
                        onClick = onStop,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = colorScheme.errorContainer,
                            contentColor = colorScheme.onErrorContainer,
                        ),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Stop generation",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                !isModelReady -> {
                    FilledIconButton(
                        onClick = onOpenVault,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = colorScheme.surfaceVariant.copy(alpha = 0.85f),
                            contentColor = colorScheme.primary,
                        ),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = "Open Vault",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                else -> {
                    val canSend = text.isNotBlank()
                    FilledIconButton(
                        onClick = onSend,
                        enabled = canSend,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = colorScheme.primary,
                            contentColor = colorScheme.onPrimary,
                            disabledContainerColor = colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            disabledContentColor = colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        ),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send message",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
