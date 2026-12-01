package com.dom.wikiedge.history

import com.dom.wikiedge.ui.chat.ChatMessage
import com.dom.wikiedge.ui.chat.MessageRole
import com.dom.wikiedge.zim.ToolEvent
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHistoryTest {

    @Test
    fun summarize_extractsMainTopicSubtopicsAndSourcesFromGroundedChat() {
        val messages = listOf(
            SavedChatMessage(
                id = "u1",
                role = MessageRole.USER,
                text = "How can I purify drinking water in the field?",
                timestampMs = 1_000L,
            ),
            SavedChatMessage(
                id = "a1",
                role = MessageRole.ASSISTANT,
                text = """
                    ## Boiling Water
                    Bring water to a rolling boil for 1 minute, or 3 minutes above 2,000 m [WikiMed: Portable water purification].
                    ## Chemical Disinfection
                    Chlorine or iodine tablets kill bacteria and viruses [WikiMed: Portable water purification].
                """.trimIndent(),
                toolEvents = listOf(
                    ToolEvent(
                        toolName = "read_article_section",
                        arguments = mapOf(
                            "article_title" to "Portable water purification",
                            "section_heading" to "Boiling",
                        ),
                        resultPreview = "Boiling kills enteric pathogens...",
                        sources = listOf("WikiMed: Portable water purification"),
                    ),
                ),
                timestampMs = 2_000L,
            ),
        )

        val summary = ChatSummaryGenerator.summarize(messages)
        assertEquals("Portable water purification", summary.mainTopic)
        assertEquals(1, summary.turnCount)
        assertTrue(summary.sourcesUsed.contains("WikiMed: Portable water purification"))
        assertTrue(
            "Expected subtopics to include Boiling or Chemical Disinfection, got ${summary.subtopics}",
            summary.subtopics.any { it.contains("Boiling", ignoreCase = true) } &&
                summary.subtopics.any { it.contains("Chemical", ignoreCase = true) },
        )
    }

    @Test
    fun formatHumanDigest_producesNaturalDateAndTopicRecap() {
        val zone = ZoneId.of("UTC")
        val now = LocalDateTime.of(2026, 11, 30, 18, 30).atZone(zone).toInstant().toEpochMilli()
        val earlierToday = LocalDateTime.of(2026, 11, 30, 14, 15).atZone(zone).toInstant().toEpochMilli()

        val record = ChatSessionRecord(
            id = "s1",
            createdAtMs = earlierToday,
            updatedAtMs = earlierToday,
            summary = ChatSessionSummary(
                headline = "Hypothermia · Signs and symptoms",
                mainTopic = "Hypothermia",
                subtopics = listOf("Signs and symptoms", "Rewarming", "Frostbite"),
                sourcesUsed = listOf("WikiMed: Hypothermia"),
                turnCount = 2,
            ),
            messages = emptyList(),
        )

        val digest = ChatSummaryGenerator.formatHumanDigest(record, nowMs = now, zoneId = zone)
        assertTrue("Expected Today time prefix, got: $digest", digest.startsWith("Today at 2:15 PM"))
        assertTrue("Expected turn count mention, got: $digest", digest.contains("Across 2 questions"))
        assertTrue("Expected topic and subtopics, got: $digest", digest.contains("Hypothermia") && digest.contains("rewarming"))
    }

    @Test
    fun repository_persistsFoldersMovePruneAndDeleteSafely() {
        val tmpDir = Files.createTempDirectory("wikiedge_history_test").toFile()
        val file = File(tmpDir, ChatHistoryRepository.DEFAULT_FILE_NAME)
        var fakeNow = 1_700_000_000_000L
        val repo = ChatHistoryRepository(storageFile = file, clock = { fakeNow })

        val medFolder = repo.createFolder("Medical")
        assertNotNull(medFolder)
        assertEquals("Medical", medFolder!!.name)

        // Old unfiled session (10 days old)
        val oldTs = fakeNow - TimeUnit.DAYS.toMillis(10)
        fakeNow = oldTs
        val oldRec = repo.upsertSession(
            sessionId = "old-1",
            messages = listOf(
                ChatMessage(id = "m1", role = MessageRole.USER, text = "What causes dehydration?", timestampMs = oldTs),
                ChatMessage(id = "m2", role = MessageRole.ASSISTANT, text = "Loss of body water [WikiMed: Dehydration].", timestampMs = oldTs + 500),
            ),
        )
        assertNotNull(oldRec)

        // Recent filed session (today)
        fakeNow = oldTs + TimeUnit.DAYS.toMillis(10)
        val newRec = repo.upsertSession(
            sessionId = "new-1",
            messages = listOf(
                ChatMessage(id = "m3", role = MessageRole.USER, text = "How to treat a burn?", timestampMs = fakeNow),
                ChatMessage(id = "m4", role = MessageRole.ASSISTANT, text = "Cool with running water [WikiMed: Burn].", timestampMs = fakeNow + 500),
            ),
        )
        assertNotNull(newRec)
        repo.moveSessionsToFolder(setOf("new-1"), medFolder.id)
        repo.renameSession("new-1", "Kitchen Burn First Aid")

        // Updating session preserves folder and custom title
        repo.upsertSession(
            sessionId = "new-1",
            messages = listOf(
                ChatMessage(id = "m3", role = MessageRole.USER, text = "How to treat a burn?", timestampMs = fakeNow),
                ChatMessage(id = "m4", role = MessageRole.ASSISTANT, text = "Cool with running water [WikiMed: Burn].", timestampMs = fakeNow + 500),
                ChatMessage(id = "m5", role = MessageRole.USER, text = "What about blisters?", timestampMs = fakeNow + 1000),
                ChatMessage(id = "m6", role = MessageRole.ASSISTANT, text = "Do not pop blisters [WikiMed: Burn].", timestampMs = fakeNow + 1500),
            ),
        )
        val reloaded = ChatHistoryRepository(storageFile = file, clock = { fakeNow })
        val persistedNew = reloaded.getSession("new-1")
        assertNotNull(persistedNew)
        assertEquals(medFolder.id, persistedNew!!.folderId)
        assertEquals("Kitchen Burn First Aid", persistedNew.displayHeadline)
        assertEquals(2, persistedNew.summary.turnCount)

        // Prune older than 7 days removes old-1 but keeps new-1
        val pruned = reloaded.prune(PruneRule.OLDER_THAN_7_DAYS)
        assertEquals(1, pruned)
        assertNull(reloaded.getSession("old-1"))
        assertNotNull(reloaded.getSession("new-1"))

        // Deleting folder moves its sessions safely back to Unfiled (does not delete chats)
        reloaded.deleteFolder(medFolder.id)
        assertTrue(reloaded.snapshot.value.folders.isEmpty())
        val afterFolderDelete = reloaded.getSession("new-1")
        assertNotNull(afterFolderDelete)
        assertNull(afterFolderDelete!!.folderId)

        // Delete session explicitly
        assertEquals(1, reloaded.deleteSessions(setOf("new-1")))
        assertTrue(reloaded.snapshot.value.sessions.isEmpty())
        assertFalse(reloaded.renameFolder("missing", "Nope"))

        tmpDir.deleteRecursively()
    }

    @Test
    fun summarize_ignoresUnopenedSearchWikiCandidates() {
        val messages = listOf(
            SavedChatMessage(
                id = "u1",
                role = MessageRole.USER,
                text = "How can I purify drinking water in the field?",
                timestampMs = 1_000L,
            ),
            SavedChatMessage(
                id = "a1",
                role = MessageRole.ASSISTANT,
                text = """
                    **Heat (Boiling):**
                    Bring water to a rolling boil for 1 minute [WikiMed: Portable water purification].
                    **Filtration:**
                    Ceramic filters remove bacteria and protozoa [WikiMed: Portable water purification].
                    **Chemical Disinfection:**
                    Chlorine or iodine tablets provide residual protection [WikiMed: Portable water purification].
                """.trimIndent(),
                toolEvents = listOf(
                    ToolEvent(
                        toolName = "search_wiki",
                        arguments = mapOf("query" to "purify drinking water"),
                        resultPreview = "5 matches",
                        sources = listOf(
                            "WikiMed: Portable water purification",
                            "WikiMed: Ceramic water filter",
                            "Wikipedia: Rockaway Borough Well Field Superfund Site",
                            "Wikipedia: Conductivity (electrolytic)",
                        ),
                    ),
                    ToolEvent(
                        toolName = "get_article_outline",
                        arguments = mapOf("article_title" to "Portable water purification"),
                        resultPreview = "Portable water purification outline",
                        sources = listOf("WikiMed: Portable water purification"),
                    ),
                ),
                timestampMs = 2_000L,
            ),
        )

        val summary = ChatSummaryGenerator.summarize(messages)
        assertEquals("Portable water purification", summary.mainTopic)
        assertEquals(listOf("WikiMed: Portable water purification"), summary.sourcesUsed)
        assertFalse(
            "Un-opened search_wiki hit should not appear in subtopics: ${summary.subtopics}",
            summary.subtopics.any { it.contains("Rockaway", ignoreCase = true) || it.contains("Conductivity", ignoreCase = true) },
        )
        assertTrue(
            "Expected answer headings in subtopics, got: ${summary.subtopics}",
            summary.subtopics.any { it.contains("Boiling", ignoreCase = true) } &&
                summary.subtopics.any { it.contains("Filtration", ignoreCase = true) },
        )
    }

    @Test
    fun summarize_filtersMetaConversationalFollowUpsAndMergesDuplicateTopics() {
        val tmpDir = Files.createTempDirectory("wikiedge_merge_test").toFile()
        val file = File(tmpDir, ChatHistoryRepository.DEFAULT_FILE_NAME)
        var now = 1_700_000_000_000L
        val repo = ChatHistoryRepository(storageFile = file, clock = { now })

        // First chat on Portable water purification with a meta-chat follow-up
        repo.upsertSession(
            sessionId = "w1",
            messages = listOf(
                ChatMessage(id = "m1", role = MessageRole.USER, text = "How can I purify water?", timestampMs = now),
                ChatMessage(id = "m2", role = MessageRole.ASSISTANT, text = "Boil water [WikiMed: Portable water purification].", timestampMs = now + 100),
                ChatMessage(id = "m3", role = MessageRole.USER, text = "can I continue this chat then", timestampMs = now + 200),
                ChatMessage(id = "m4", role = MessageRole.ASSISTANT, text = "Sure, ask away.", timestampMs = now + 300),
            ),
        )
        val first = repo.getSession("w1")!!
        assertFalse(
            "Meta-chat turn should not appear in subtopics: ${first.summary.subtopics}",
            first.summary.subtopics.any { it.contains("continue", ignoreCase = true) },
        )

        // Second separate chat on the same topic later
        now += 60_000L
        val folder = repo.createFolder("Field Survival")!!
        repo.upsertSession(
            sessionId = "w2",
            messages = listOf(
                ChatMessage(id = "m5", role = MessageRole.USER, text = "How does SODIS work?", timestampMs = now),
                ChatMessage(id = "m6", role = MessageRole.ASSISTANT, text = "## Solar Disinfection\nUV light kills pathogens [WikiMed: Portable water purification].", timestampMs = now + 100),
            ),
        )
        repo.moveSessionsToFolder(setOf("w2"), folder.id)

        // Merge duplicate topics chronologically into 1 thread
        val absorbed = repo.mergeAllDuplicateTopics()
        assertEquals(1, absorbed)
        assertEquals(1, repo.snapshot.value.sessions.size)
        val merged = repo.snapshot.value.sessions.single()
        assertEquals("w2", merged.id)
        assertEquals(folder.id, merged.folderId)
        assertEquals(6, merged.messages.size)
        assertEquals("m1", merged.messages.first().id)

        // Add another duplicate and verify DEDUPLICATE_KEEP_LATEST drops older copy
        now += 60_000L
        repo.upsertSession(
            sessionId = "w3",
            messages = listOf(
                ChatMessage(id = "m7", role = MessageRole.USER, text = "Boiling time at altitude?", timestampMs = now),
                ChatMessage(id = "m8", role = MessageRole.ASSISTANT, text = "3 minutes above 2000m [WikiMed: Portable water purification].", timestampMs = now + 100),
            ),
        )
        val dropped = repo.prune(PruneRule.DEDUPLICATE_KEEP_LATEST)
        assertEquals(1, dropped)
        assertEquals("w3", repo.snapshot.value.sessions.single().id)

        tmpDir.deleteRecursively()
    }

    @Test
    fun codec_recoversGracefullyFromCorruptJson() {
        val empty = ChatHistoryCodec.decode("{not valid json")
        assertTrue(empty.folders.isEmpty())
        assertTrue(empty.sessions.isEmpty())
    }

    @Test
    fun extractShortTitle_distillsPromptsCitationsAndCustomTitlesToOneToThreeWords() {
        // Empty chat -> null (shows "WikiEdge")
        assertNull(ChatSummaryGenerator.extractShortTitle(emptyList()))

        // Prompt-only extraction (before assistant finishes)
        val romanPrompt = listOf(
            SavedChatMessage(
                id = "u1",
                role = MessageRole.USER,
                text = "Why does ancient Roman marine concrete get stronger in saltwater while modern concrete crumbles?",
                timestampMs = 1_000L,
            ),
        )
        assertEquals("Roman Marine Concrete", ChatSummaryGenerator.extractShortTitle(romanPrompt))

        val shrimpPrompt = listOf(
            SavedChatMessage(
                id = "u2",
                role = MessageRole.USER,
                text = "How does a pistol shrimp snap its claw to create a cavitation bubble?",
                timestampMs = 1_000L,
            ),
        )
        assertEquals("Pistol Shrimp", ChatSummaryGenerator.extractShortTitle(shrimpPrompt))

        // Upgrades to grounded wiki article title when cited
        val grounded = listOf(
            SavedChatMessage(
                id = "u3",
                role = MessageRole.USER,
                text = "Why can rewarming a severely hypothermic person's arms too fast cause cardiac arrest?",
                timestampMs = 1_000L,
            ),
            SavedChatMessage(
                id = "a3",
                role = MessageRole.ASSISTANT,
                text = "Peripheral vasodilation can trigger afterdrop [WikiMed: Hypothermia (medicine)].",
                timestampMs = 2_000L,
            ),
        )
        assertEquals("Hypothermia", ChatSummaryGenerator.extractShortTitle(grounded))

        // Preserves acronyms & respects customTitle override
        val cprPrompt = listOf(
            SavedChatMessage(
                id = "u4",
                role = MessageRole.USER,
                text = "What is CPR compression depth?",
                timestampMs = 1_000L,
            ),
        )
        assertEquals("CPR Compression Depth", ChatSummaryGenerator.extractShortTitle(cprPrompt))
        assertEquals("My Custom Title", ChatSummaryGenerator.extractShortTitle(grounded, customTitle = "My Custom Title"))
    }

    @Test
    fun formatCompactTimestamp_neverDuplicatesBucketDateContext() {
        val zone = ZoneId.of("UTC")
        val now = LocalDateTime.of(2026, 11, 30, 18, 30).atZone(zone).toInstant().toEpochMilli()
        val todayEarlier = LocalDateTime.of(2026, 11, 30, 14, 15).atZone(zone).toInstant().toEpochMilli()
        val yesterday = LocalDateTime.of(2026, 11, 29, 9, 5).atZone(zone).toInstant().toEpochMilli()
        val thisWeek = LocalDateTime.of(2026, 11, 26, 12, 0).atZone(zone).toInstant().toEpochMilli()
        val earlierSameYear = LocalDateTime.of(2026, 10, 14, 12, 0).atZone(zone).toInstant().toEpochMilli()

        assertEquals("2:15 PM", ChatSummaryGenerator.formatCompactTimestamp(todayEarlier, nowMs = now, zoneId = zone))
        assertEquals("9:05 AM", ChatSummaryGenerator.formatCompactTimestamp(yesterday, nowMs = now, zoneId = zone))
        assertEquals("Thu", ChatSummaryGenerator.formatCompactTimestamp(thisWeek, nowMs = now, zoneId = zone))
        assertEquals("Oct 14", ChatSummaryGenerator.formatCompactTimestamp(earlierSameYear, nowMs = now, zoneId = zone))
    }

    @Test
    fun formatCompactPreview_omitsBoilerplateAndDates() {
        val record = ChatSessionRecord(
            id = "s1",
            createdAtMs = 1_000L,
            updatedAtMs = 2_000L,
            summary = ChatSessionSummary(
                headline = "Hypothermia · Rewarming",
                mainTopic = "Hypothermia",
                subtopics = listOf("Rewarming", "Frostbite", "Afterdrop"),
                sourcesUsed = listOf("WikiMed: Hypothermia", "Wikipedia: Frostbite"),
                turnCount = 2,
            ),
            messages = emptyList(),
        )

        val previewNoFolder = ChatSummaryGenerator.formatCompactPreview(record)
        assertEquals("Rewarming, Frostbite · 2 sources", previewNoFolder)
        assertFalse(previewNoFolder.contains("Today"))
        assertFalse(previewNoFolder.contains("generally asked"))

        val previewWithFolder = ChatSummaryGenerator.formatCompactPreview(record, folderName = "Medical")
        assertEquals("Medical · Rewarming, Frostbite · 2 sources", previewWithFolder)
    }
}
