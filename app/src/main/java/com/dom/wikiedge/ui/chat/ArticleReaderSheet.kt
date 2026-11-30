package com.dom.wikiedge.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dom.wikiedge.zim.ArticleFact
import com.dom.wikiedge.zim.ParsedArticle
import com.dom.wikiedge.zim.ParsedArticleSection
import kotlinx.coroutines.launch

/**
 * UI state for the in-app offline ZIM Article Reader sheet opened by tapping any citation chip.
 */
sealed interface ArticleReaderState {
    data class Loading(val source: String, val title: String) : ArticleReaderState

    data class Loaded(
        val title: String,
        val sourceLabel: String,
        val parsed: ParsedArticle,
        val sourceFallback: Boolean = false,
    ) : ArticleReaderState

    data class NotFound(
        val source: String,
        val title: String,
        val message: String,
    ) : ArticleReaderState
}

/**
 * Native Jetpack Compose offline article reader backed directly by [ParsedArticle] (zero WebView).
 * Lets users verify any cited WikiMed / Wikipedia / iFixit passage against the local ZIM archive
 * in one tap and jump straight to any section.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArticleReaderSheet(
    state: ArticleReaderState,
    canAskAi: Boolean,
    onAskAboutArticle: (prompt: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
        contentColor = colorScheme.onSurface,
    ) {
        when (state) {
            is ArticleReaderState.Loading -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                    Text(
                        text = "Opening ${state.title}…",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (state.source.isNotBlank()) {
                        Text(
                            text = "Reading from local ${state.source} archive",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            is ArticleReaderState.NotFound -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SearchOff,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = state.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(onClick = onDismiss) {
                        Text("Close")
                    }
                }
            }

            is ArticleReaderState.Loaded -> {
                LoadedArticleReaderContent(
                    state = state,
                    canAskAi = canAskAi,
                    onAskAboutArticle = onAskAboutArticle,
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun LoadedArticleReaderContent(
    state: ArticleReaderState.Loaded,
    canAskAi: Boolean,
    onAskAboutArticle: (prompt: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val parsed = state.parsed
    val isMed = state.sourceLabel.contains("med", ignoreCase = true)

    // Pre-compute lazy list item offsets for quick-jump TOC chips.
    val hasInfobox = parsed.infoboxFacts.isNotEmpty()
    val firstSectionItemIndex = 1 + (if (hasInfobox) 1 else 0) // 0=lead, 1=infobox(opt)
    val jumpTargets = remember(parsed.sections, firstSectionItemIndex) {
        buildList {
            add("Overview" to 0)
            parsed.sections.forEachIndexed { idx, section ->
                if (section.level <= 2) {
                    add(section.heading to (firstSectionItemIndex + idx))
                }
            }
        }
    }
    var selectedJumpIdx by remember(state.title) { mutableIntStateOf(0) }

    // Absorb leftover upward scroll/fling at the bottom of the article so ModalBottomSheet's
    // anchoredDraggable does not fight LazyColumn overscroll and jitter at the bottom edge,
    // while still letting downward scroll at the top dismiss the sheet naturally.
    val consumeBottomOverscroll = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset = if (available.y < 0f) Offset(0f, available.y) else Offset.Zero

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity,
            ): Velocity = if (available.y < 0f) Velocity(0f, available.y) else Velocity.Zero
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.88f)
            .navigationBarsPadding(),
    ) {
        // Header row: source badge + article title + close
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (isMed) colorScheme.secondaryContainer else colorScheme.primaryContainer,
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = state.sourceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isMed) {
                                colorScheme.onSecondaryContainer
                            } else {
                                colorScheme.onPrimaryContainer
                            },
                        )
                    }
                    if (state.sourceFallback) {
                        Text(
                            text = "Matched in another enabled archive",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = state.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close article",
                )
            }
        }

        // Quick-jump section TOC chips (shown when the article has sections)
        if (jumpTargets.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                jumpTargets.forEachIndexed { chipIdx, (label, itemIndex) ->
                    FilterChip(
                        selected = selectedJumpIdx == chipIdx,
                        onClick = {
                            selectedJumpIdx = chipIdx
                            scope.launch {
                                listState.animateScrollToItem(itemIndex)
                            }
                        },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }

        HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))

        // Scrollable offline article body (SelectionContainer lives inside individual text items,
        // never wrapping LazyColumn, to prevent Compose SelectionRegistrar scroll jitter).
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .nestedScroll(consumeBottomOverscroll),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Item 0: Lead / Overview
            item(key = "lead") {
                val leadText = parsed.fullLead.ifBlank { parsed.intro }
                if (leadText.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = leadText,
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 23.sp),
                            color = colorScheme.onSurface,
                        )
                    }
                } else {
                    Text(
                        text = "No lead text in this archive entry.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Item 1 (optional): Structured Infobox Key Facts
            if (hasInfobox) {
                item(key = "infobox") {
                    KeyFactsCard(facts = parsed.infoboxFacts)
                }
            }

            // Remaining items: Full cleaned article sections
            itemsIndexed(
                items = parsed.sections,
                key = { idx, sec -> "sec_${idx}_${sec.heading}" },
            ) { _, section ->
                ArticleSectionBlock(
                    section = section,
                    canAskAi = canAskAi,
                    onAskSection = {
                        onAskAboutArticle(
                            "Explain the '${section.heading}' section of ${state.title} (${state.sourceLabel}).",
                        )
                    },
                )
            }

            if (parsed.sections.isEmpty()) {
                item(key = "intro_only_note") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                            contentDescription = null,
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "This is an intro-only (mini) archive entry.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Bottom CTA: ask AI a follow-up grounded in this exact article
        if (canAskAi) {
            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Button(
                    onClick = {
                        onAskAboutArticle("Summarize the key points of ${state.title} from ${state.sourceLabel}.")
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Ask AI about ${state.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun KeyFactsCard(facts: List<ArticleFact>) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Key Facts",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.primary,
            )
            for (fact in facts) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = fact.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(0.38f),
                    )
                    Text(
                        text = fact.value,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                        color = colorScheme.onSurface,
                        modifier = Modifier.weight(0.62f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArticleSectionBlock(
    section: ParsedArticleSection,
    canAskAi: Boolean,
    onAskSection: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (section.level <= 2) {
            HorizontalDivider(
                color = colorScheme.outline.copy(alpha = 0.25f),
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = section.heading,
                style = if (section.level <= 2) {
                    MaterialTheme.typography.titleMedium
                } else {
                    MaterialTheme.typography.titleSmall
                },
                fontWeight = FontWeight.Bold,
                color = if (section.level <= 2) colorScheme.primary else colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (canAskAi && section.level <= 2 && section.content.isNotBlank()) {
                TextButton(
                    onClick = onAskSection,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("Ask AI", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (section.content.isNotBlank()) {
            SelectionContainer {
                Text(
                    text = section.content,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                    color = colorScheme.onSurface,
                )
            }
        }
    }
}
