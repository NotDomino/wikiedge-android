package com.dom.wikiedge.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiCoreDiagnosticsTest {

    @Test
    fun modelPathCodecRoundTripsAllProfiles() {
        for (profile in AiCoreProfile.entries) {
            val path = AiCoreDiagnostics.modelPathFor(profile)
            assertTrue(AiCoreDiagnostics.isAiCoreModelPath(path))
            assertEquals(profile, AiCoreDiagnostics.profileFromModelPath(path))
        }
        assertFalse(AiCoreDiagnostics.isAiCoreModelPath("/storage/emulated/0/Download/gemma.litertlm"))
        assertFalse(AiCoreDiagnostics.isAiCoreModelPath(null))
        assertNull(AiCoreDiagnostics.profileFromModelPath("aicore:unknown_profile"))
    }

    @Test
    fun checklist_allGreenWhenNano4FullReadyWithToolsAllFilesAndZims() {
        val snapshot = AiCoreReadinessSnapshot(
            aicoreInstalled = true,
            aicoreVersion = "26.10.15.11.release.prod_aicore",
            aicoreEnabled = true,
            profiles = mapOf(
                AiCoreProfile.NANO_4_FULL to AiCoreProfileProbe(
                    profile = AiCoreProfile.NANO_4_FULL,
                    featureStatus = AiCoreDiagnostics.FEATURE_STATUS_AVAILABLE,
                    baseModelName = "Gemma 4 E4B",
                    supportsFunctionCalling = true,
                    supportsSystemPrompt = true,
                ),
            ),
        )

        val items = AiCoreDiagnostics.buildChecklist(
            snapshot = snapshot,
            selectedProfile = AiCoreProfile.NANO_4_FULL,
            hasAllFilesAccess = true,
            enabledZimCount = 2,
            hasLocalModelFile = false,
        )

        assertEquals(5, items.size)
        assertTrue("Expected all 5 checklist items PASS: $items", items.all { it.status == CheckStatus.PASS })
        assertTrue(items[0].detail.contains("v26.10.15.11"))
        assertTrue(items[1].detail.contains("Gemma 4 E4B"))
        assertTrue(items[4].detail.contains("2 offline archives"))
    }

    @Test
    fun checklist_guidesNewUserWhenPreviewNeedsEnablingOrModelDownloadable() {
        // Preview unavailable -> points directly to Developer Options
        val previewLocked = AiCoreReadinessSnapshot(
            aicoreInstalled = true,
            aicoreVersion = "26.10.15.11",
            aicoreEnabled = true,
            profiles = mapOf(
                AiCoreProfile.NANO_4_FULL to AiCoreProfileProbe(
                    profile = AiCoreProfile.NANO_4_FULL,
                    featureStatus = AiCoreDiagnostics.FEATURE_STATUS_UNAVAILABLE,
                ),
            ),
        )
        val previewItems = AiCoreDiagnostics.buildChecklist(
            snapshot = previewLocked,
            selectedProfile = AiCoreProfile.NANO_4_FULL,
            hasAllFilesAccess = false,
            enabledZimCount = 0,
            hasLocalModelFile = false,
        )
        val modelItem = previewItems.first { it.id == "aicore_model" }
        assertEquals(CheckStatus.ACTION_REQUIRED, modelItem.status)
        assertEquals(ChecklistAction.OPEN_DEVELOPER_OPTIONS, modelItem.action)
        assertEquals(CheckStatus.ACTION_REQUIRED, previewItems.first { it.id == "all_files" }.status)
        assertEquals(CheckStatus.WARNING, previewItems.first { it.id == "zim_archives" }.status)

        // Downloadable -> offers one-tap AICore download
        val downloadable = previewLocked.copy(
            profiles = mapOf(
                AiCoreProfile.NANO_4_FULL to AiCoreProfileProbe(
                    profile = AiCoreProfile.NANO_4_FULL,
                    featureStatus = AiCoreDiagnostics.FEATURE_STATUS_DOWNLOADABLE,
                ),
            ),
        )
        val dlItem = AiCoreDiagnostics.buildChecklist(
            snapshot = downloadable,
            selectedProfile = AiCoreProfile.NANO_4_FULL,
            hasAllFilesAccess = true,
            enabledZimCount = 1,
            hasLocalModelFile = false,
        ).first { it.id == "aicore_model" }
        assertEquals(CheckStatus.ACTION_REQUIRED, dlItem.status)
        assertEquals(ChecklistAction.TRIGGER_AICORE_DOWNLOAD, dlItem.action)
    }

    @Test
    fun checklist_handlesMissingAiCoreAndNeedsSystemUpdate() {
        val missing = AiCoreReadinessSnapshot(aicoreInstalled = false, aicoreEnabled = false)
        val missingItems = AiCoreDiagnostics.buildChecklist(
            snapshot = missing,
            selectedProfile = AiCoreProfile.NANO_4_FULL,
            hasAllFilesAccess = true,
            enabledZimCount = 1,
            hasLocalModelFile = false,
        )
        assertEquals(CheckStatus.UNAVAILABLE, missingItems.first { it.id == "aicore_pkg" }.status)

        val needsUpdate = AiCoreReadinessSnapshot(
            aicoreInstalled = true,
            aicoreEnabled = true,
            profiles = mapOf(
                AiCoreProfile.NANO_4_FULL to AiCoreProfileProbe(
                    profile = AiCoreProfile.NANO_4_FULL,
                    featureStatus = AiCoreDiagnostics.FEATURE_STATUS_UNAVAILABLE,
                    errorCode = AiCoreDiagnostics.ERR_NEEDS_SYSTEM_UPDATE,
                ),
            ),
        )
        val updateItem = AiCoreDiagnostics.buildChecklist(
            snapshot = needsUpdate,
            selectedProfile = AiCoreProfile.NANO_4_FULL,
            hasAllFilesAccess = true,
            enabledZimCount = 1,
            hasLocalModelFile = false,
        ).first { it.id == "aicore_model" }
        assertEquals(ChecklistAction.OPEN_AICORE_PLAY_STORE, updateItem.action)
    }

    @Test
    fun checklist_allGreenOnGrapheneOsWithStandaloneLitertlmModel() {
        val grapheneOs = AiCoreReadinessSnapshot(
            aicoreInstalled = false,
            aicoreEnabled = false,
            isChecking = false,
        )
        val items = AiCoreDiagnostics.buildChecklist(
            snapshot = grapheneOs,
            selectedProfile = AiCoreProfile.NANO_4_FULL,
            hasAllFilesAccess = true,
            enabledZimCount = 1,
            hasLocalModelFile = true,
            isLocalModelActive = true,
            activeLocalModelName = "gemma-4-E2B-it_Google_Tensor_G5.litertlm",
        )
        assertEquals(3, items.size)
        assertTrue("Expected all 3 standalone checklist items PASS: $items", items.all { it.status == CheckStatus.PASS })
        assertTrue(items[0].detail.contains("gemma-4-E2B-it_Google_Tensor_G5.litertlm"))
    }

    @Test
    fun checklist_offersGetWikisActionWhenZeroZimsEnabled() {
        val grapheneOs = AiCoreReadinessSnapshot(aicoreInstalled = false, isChecking = false)
        val items = AiCoreDiagnostics.buildChecklist(
            snapshot = grapheneOs,
            selectedProfile = AiCoreProfile.NANO_4_FULL,
            hasAllFilesAccess = true,
            enabledZimCount = 0,
            hasLocalModelFile = true,
        )
        val zimItem = items.first { it.id == "zim_archives" }
        assertEquals(CheckStatus.WARNING, zimItem.status)
        assertEquals(ChecklistAction.OPEN_ZIM_CATALOG, zimItem.action)
    }

    @Test
    fun formatGenAiError_explainsQuotaSafetyAndUpdateClearly() {
        assertTrue(AiCoreDiagnostics.formatGenAiError(AiCoreDiagnostics.ERR_BATTERY_QUOTA_EXCEEDED).contains("quota"))
        assertTrue(AiCoreDiagnostics.formatGenAiError(AiCoreDiagnostics.ERR_RESPONSE_PROCESSING).contains("safety"))
        assertTrue(AiCoreDiagnostics.formatGenAiError(AiCoreDiagnostics.ERR_NEEDS_SYSTEM_UPDATE).contains("Update"))
        assertTrue(AiCoreDiagnostics.formatGenAiError(AiCoreDiagnostics.ERR_REQUEST_TOO_LARGE).contains("New Chat"))
    }

    @Test
    fun controlTokenFilter_stripsThoughtAndCallBlocksAcrossArbitraryChunkBoundaries() {
        val raw = "<ctrl94>thought\nLet me search WikiMed first.\n<ctrl95>" +
            "<ctrl42>call:search_wiki{query:<ctrl46>water purification<ctrl46>}<ctrl43>" +
            "  Based on the archives, boil water for 1 minute [WikiMed: Portable water purification]. " +
            "Keep 3 < 5 and x > 2 intact."

        // Feed in tiny 3-char streaming chunks to exercise every partial tag boundary.
        val filter = GemmaControlTokenFilter()
        val streamed = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val end = (i + 3).coerceAtMost(raw.length)
            streamed.append(filter.feed(raw.substring(i, end)))
            i = end
        }
        streamed.append(filter.flush())

        assertEquals(
            "Based on the archives, boil water for 1 minute [WikiMed: Portable water purification]. Keep 3 < 5 and x > 2 intact.",
            streamed.toString(),
        )
    }

    @Test
    fun controlTokenFilter_doesNotLeakThoughtAfterBareLessThanSign() {
        val raw = "Hypothermia is defined as core temperature < 35 °C <ctrl94>thought secret internal reasoning<ctrl95>in humans."
        val filter = GemmaControlTokenFilter()
        val out = StringBuilder()
        for (ch in raw) {
            out.append(filter.feed(ch.toString()))
        }
        out.append(filter.flush())
        assertEquals(
            "Hypothermia is defined as core temperature < 35 °C in humans.",
            out.toString(),
        )
    }
}
