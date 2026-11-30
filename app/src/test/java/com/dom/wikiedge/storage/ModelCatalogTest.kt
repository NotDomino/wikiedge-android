package com.dom.wikiedge.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun detectsTensorG5CaseInsensitively() {
        assertTrue(ModelCatalog.isTensorG5("Tensor G5"))
        assertTrue(ModelCatalog.isTensorG5("Google Tensor G5"))
        assertTrue(ModelCatalog.isTensorG5("tensor g5"))
        assertFalse(ModelCatalog.isTensorG5("Tensor G4"))
        assertFalse(ModelCatalog.isTensorG5("Snapdragon 8 Elite"))
        assertFalse(ModelCatalog.isTensorG5(null))
        assertFalse(ModelCatalog.isTensorG5(""))
    }

    @Test
    fun forDevice_tensorG5_recommendsTpuModelFirstFollowedByGeneralModels() {
        val models = ModelCatalog.forDevice("Tensor G5")
        assertEquals(4, models.size)
        assertEquals(ModelCatalog.GEMMA_4_E2B_TPU_G5.id, models[0].id)
        assertTrue(models[0].recommended)
        assertTrue(models[0].requiresTensorG5)
        assertEquals("NPU", models[0].backendHint)

        assertEquals(ModelCatalog.GEMMA_4_E4B.id, models[1].id)
        assertFalse(models[1].recommended)
        assertEquals(ModelCatalog.GEMMA_4_E2B.id, models[2].id)
        assertFalse(models[2].recommended)
        assertEquals(ModelCatalog.QWEN_2_5_1_5B.id, models[3].id)
        assertFalse(models[3].recommended)
    }

    @Test
    fun forDevice_nonTensorG5_filtersOutTpuModelAndRecommendsGemma4E4B() {
        for (soc in listOf("Snapdragon 8 Elite", null, "")) {
            val models = ModelCatalog.forDevice(soc)
            assertEquals(3, models.size)
            assertTrue(models.none { it.requiresTensorG5 })
            assertEquals(ModelCatalog.GEMMA_4_E4B.id, models[0].id)
            assertTrue(models[0].recommended)
            assertEquals(ModelCatalog.GEMMA_4_E2B.id, models[1].id)
            assertFalse(models[1].recommended)
            assertEquals(ModelCatalog.QWEN_2_5_1_5B.id, models[2].id)
            assertFalse(models[2].recommended)
        }
    }

    @Test
    fun forDevice_adaptsRecommendationByDeviceRamTier() {
        // 12 GB+ phone (~11.2 GB reported totalMem) -> Gemma 4 E4B
        val highRam = ModelCatalog.forDevice("Snapdragon 8 Gen 3", totalRamBytes = 11_200_000_000L)
        assertEquals(ModelCatalog.GEMMA_4_E4B.id, highRam[0].id)
        assertTrue(highRam[0].recommended)

        // 8 GB phone (~7.4 GB reported totalMem) -> Gemma 4 E2B first
        val midRam = ModelCatalog.forDevice("Snapdragon 8 Gen 2", totalRamBytes = 7_400_000_000L)
        assertEquals(ModelCatalog.GEMMA_4_E2B.id, midRam[0].id)
        assertTrue(midRam[0].recommended)
        assertFalse(midRam[1].recommended)

        // 6 GB phone (~5.5 GB reported totalMem) -> Qwen 2.5 1.5B first
        val lowRam = ModelCatalog.forDevice("Dimensity 7050", totalRamBytes = 5_500_000_000L)
        assertEquals(ModelCatalog.QWEN_2_5_1_5B.id, lowRam[0].id)
        assertTrue(lowRam[0].recommended)
        assertFalse(lowRam[1].recommended)
    }

    @Test
    fun catalogEntriesHaveVerifiedPublicHuggingFaceDownloadUrls() {
        assertEquals(4, ModelCatalog.ALL_MODELS.size)
        for (model in ModelCatalog.ALL_MODELS) {
            assertTrue("Expected https://huggingface.co/litert-community/ for ${model.id}",
                model.downloadUrl.startsWith("https://huggingface.co/litert-community/"))
            assertTrue("Expected /resolve/main/ for ${model.id}",
                model.downloadUrl.contains("/resolve/main/"))
            assertTrue("Expected ?download=true for ${model.id}",
                model.downloadUrl.endsWith("${model.fileName}?download=true"))
            assertTrue("Expected valid .litertlm filename for ${model.id}",
                StorageFilterRules.isModelFileName(model.fileName))
            assertTrue("Expected positive size for ${model.id}", model.sizeBytes > 1_000_000_000L)
        }
    }

    @Test
    fun classifyIncomingFile_handlesDisplayNamesSafUrisAndEdgeCases() {
        // Direct display names
        assertEquals(
            IncomingFileKind.MODEL,
            ModelCatalog.classifyIncomingFile("gemma-4-E2B-it_Google_Tensor_G5.litertlm", "content://media/external/downloads/42"),
        )
        assertEquals(
            IncomingFileKind.ZIM,
            ModelCatalog.classifyIncomingFile("wikipedia_en_medicine_maxi_2026-01.zim", "content://downloads/all_downloads/99"),
        )
        assertEquals(
            IncomingFileKind.UNSUPPORTED_MODEL,
            ModelCatalog.classifyIncomingFile("gemma3-1b.task", "content://downloads/all_downloads/7"),
        )
        assertEquals(
            IncomingFileKind.UNKNOWN,
            ModelCatalog.classifyIncomingFile("notes.pdf", "content://downloads/all_downloads/8"),
        )

        // Partial browser downloads are NOT ready to load
        assertEquals(
            IncomingFileKind.UNKNOWN,
            ModelCatalog.classifyIncomingFile("gemma-4-E4B-it.litertlm.crdownload", null),
        )
        assertEquals(
            IncomingFileKind.UNKNOWN,
            ModelCatalog.classifyIncomingFile("wikimed.zim.part", null),
        )

        // Fallback to URL-encoded SAF / file URI when displayName is null or generic
        assertEquals(
            IncomingFileKind.MODEL,
            ModelCatalog.classifyIncomingFile(
                displayName = null,
                uriString = "content://com.android.externalstorage.documents/document/primary%3ADownload%2Fgemma-4-E4B-it.litertlm",
            ),
        )
        assertEquals(
            IncomingFileKind.ZIM,
            ModelCatalog.classifyIncomingFile(
                displayName = "document",
                uriString = "file:///storage/emulated/0/Download/wikimed.zim",
            ),
        )
        assertEquals(
            IncomingFileKind.UNKNOWN,
            ModelCatalog.classifyIncomingFile(null, null),
        )
    }
}
