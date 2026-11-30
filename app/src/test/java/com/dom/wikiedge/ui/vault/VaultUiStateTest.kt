package com.dom.wikiedge.ui.vault

import com.dom.wikiedge.llm.AiCoreDiagnostics
import com.dom.wikiedge.llm.AiCoreProfile
import com.dom.wikiedge.llm.AiCoreProfileProbe
import com.dom.wikiedge.llm.AiCoreReadinessSnapshot
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.storage.DiscoveredModel
import com.dom.wikiedge.storage.StorageOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultUiStateTest {

    private fun greenAiCoreSnapshot(): AiCoreReadinessSnapshot = AiCoreReadinessSnapshot(
        aicoreInstalled = true,
        aicoreVersion = "26.10.15.11",
        aicoreEnabled = true,
        isChecking = false,
        profiles = mapOf(
            AiCoreProfile.NANO_4_FULL to AiCoreProfileProbe(
                profile = AiCoreProfile.NANO_4_FULL,
                featureStatus = AiCoreDiagnostics.FEATURE_STATUS_AVAILABLE,
                baseModelName = "nano-v4-full",
                supportsFunctionCalling = true,
                supportsSystemPrompt = true,
            ),
            AiCoreProfile.NANO_4_FAST to AiCoreProfileProbe(
                profile = AiCoreProfile.NANO_4_FAST,
                featureStatus = AiCoreDiagnostics.FEATURE_STATUS_AVAILABLE,
                baseModelName = "nano-v4-fast",
                supportsFunctionCalling = true,
                supportsSystemPrompt = true,
            ),
        ),
    )

    private fun enabledZim(): VaultZimItem = VaultZimItem(
        id = "/storage/emulated/0/Kiwix/wikimed.zim",
        name = "wikipedia_en_medicine_nopic.zim",
        sourceLabel = "WikiMed",
        sizeBytes = 1_000_000_000L,
        uriOrPath = "/storage/emulated/0/Kiwix/wikimed.zim",
        isFilePath = true,
        origin = StorageOrigin.ALL_FILES,
        folderHint = "Kiwix",
        isEnabled = true,
        isLoaded = true,
        isOpening = false,
        articleCount = 371_000,
        hasFulltextIndex = true,
    )

    @Test
    fun availableModelCount_countsAiCoreAndLocalAndNeverZeroWhenReady() {
        val stateWithAiCore = VaultUiState(
            modelState = ModelState.Ready(backend = "AICore NPU", modelPath = "aicore://nano-4-full"),
            aiCoreReadiness = greenAiCoreSnapshot(),
        )
        assertEquals(2, stateWithAiCore.availableModelCount)

        // Even while probing (probes empty), active model means at least 1 model
        val stateWhileProbing = VaultUiState(
            modelState = ModelState.Ready(backend = "AICore NPU", modelPath = "aicore://nano-4-full"),
            aiCoreReadiness = AiCoreReadinessSnapshot(isChecking = true),
        )
        assertEquals(1, stateWhileProbing.availableModelCount)

        // Combined local .litertlm + AICore profiles
        val stateBoth = stateWithAiCore.copy(
            discoveredModels = listOf(
                DiscoveredModel(
                    id = "/Download/gemma4.litertlm",
                    name = "gemma4.litertlm",
                    sizeBytes = 3_000_000_000L,
                    uriOrPath = "/Download/gemma4.litertlm",
                    isFilePath = true,
                    origin = StorageOrigin.ALL_FILES,
                    folderHint = "Download",
                    supported = true,
                ),
            ),
        )
        assertEquals(3, stateBoth.availableModelCount)
    }

    @Test
    fun setupChecklist_staysHiddenWhenConfiguredAndResurfacesOnFirstTimeOrBrokenCheck() {
        val allGoodReturning = VaultUiState(
            hasAllFilesAccess = true,
            hasCompletedInitialSetup = true,
            aiCoreReadiness = greenAiCoreSnapshot(),
            discoveredZims = listOf(enabledZim()),
        )
        assertTrue(allGoodReturning.allSetupChecksPassed)
        assertFalse(allGoodReturning.shouldShowSetupChecklistInline)

        // First-time user still sees checklist until completing setup
        val firstTime = allGoodReturning.copy(hasCompletedInitialSetup = false)
        assertTrue(firstTime.shouldShowSetupChecklistInline)

        // Returning user whose All-files access got revoked sees checklist again
        val revokedAccess = allGoodReturning.copy(hasAllFilesAccess = false)
        assertTrue(revokedAccess.shouldShowSetupChecklistInline)

        // Returning user with 0 ZIMs enabled sees checklist again
        val zeroZims = allGoodReturning.copy(discoveredZims = emptyList())
        assertTrue(zeroZims.shouldShowSetupChecklistInline)

        // Returning user doesn't get a flash while AICore is mid-probe
        val checkingReturning = allGoodReturning.copy(
            aiCoreReadiness = AiCoreReadinessSnapshot(isChecking = true),
        )
        assertFalse(checkingReturning.shouldShowSetupChecklistInline)

        // GrapheneOS user with standalone .litertlm model + All-files + ZIM passes all checks & tucks checklist
        val grapheneOsReady = VaultUiState(
            modelState = ModelState.Ready(
                backend = "NPU",
                modelPath = "/storage/emulated/0/Download/gemma-4-E2B-it_Google_Tensor_G5.litertlm",
            ),
            hasAllFilesAccess = true,
            hasCompletedInitialSetup = true,
            aiCoreReadiness = AiCoreReadinessSnapshot(aicoreInstalled = false, isChecking = false),
            discoveredZims = listOf(enabledZim()),
        )
        assertTrue(grapheneOsReady.isLocalModelActive)
        assertTrue(grapheneOsReady.allSetupChecksPassed)
        assertFalse(grapheneOsReady.shouldShowSetupChecklistInline)
    }
}
