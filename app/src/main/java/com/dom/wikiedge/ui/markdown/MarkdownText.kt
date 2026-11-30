package com.dom.wikiedge.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * Normalizes a citation pair (`source`, `title`) into a case-insensitive, dash-normalized lookup
 * key used to cross-check inline `[Source: Title]` chips against fetched `ToolEvent.sources`.
 */
fun normalizeCitationKey(source: String, title: String): String {
    fun norm(s: String): String = s.trim()
        .replace('\u2013', '-')
        .replace('\u2014', '-')
        .replace('\u2212', '-')
        .lowercase(Locale.ROOT)
    return "${norm(source)}|${norm(title)}"
}

/**
 * Parses a `ToolEvent.sources` string (`"WikiMed: Hypothermia"`) into `(source, title)`.
 */
fun parseToolSourceEntry(entry: String): Pair<String, String>? {
    val idx = entry.indexOf(':')
    if (idx <= 0 || idx >= entry.lastIndex) return null
    val source = entry.substring(0, idx).trim()
    val title = entry.substring(idx + 1).trim()
    if (source.isEmpty() || title.isEmpty()) return null
    return source to title
}

/**
 * Offline Compose Markdown renderer using [MarkdownParser] and [AnnotatedString].
 * Safe for live token-by-token streaming; supports verified, tappable `[Source: Title]` chips.
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    verifiedCitations: Set<String> = emptySet(),
    onCitationClick: ((source: String, title: String) -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = remember(colorScheme) {
        MarkdownPalette(
            inlineCodeBg = colorScheme.surfaceVariant,
            inlineCodeFg = colorScheme.tertiary,
            wikimedChipBg = colorScheme.secondaryContainer,
            wikimedChipFg = colorScheme.onSecondaryContainer,
            wikiChipBg = colorScheme.primaryContainer,
            wikiChipFg = colorScheme.onPrimaryContainer,
            unverifiedChipBg = colorScheme.surfaceVariant,
            unverifiedChipFg = colorScheme.onSurfaceVariant,
        )
    }

    val blocks = remember(markdown) {
        MarkdownParser.deduplicateBlockCitations(MarkdownParser.parse(markdown))
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        blocks.forEachIndexed { index, block ->
            key(index, block::class) {
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val style = headingStyle(block.level)
                        val annotated = remember(block.spans, palette, verifiedCitations, onCitationClick) {
                            buildSpanAnnotatedString(block.spans, palette, verifiedCitations, onCitationClick)
                        }
                        Text(
                            text = annotated,
                            style = style,
                            color = if (block.level <= 2) colorScheme.primary else textColor,
                            modifier = Modifier.padding(top = if (block.level <= 2) 4.dp else 2.dp),
                        )
                    }

                    is MarkdownBlock.Paragraph -> {
                        val annotated = remember(block.spans, palette, verifiedCitations, onCitationClick) {
                            buildSpanAnnotatedString(block.spans, palette, verifiedCitations, onCitationClick)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = textColor,
                        )
                    }

                    is MarkdownBlock.BulletItem -> {
                        val annotated = remember(block.spans, palette, verifiedCitations, onCitationClick) {
                            buildSpanAnnotatedString(block.spans, palette, verifiedCitations, onCitationClick)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (block.indent.coerceAtMost(4) * 14).dp),
                        ) {
                            Text(
                                text = "•",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = 22.sp,
                                ),
                                color = colorScheme.primary,
                                modifier = Modifier.width(16.dp),
                            )
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                color = textColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MarkdownBlock.NumberedItem -> {
                        val annotated = remember(block.spans, palette, verifiedCitations, onCitationClick) {
                            buildSpanAnnotatedString(block.spans, palette, verifiedCitations, onCitationClick)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (block.indent.coerceAtMost(4) * 14).dp),
                        ) {
                            Text(
                                text = "${block.number}.",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 22.sp,
                                ),
                                color = colorScheme.primary,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                color = textColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MarkdownBlock.BlockQuote -> {
                        val annotated = remember(block.spans, palette, verifiedCitations, onCitationClick) {
                            buildSpanAnnotatedString(block.spans, palette, verifiedCitations, onCitationClick)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .padding(vertical = 2.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(colorScheme.primary.copy(alpha = 0.7f)),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontStyle = FontStyle.Italic,
                                    lineHeight = 21.sp,
                                ),
                                color = colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MarkdownBlock.CodeBlock -> {
                        CodeBlockView(
                            language = block.language,
                            code = block.code,
                        )
                    }

                    MarkdownBlock.HorizontalRule -> {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 4.dp),
                            color = colorScheme.outline.copy(alpha = 0.6f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeBlockView(
    language: String?,
    code: String,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colorScheme.background)
            .border(1.dp, colorScheme.outline.copy(alpha = 0.6f), shape),
    ) {
        if (!language.isNullOrBlank()) {
            Text(
                text = language.lowercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                ),
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        Text(
            text = code,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                lineHeight = 19.sp,
            ),
            color = colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        )
    }
}

@Composable
private fun headingStyle(level: Int): TextStyle = when (level) {
    1 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
    2 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
    3 -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
    else -> MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
}

private data class MarkdownPalette(
    val inlineCodeBg: Color,
    val inlineCodeFg: Color,
    val wikimedChipBg: Color,
    val wikimedChipFg: Color,
    val wikiChipBg: Color,
    val wikiChipFg: Color,
    val unverifiedChipBg: Color,
    val unverifiedChipFg: Color,
)

private fun buildSpanAnnotatedString(
    spans: List<InlineSpan>,
    palette: MarkdownPalette,
    verifiedCitations: Set<String>,
    onCitationClick: ((source: String, title: String) -> Unit)?,
): AnnotatedString = buildAnnotatedString {
    appendSpans(spans, palette, verifiedCitations, onCitationClick)
}

private fun AnnotatedString.Builder.appendSpans(
    spans: List<InlineSpan>,
    palette: MarkdownPalette,
    verifiedCitations: Set<String>,
    onCitationClick: ((source: String, title: String) -> Unit)?,
) {
    for (span in spans) {
        when (span) {
            is InlineSpan.Plain -> append(span.text)
            is InlineSpan.Bold -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendSpans(span.children, palette, verifiedCitations, onCitationClick)
                }
            }
            is InlineSpan.Italic -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendSpans(span.children, palette, verifiedCitations, onCitationClick)
                }
            }
            is InlineSpan.BoldItalic -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)) {
                    appendSpans(span.children, palette, verifiedCitations, onCitationClick)
                }
            }
            is InlineSpan.InlineCode -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = palette.inlineCodeBg,
                        color = palette.inlineCodeFg,
                        fontSize = 13.sp,
                    )
                ) {
                    append("\u00A0")
                    append(span.code)
                    append("\u00A0")
                }
            }
            is InlineSpan.Citation -> {
                val key = normalizeCitationKey(span.source, span.title)
                val isVerified = verifiedCitations.isEmpty() || key in verifiedCitations
                val isMed = span.source.contains("med", ignoreCase = true)
                val bg = when {
                    !isVerified -> palette.unverifiedChipBg
                    isMed -> palette.wikimedChipBg
                    else -> palette.wikiChipBg
                }
                val fg = when {
                    !isVerified -> palette.unverifiedChipFg
                    isMed -> palette.wikimedChipFg
                    else -> palette.wikiChipFg
                }
                val chipStyle = SpanStyle(
                    background = bg,
                    color = fg,
                    fontWeight = if (isVerified) FontWeight.SemiBold else FontWeight.Medium,
                    fontSize = 12.5.sp,
                    textDecoration = if (onCitationClick != null) TextDecoration.Underline else TextDecoration.None,
                )
                val label = if (isVerified) {
                    "\u00A0[${span.source}: ${span.title}]\u00A0"
                } else {
                    "\u00A0[${span.source}: ${span.title} ?]\u00A0"
                }
                if (onCitationClick != null) {
                    val link = LinkAnnotation.Clickable(
                        tag = "citation:$key",
                        styles = TextLinkStyles(style = chipStyle),
                        linkInteractionListener = {
                            onCitationClick(span.source, span.title)
                        },
                    )
                    withLink(link) {
                        append(label)
                    }
                } else {
                    withStyle(chipStyle) {
                        append(label)
                    }
                }
            }
        }
    }
}
