package com.dom.wikiedge.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun parsesHeadingsAndParagraphs() {
        val md = """
            # Hypothermia
            ## Treatment
            Rewarm the person gradually.
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(3, blocks.size)

        val h1 = blocks[0] as MarkdownBlock.Heading
        assertEquals(1, h1.level)
        assertEquals(listOf(InlineSpan.Plain("Hypothermia")), h1.spans)

        val h2 = blocks[1] as MarkdownBlock.Heading
        assertEquals(2, h2.level)
        assertEquals(listOf(InlineSpan.Plain("Treatment")), h2.spans)

        val p = blocks[2] as MarkdownBlock.Paragraph
        assertEquals(listOf(InlineSpan.Plain("Rewarm the person gradually.")), p.spans)
    }

    @Test
    fun parsesBoldItalicInlineCodeAndPreservesSnakeCase() {
        val spans = MarkdownParser.parseInline(
            "Use **passive rewarming** and *gentle handling*, call `search_wiki` or search_wiki directly."
        )

        assertTrue(spans.any { it is InlineSpan.Bold && it.children == listOf(InlineSpan.Plain("passive rewarming")) })
        assertTrue(spans.any { it is InlineSpan.Italic && it.children == listOf(InlineSpan.Plain("gentle handling")) })
        assertTrue(spans.any { it is InlineSpan.InlineCode && it.code == "search_wiki" })
        // Underscore inside snake_case must NOT be parsed as italic.
        val plainJoined = spans.filterIsInstance<InlineSpan.Plain>().joinToString("") { it.text }
        assertTrue("Expected snake_case identifier intact, got: $plainJoined", plainJoined.contains("search_wiki"))
    }

    @Test
    fun parsesBoldItalicCombined() {
        val spans = MarkdownParser.parseInline("Warning: ***do not rub frostbitten skin***.")
        assertEquals(
            listOf(
                InlineSpan.Plain("Warning: "),
                InlineSpan.BoldItalic(listOf(InlineSpan.Plain("do not rub frostbitten skin"))),
                InlineSpan.Plain("."),
            ),
            spans,
        )
    }

    @Test
    fun parsesWikiCitationsAsStructuredSpans() {
        val md = "Core temp below 35 °C indicates hypothermia [WikiMed: Hypothermia]. Boil water for 1 minute [Wikipedia: Water purification]."
        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val para = blocks[0] as MarkdownBlock.Paragraph
        val citations = para.spans.filterIsInstance<InlineSpan.Citation>()

        assertEquals(2, citations.size)
        assertEquals("WikiMed", citations[0].source)
        assertEquals("Hypothermia", citations[0].title)
        assertEquals("[WikiMed: Hypothermia]", citations[0].raw)

        assertEquals("Wikipedia", citations[1].source)
        assertEquals("Water purification", citations[1].title)

        val extracted = MarkdownParser.extractCitations(md)
        assertEquals(2, extracted.size)
    }

    @Test
    fun parsesBulletsNumberedListsBlockQuotesAndHorizontalRules() {
        val md = """
            - Move indoors
              - Remove wet clothing
            1. Call emergency services
            2. Warm the core [WikiMed: Hypothermia]
            > Never give alcohol to a hypothermic person.
            ---
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(6, blocks.size)

        val b1 = blocks[0] as MarkdownBlock.BulletItem
        assertEquals(0, b1.indent)

        val b2 = blocks[1] as MarkdownBlock.BulletItem
        assertEquals(1, b2.indent)

        val n1 = blocks[2] as MarkdownBlock.NumberedItem
        assertEquals("1", n1.number)

        val n2 = blocks[3] as MarkdownBlock.NumberedItem
        assertEquals("2", n2.number)
        assertTrue(n2.spans.any { it is InlineSpan.Citation && it.source == "WikiMed" })

        assertTrue(blocks[4] is MarkdownBlock.BlockQuote)
        assertEquals(MarkdownBlock.HorizontalRule, blocks[5])
    }

    @Test
    fun parsesClosedAndStreamingUnclosedCodeBlocks() {
        val closedMd = """
            ```kotlin
            val x = 42
            println(x)
            ```
        """.trimIndent()
        val closedBlocks = MarkdownParser.parse(closedMd)
        assertEquals(1, closedBlocks.size)
        val closedCode = closedBlocks[0] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", closedCode.language)
        assertEquals("val x = 42\nprintln(x)", closedCode.code)
        assertTrue(closedCode.isClosed)

        // Streaming mid-response: fence opened, not yet closed
        val streamingMd = """
            Here is a snippet:
            ```
            line 1
            line 2
        """.trimIndent()
        val streamingBlocks = MarkdownParser.parse(streamingMd)
        assertEquals(2, streamingBlocks.size)
        val openCode = streamingBlocks[1] as MarkdownBlock.CodeBlock
        assertNull(openCode.language)
        assertEquals("line 1\nline 2", openCode.code)
        assertFalse(openCode.isClosed)
    }

    @Test
    fun handlesIncompleteStreamingInlineMarkersSafely() {
        val partial = "Starting **bold without closing and `code without closing and [WikiMed: Hypo"
        val spans = MarkdownParser.parseInline(partial)
        assertEquals(listOf(InlineSpan.Plain(partial)), spans)
    }

    @Test
    fun rejectsFalsePositiveCalloutBracketsAndMarkdownLinksAsCitations() {
        val text = "[Warning: seek care] [Note: drink water] [Step 1: boil] [See: guide](https://example.com) [WikiMed: Hypothermia]"
        val spans = MarkdownParser.parseInline(text)
        val citations = spans.filterIsInstance<InlineSpan.Citation>()
        assertEquals(1, citations.size)
        assertEquals("WikiMed", citations[0].source)
        assertEquals("Hypothermia", citations[0].title)

        assertEquals("wikimed|hypothermia", normalizeCitationKey(" WikiMed ", " HYPOTHERMIA "))
        assertEquals(
            normalizeCitationKey("WikiMed", "Blood-brain barrier"),
            normalizeCitationKey("WikiMed", "Blood\u2013brain barrier"),
        )
        assertEquals("WikiMed" to "Hypothermia", parseToolSourceEntry("WikiMed: Hypothermia"))
        assertNull(parseToolSourceEntry("NoColonHere"))
    }

    @Test
    fun deduplicateBlockCitations_collapsesRepeatedSameSourceAcrossParagraphAndBullets() {
        val md = """
            Water can be purified several ways [Wikipedia: Water purification]. Boiling is fastest [Wikipedia: Water purification].

            - Heat kills pathogens [Wikipedia: Water purification].
            - Filtration removes grit [WikiMed: Water purification].
            - Charcoal removes chemicals [Wikipedia: Water purification].
            - Ceramic filters trap bacteria [WikiMed: Ceramic water filter].
        """.trimIndent()

        val deduped = MarkdownParser.deduplicateBlockCitations(MarkdownParser.parse(md))
        val citations = deduped.flatMap { block ->
            when (block) {
                is MarkdownBlock.Paragraph -> block.spans
                is MarkdownBlock.BulletItem -> block.spans
                is MarkdownBlock.NumberedItem -> block.spans
                is MarkdownBlock.BlockQuote -> block.spans
                else -> emptyList()
            }
        }.filterIsInstance<InlineSpan.Citation>()

        // 6 repeated citations collapse down to 3 unique articles (no spam!).
        assertEquals(3, citations.size)
        assertEquals(
            listOf(
                "Wikipedia" to "Water purification",
                "WikiMed" to "Water purification",
                "WikiMed" to "Ceramic water filter",
            ),
            citations.map { it.source to it.title },
        )

        // Verify the rendered paragraph has the first citation intact and no orphan space before trailing period.
        val renderedPara = (deduped[0] as MarkdownBlock.Paragraph).spans.joinToString("") { span ->
            when (span) {
                is InlineSpan.Plain -> span.text
                is InlineSpan.Citation -> span.raw
                else -> ""
            }
        }
        assertEquals(
            "Water can be purified several ways [Wikipedia: Water purification]. Boiling is fastest.",
            renderedPara,
        )
    }
}
