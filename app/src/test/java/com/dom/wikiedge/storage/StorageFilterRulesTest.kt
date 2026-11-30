package com.dom.wikiedge.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageFilterRulesTest {

    @Test
    fun filtersZimAndModelFileNames() {
        assertTrue(StorageFilterRules.isZimFileName("wikipedia_en_medicine_maxi_2026-01.zim"))
        assertTrue(StorageFilterRules.isZimFileName("WIKIMED.ZIM"))
        assertFalse(StorageFilterRules.isZimFileName(".hidden.zim"))
        assertFalse(StorageFilterRules.isZimFileName("wikipedia.zim.part"))
        assertFalse(StorageFilterRules.isZimFileName("wikipedia.zim.tmp"))
        assertFalse(StorageFilterRules.isZimFileName(".zim"))
        assertFalse(StorageFilterRules.isZimFileName("notes.txt"))

        assertTrue(StorageFilterRules.isModelFileName("gemma-4-E4B-it.litertlm"))
        assertTrue(StorageFilterRules.isModelFileName("GEMMA.LITERTLM"))
        assertFalse(StorageFilterRules.isModelFileName("gemma-4-E4B-it.litertlm.part"))
        assertFalse(StorageFilterRules.isModelFileName("gemma-4-E4B-it.litertlm.crdownload"))
        assertFalse(StorageFilterRules.isModelFileName("gemma-4-E4B-it.litertlm.tmp"))
        assertFalse(StorageFilterRules.isModelFileName(".model.litertlm"))
        assertFalse(StorageFilterRules.isModelFileName("model.task"))
        assertFalse(StorageFilterRules.isModelFileName(".litertlm"))
    }

    @Test
    fun detectsInProgressBrowserDownloadsWithoutMatchingFinishedFiles() {
        assertTrue(StorageFilterRules.isInProgressModelFileName("gemma-4-E4B-it.litertlm.crdownload"))
        assertTrue(StorageFilterRules.isInProgressModelFileName("gemma-4-E2B-it_Google_Tensor_G5.litertlm.part"))
        assertTrue(StorageFilterRules.isInProgressModelFileName("GEMMA.LITERTLM.TMP"))
        assertFalse(StorageFilterRules.isInProgressModelFileName("gemma-4-E4B-it.litertlm"))
        assertFalse(StorageFilterRules.isInProgressModelFileName(".hidden.litertlm.crdownload"))
        assertFalse(StorageFilterRules.isInProgressModelFileName(".litertlm.part"))
        assertFalse(StorageFilterRules.isInProgressModelFileName("wikipedia.zim.crdownload"))
        assertFalse(StorageFilterRules.isInProgressModelFileName("notes.txt.crdownload"))

        assertTrue(StorageFilterRules.isInProgressZimFileName("wikipedia_en_medicine.zim.crdownload"))
        assertTrue(StorageFilterRules.isInProgressZimFileName("wikimed.zim.part"))
        assertTrue(StorageFilterRules.isInProgressZimFileName("WIKIPEDIA.ZIM.TMP"))
        assertFalse(StorageFilterRules.isInProgressZimFileName("wikimed.zim"))
        assertFalse(StorageFilterRules.isInProgressZimFileName(".wikimed.zim.part"))
        assertFalse(StorageFilterRules.isInProgressZimFileName(".zim.tmp"))
        assertFalse(StorageFilterRules.isInProgressZimFileName("gemma-4-E4B-it.litertlm.part"))

        val priorityPaths = StorageFilterRules.PRIORITY_RELATIVE_ROOTS.map { it.first }
        assertTrue("Models" in priorityPaths)
        assertTrue("AI" in priorityPaths)
    }

    @Test
    fun skipsAndroidDataAndObbButAllowsAndroidMediaKiwix() {
        // Must skip Android/data and Android/obb
        assertTrue(StorageFilterRules.shouldSkipDirectoryPath("Android/data"))
        assertTrue(StorageFilterRules.shouldSkipDirectoryPath("/storage/emulated/0/Android/data/org.kiwix.kiwixmobile"))
        assertTrue(StorageFilterRules.shouldSkipDirectoryPath("/storage/emulated/0/Android/obb/com.example.game"))
        assertTrue(StorageFilterRules.shouldSkipDirectoryPath("primary:Android/data/org.kiwix.kiwixmobile/files"))
        assertTrue(StorageFilterRules.shouldSkipDirectoryPath("primary:Android/OBB/foo"))
        assertTrue(StorageFilterRules.shouldSkipDirectoryPath("Download/.thumbnails"))
        assertTrue(StorageFilterRules.shouldSkipDirectoryPath("LOST.DIR"))

        // Must allow Android/media (Kiwix shared library!) and Download/WikiEdge
        assertFalse(StorageFilterRules.shouldSkipDirectoryPath("Android"))
        assertFalse(StorageFilterRules.shouldSkipDirectoryPath("Android/media"))
        assertFalse(StorageFilterRules.shouldSkipDirectoryPath("Android/media/org.kiwix.kiwixmobile/Kiwix"))
        assertFalse(StorageFilterRules.shouldSkipDirectoryPath(StorageFilterRules.KIWIX_DEFAULT_PATH))
        assertFalse(StorageFilterRules.shouldSkipDirectoryPath("Download/WikiEdge"))
        assertFalse(StorageFilterRules.shouldSkipDirectoryPath("1234-ABCD:WikiEdge/zims"))
    }

    @Test
    fun enforcesDepthLimitAndDirectoryFilters() {
        assertTrue(
            StorageFilterRules.shouldDescend(
                currentDepth = 0,
                maxDepth = 6,
                dirName = "Kiwix",
                fullOrRelativePath = "Android/media/org.kiwix.kiwixmobile/Kiwix",
            )
        )
        assertFalse(
            StorageFilterRules.shouldDescend(
                currentDepth = 6,
                maxDepth = 6,
                dirName = "TooDeep",
                fullOrRelativePath = "a/b/c/d/e/f/TooDeep",
            )
        )
        assertFalse(
            StorageFilterRules.shouldDescend(
                currentDepth = 1,
                maxDepth = 6,
                dirName = "data",
                fullOrRelativePath = "Android/data",
            )
        )
        assertFalse(
            StorageFilterRules.shouldDescend(
                currentDepth = 1,
                maxDepth = 6,
                dirName = ".hidden",
                fullOrRelativePath = "Download/.hidden",
            )
        )
    }

    @Test
    fun deduplicatesPreferringDirectFilePathsOverSafUris() {
        val safZim = DiscoveredZim(
            id = "content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix/document/wikimed.zim",
            name = "wikipedia_en_medicine.zim",
            sizeBytes = 1_800_000_000L,
            uriOrPath = "content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix/document/wikimed.zim",
            isFilePath = false,
            origin = StorageOrigin.SAF_TREE,
            sourceLabel = "WikiMed",
            folderHint = "Internal / Kiwix",
        )
        val directZim = DiscoveredZim(
            id = "/storage/emulated/0/Android/media/org.kiwix.kiwixmobile/Kiwix/wikipedia_en_medicine.zim",
            name = "wikipedia_en_medicine.zim",
            sizeBytes = 1_800_000_000L,
            uriOrPath = "/storage/emulated/0/Android/media/org.kiwix.kiwixmobile/Kiwix/wikipedia_en_medicine.zim",
            isFilePath = true,
            origin = StorageOrigin.ALL_FILES,
            sourceLabel = "WikiMed",
            folderHint = "Kiwix library",
        )

        val dedupedZims = StorageFilterRules.deduplicateZims(listOf(safZim, directZim))
        assertEquals(1, dedupedZims.size)
        assertTrue(dedupedZims[0].isFilePath)
        assertEquals(StorageOrigin.ALL_FILES, dedupedZims[0].origin)

        val safModel = DiscoveredModel(
            id = "content://doc/gemma.litertlm",
            name = "gemma-4-E4B-it.litertlm",
            sizeBytes = 3_500_000_000L,
            uriOrPath = "content://doc/gemma.litertlm",
            isFilePath = false,
            origin = StorageOrigin.SAF_TREE,
            folderHint = "Download / WikiEdge",
        )
        val directModel = DiscoveredModel(
            id = "/storage/emulated/0/Download/WikiEdge/gemma-4-E4B-it.litertlm",
            name = "gemma-4-E4B-it.litertlm",
            sizeBytes = 3_500_000_000L,
            uriOrPath = "/storage/emulated/0/Download/WikiEdge/gemma-4-E4B-it.litertlm",
            isFilePath = true,
            origin = StorageOrigin.ALL_FILES,
            folderHint = "Download / WikiEdge",
        )

        val dedupedModels = StorageFilterRules.deduplicateModels(listOf(safModel, directModel))
        assertEquals(1, dedupedModels.size)
        assertEquals(StorageOrigin.ALL_FILES, dedupedModels[0].origin)
    }

    @Test
    fun extractsReadableFolderHintsAndFormatsSizes() {
        val kiwixTree = "content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix"
        assertEquals(
            "Internal / Android/media/org.kiwix.kiwixmobile/Kiwix",
            StorageFilterRules.extractFolderHintFromTreeUri(kiwixTree),
        )

        val usbTree = "content://com.android.externalstorage.documents/tree/9A12-4F8C%3AWikiEdge"
        assertEquals(
            "External (9A12-4F8C) / WikiEdge",
            StorageFilterRules.extractFolderHintFromTreeUri(usbTree),
        )

        assertEquals("Unknown size", StorageFilterRules.formatByteSize(-1L))
        assertEquals("512 B", StorageFilterRules.formatByteSize(512L))
        assertEquals("1.5 KB", StorageFilterRules.formatByteSize(1536L))
        assertEquals("2.0 MB", StorageFilterRules.formatByteSize(2L * 1024L * 1024L))
        assertEquals("1.50 GB", StorageFilterRules.formatByteSize((1.5 * 1024 * 1024 * 1024).toLong()))
    }
}
