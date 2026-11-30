package com.dom.wikiedge.ui.onboarding

import com.dom.wikiedge.llm.AiCoreDiagnostics
import com.dom.wikiedge.llm.AiCoreProfile
import com.dom.wikiedge.llm.AiCoreProfileProbe
import com.dom.wikiedge.llm.AiCoreReadinessSnapshot
import com.dom.wikiedge.llm.ModelState
import com.dom.wikiedge.storage.DiscoveredModel
import com.dom.wikiedge.storage.ModelCatalog
import com.dom.wikiedge.storage.StorageOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingAdvisorTest {

    private fun localModel(name: String = "gemma-4-E2B-it.litertlm"): DiscoveredModel = DiscoveredModel(
        id = "/storage/emulated/0/Download/$name",
        name = name,
        sizeBytes = 2_588_147_712L,
        uriOrPath = "/storage/emulated/0/Download/$name",
        isFilePath = true,
        origin = StorageOrigin.ALL_FILES,
        folderHint = "Download",
        supported = true,
    )

    @Test
    fun shouldShowOnboardingOnLaunch_onlyForFreshUnconfiguredUsers() {
        assertTrue(
            OnboardingAdvisor.shouldShowOnboardingOnLaunch(
                hasCompletedInitialSetup = false,
                hasDismissedOnboarding = false,
                hasSavedLastModel = false,
                modelState = ModelState.Idle,
                enabledZimCount = 0,
            ),
        )
        assertFalse(
            OnboardingAdvisor.shouldShowOnboardingOnLaunch(
                hasCompletedInitialSetup = true,
                hasDismissedOnboarding = false,
                hasSavedLastModel = false,
                modelState = ModelState.Idle,
                enabledZimCount = 0,
            ),
        )
        assertFalse(
            OnboardingAdvisor.shouldShowOnboardingOnLaunch(
                hasCompletedInitialSetup = false,
                hasDismissedOnboarding = true,
                hasSavedLastModel = false,
                modelState = ModelState.Idle,
                enabledZimCount = 0,
            ),
        )
        assertFalse(
            OnboardingAdvisor.shouldShowOnboardingOnLaunch(
                hasCompletedInitialSetup = false,
                hasDismissedOnboarding = false,
                hasSavedLastModel = true,
                modelState = ModelState.Idle,
                enabledZimCount = 0,
            ),
        )
        assertFalse(
            OnboardingAdvisor.shouldShowOnboardingOnLaunch(
                hasCompletedInitialSetup = false,
                hasDismissedOnboarding = false,
                hasSavedLastModel = false,
                modelState = ModelState.Idle,
                enabledZimCount = 1,
            ),
        )
    }

    @Test
    fun recommendModelOption_prefersAiCoreReadyOnPixel() {
        val snapshot = AiCoreReadinessSnapshot(
            aicoreInstalled = true,
            aicoreEnabled = true,
            profiles = mapOf(
                AiCoreProfile.NANO_STABLE to AiCoreProfileProbe(
                    profile = AiCoreProfile.NANO_STABLE,
                    featureStatus = AiCoreDiagnostics.FEATURE_STATUS_AVAILABLE,
                ),
            ),
        )
        val rec = OnboardingAdvisor.recommendModelOption(
            modelState = ModelState.Idle,
            aiCoreReadiness = snapshot,
            discoveredModels = emptyList(),
            catalogModels = ModelCatalog.forDevice("Tensor G5"),
            isTensorG5 = true,
        )
        assertTrue(rec is RecommendedModelOption.AiCoreReady)
        assertEquals(AiCoreProfile.NANO_STABLE, (rec as RecommendedModelOption.AiCoreReady).profile)
    }

    @Test
    fun recommendModelOption_prefersAiCoreDownloadableBeforeBrowserDownload() {
        val snapshot = AiCoreReadinessSnapshot(
            aicoreInstalled = true,
            aicoreEnabled = true,
            profiles = mapOf(
                AiCoreProfile.NANO_STABLE to AiCoreProfileProbe(
                    profile = AiCoreProfile.NANO_STABLE,
                    featureStatus = AiCoreDiagnostics.FEATURE_STATUS_DOWNLOADABLE,
                ),
            ),
        )
        val rec = OnboardingAdvisor.recommendModelOption(
            modelState = ModelState.Idle,
            aiCoreReadiness = snapshot,
            discoveredModels = emptyList(),
            catalogModels = ModelCatalog.forDevice("Snapdragon 8 Gen 3"),
            isTensorG5 = false,
        )
        assertTrue(rec is RecommendedModelOption.AiCoreDownloadable)
        assertEquals(AiCoreProfile.NANO_STABLE, (rec as RecommendedModelOption.AiCoreDownloadable).profile)
    }

    @Test
    fun recommendModelOption_recommendsTensorG5CatalogOnGrapheneOsPixel10() {
        val grapheneSnapshot = AiCoreReadinessSnapshot(aicoreInstalled = false, aicoreEnabled = false)
        val rec = OnboardingAdvisor.recommendModelOption(
            modelState = ModelState.Idle,
            aiCoreReadiness = grapheneSnapshot,
            discoveredModels = emptyList(),
            catalogModels = ModelCatalog.forDevice("Google Tensor G5"),
            isTensorG5 = true,
        )
        assertTrue(rec is RecommendedModelOption.BrowserDownload)
        val dl = rec as RecommendedModelOption.BrowserDownload
        assertEquals(ModelCatalog.GEMMA_4_E2B_TPU_G5.id, dl.model.id)
        assertTrue(dl.isTensorG5)
    }

    @Test
    fun recommendModelOption_usesExistingLocalFileWhenAiCoreUnavailable() {
        val local = localModel()
        val rec = OnboardingAdvisor.recommendModelOption(
            modelState = ModelState.Idle,
            aiCoreReadiness = AiCoreReadinessSnapshot(aicoreInstalled = false),
            discoveredModels = listOf(local),
            catalogModels = ModelCatalog.forDevice("Tensor G5"),
            isTensorG5 = true,
        )
        assertTrue(rec is RecommendedModelOption.ExistingLocalFile)
        assertEquals(local.id, (rec as RecommendedModelOption.ExistingLocalFile).model.id)
    }

    @Test
    fun freeSpaceHelpers_enforceBufferAndFormatCleanly() {
        assertTrue(OnboardingAdvisor.hasEnoughFreeSpace(3_000_000_000L, 10_000_000_000L))
        assertFalse(OnboardingAdvisor.hasEnoughFreeSpace(3_000_000_000L, 3_100_000_000L))
        assertTrue(OnboardingAdvisor.hasEnoughFreeSpace(3_000_000_000L, -1L))
        assertNull(OnboardingAdvisor.formatFreeStorageLabel(-1L))
        assertTrue(OnboardingAdvisor.formatFreeStorageLabel(10L * 1024 * 1024 * 1024)!!.contains("GB free"))
    }
}
