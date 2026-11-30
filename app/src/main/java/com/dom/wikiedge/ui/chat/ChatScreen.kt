package com.dom.wikiedge.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dom.wikiedge.llm.Metrics
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.ui.markdown.MarkdownText
import com.dom.wikiedge.ui.markdown.normalizeCitationKey
import com.dom.wikiedge.ui.markdown.parseToolSourceEntry
import com.dom.wikiedge.zim.ToolEvent
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onNavigateToHistory: () -> Unit,
    onNavigateToVault: () -> Unit,
    modifier: Modifier = Modifier,
    vaultNeedsAttention: Boolean = false,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var inputText by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TopAppBar(
            navigationIcon = {
                IconButton(onClick = onNavigateToHistory) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = "History",
                    )
                }
            },
            title = {
                val tapToVault = state.modelState is ModelState.Idle || state.modelState is ModelState.Error
                Column(
                    modifier = if (tapToVault) {
                        Modifier.clickable(onClick = onNavigateToVault)
                    } else {
                        Modifier
                    },
                ) {
                    Text(
                        text = "WikiEdge",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ModelStatusSubtitle(
                        modelState = state.modelState,
                        metrics = state.metrics,
                        enabledZimCount = state.enabledZimCount,
                    )
                }
            },
            actions = {
                IconButton(onClick = onNavigateToVault) {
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
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
        )

        // Error banner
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

        // Info strip when model is ready but zero ZIMs are enabled
        AnimatedVisibility(
            visible = state.isModelReady && state.enabledZimCount == 0,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            ZeroZimHintBanner(onOpenVault = onNavigateToVault)
        }

        // Message list or empty state
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (state.messages.isEmpty()) {
                ChatEmptyState(
                    modelState = state.modelState,
                    enabledZimCount = state.enabledZimCount,
                    enabledZimLabels = state.enabledZimLabels,
                    suggestedPrompts = state.suggestedPrompts,
                    hasHistoryForSuggestions = state.hasHistoryForSuggestions,
                    isRefreshingSuggestions = state.isRefreshingSuggestions,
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
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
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

                // Subtle floating jump-to-bottom pill when user scrolled up to read
                androidx.compose.animation.AnimatedVisibility(
                    visible = !isAtBottom,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp),
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            stickToBottom = true
                            scope.launch {
                                listState.animateScrollToItem(state.messages.size)
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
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

        // Composer input bar (with thumb-zone '+' New Chat button)
        ChatInputBar(
            text = inputText,
            onTextChange = { inputText = it },
            isModelReady = state.isModelReady,
            isGenerating = state.isGenerating,
            hasMessages = state.messages.isNotEmpty(),
            enabledZimCount = state.enabledZimCount,
            onSend = {
                val trimmed = inputText.trim()
                if (trimmed.isNotEmpty() && state.isModelReady && !state.isGenerating) {
                    inputText = ""
                    viewModel.sendMessage(trimmed)
                }
            },
            onStop = { viewModel.stopGeneration() },
            onNewChat = {
                inputText = ""
                viewModel.clearChat()
            },
            onOpenVault = onNavigateToVault,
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
private fun ModelStatusSubtitle(
    modelState: ModelState,
    metrics: Metrics,
    enabledZimCount: Int,
) {
    val colorScheme = MaterialTheme.colorScheme
    when (modelState) {
        is ModelState.Ready -> {
            val tokText = if (metrics.tokensPerSecond > 0.0) {
                val prefix = if (metrics.isEstimated) "~" else ""
                " · ${prefix}${String.format(Locale.US, "%.1f", metrics.tokensPerSecond)} tok/s"
            } else {
                ""
            }
            val zimText = if (enabledZimCount == 1) "1 ZIM" else "$enabledZimCount ZIMs"
            Text(
                text = "${modelState.backend} · $zimText$tokText",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
        color = colorScheme.surfaceVariant.copy(alpha = 0.8f),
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
    enabledZimLabels: List<String>,
    suggestedPrompts: List<String>,
    hasHistoryForSuggestions: Boolean,
    isRefreshingSuggestions: Boolean,
    onOpenVault: () -> Unit,
    onRefreshSuggestions: () -> Unit,
    onPickPrompt: (String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Offline Local Knowledge Agent",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(6.dp))
        val subtitle = when {
            modelState is ModelState.Loading -> modelState.message
            modelState !is ModelState.Ready ->
                "Swipe left or open Vault to activate an AI model and add offline .zim knowledge banks."
            enabledZimCount == 0 ->
                "Model ready on ${modelState.backend}. Add any .zim source in Vault (Wikipedia, WikiMed, iFixit, travel, coding) for cited answers, or chat now."
            else -> {
                val sources = enabledZimLabels.joinToString(", ")
                "Ready on ${modelState.backend} · $sources\nSwipe right for History · Swipe left for Vault"
            }
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp),
        )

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
                        color = colorScheme.surface,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.45f)),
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
private fun ChatInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    isModelReady: Boolean,
    isGenerating: Boolean,
    hasMessages: Boolean,
    enabledZimCount: Int,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onNewChat: () -> Unit,
    onOpenVault: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.4f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (hasMessages || isGenerating) {
                    FilledTonalIconButton(
                        onClick = onNewChat,
                        shape = CircleShape,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "New Chat",
                        )
                    }
                }

                val placeholderText = when {
                    !isModelReady -> "Choose a model in Vault to chat"
                    enabledZimCount == 0 -> "Ask anything (base memory)…"
                    else -> "Ask your offline wiki…"
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    enabled = isModelReady && !isGenerating,
                    placeholder = {
                        Text(
                            text = placeholderText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    maxLines = 5,
                    shape = RoundedCornerShape(22.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colorScheme.primary,
                        unfocusedBorderColor = colorScheme.outline,
                        disabledBorderColor = colorScheme.outline.copy(alpha = 0.4f),
                        focusedContainerColor = colorScheme.background,
                        unfocusedContainerColor = colorScheme.background,
                        disabledContainerColor = colorScheme.background.copy(alpha = 0.6f),
                    ),
                    modifier = Modifier.weight(1f),
                )

                when {
                    isGenerating -> {
                        FilledIconButton(
                            onClick = onStop,
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = colorScheme.errorContainer,
                                contentColor = colorScheme.onErrorContainer,
                            ),
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = "Stop generation",
                            )
                        }
                    }
                    !isModelReady -> {
                        FilledIconButton(
                            onClick = onOpenVault,
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = colorScheme.surfaceVariant,
                                contentColor = colorScheme.primary,
                            ),
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = "Open Vault",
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
                                disabledContainerColor = colorScheme.surfaceVariant,
                                disabledContentColor = colorScheme.onSurfaceVariant,
                            ),
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send message",
                            )
                        }
                    }
                }
            }
        }
    }
}
