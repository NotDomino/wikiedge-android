package com.dom.wikiedge.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSystemScannerTest {

    private fun tempRoot(): File = Files.createTempDirectory("wikiedge-scan").toFile().apply { deleteOnExit() }

    private fun File.touch(rel: String, bytes: Int = 10): File =
        File(this, rel).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }

    private fun scanner(deadline: Long = Long.MAX_VALUE) = FileSystemScanner(deadlineNanos = deadline)

    @Test
    fun findsZimsModelsTaskAndInProgressFiles_withSizeAndHint_withoutOpening() {
        val root = tempRoot()
        root.touch("Android/media/org.kiwix.kiwixmobile/Kiwix/wikimed.zim", 123)
        root.touch("Download/WikiEdge/gemma-4-E4B-it.litertlm", 456)
        root.touch("Download/gemma3.task", 7)
        root.touch("Download/notes.txt")
        root.touch("Download/partial.zim.part", 99)
        root.touch("Download/gemma-4-E2B-it_Google_Tensor_G5.litertlm.crdownload", 2048)

        val found = ArrayList<FoundFile>()
        val s = scanner()
        assertTrue(s.scanRoot(root, "Internal", maxDepth = 6, onFound = { found.add(it) }))

        val byName = found.associateBy { it.name }
        assertEquals(
            setOf(
                "wikimed.zim",
                "gemma-4-E4B-it.litertlm",
                "gemma3.task",
                "partial.zim.part",
                "gemma-4-E2B-it_Google_Tensor_G5.litertlm.crdownload",
            ),
            byName.keys,
        )
        assertEquals(FoundKind.ZIM, byName.getValue("wikimed.zim").kind)
        assertEquals(123L, byName.getValue("wikimed.zim").sizeBytes)
        assertEquals("Internal / Android/media/org.kiwix.kiwixmobile/Kiwix", byName.getValue("wikimed.zim").folderHint)
        assertEquals(FoundKind.MODEL, byName.getValue("gemma-4-E4B-it.litertlm").kind)
        assertEquals(FoundKind.UNSUPPORTED_MODEL, byName.getValue("gemma3.task").kind)
        assertEquals(FoundKind.IN_PROGRESS_ZIM, byName.getValue("partial.zim.part").kind)
        assertEquals(99L, byName.getValue("partial.zim.part").sizeBytes)
        assertEquals(
            FoundKind.IN_PROGRESS_MODEL,
            byName.getValue("gemma-4-E2B-it_Google_Tensor_G5.litertlm.crdownload").kind,
        )
        assertEquals(2048L, byName.getValue("gemma-4-E2B-it_Google_Tensor_G5.litertlm.crdownload").sizeBytes)
        assertTrue(s.foldersScanned >= 6)
    }

    @Test
    fun skipsAndroidDataObbHiddenDirs_andRespectsDepth() {
        val root = tempRoot()
        root.touch("Android/data/com.google.ai.edge.gallery/files/m.litertlm")
        root.touch("Android/obb/x/y.zim")
        root.touch(".hidden/z.zim")
        root.touch("a/b/c/d/e/f/deep.zim")
        root.touch("a/b/shallow.zim")

        val found = ArrayList<String>()
        scanner().scanRoot(root, "R", maxDepth = 5, onFound = { found.add(it.name) })
        assertEquals(listOf("shallow.zim"), found)
    }

    @Test
    fun skipsHugeDirectories_whenLimitSet() {
        val root = tempRoot()
        val big = File(root, "DCIM").apply { mkdirs() }
        repeat(30) { File(big, "img$it.jpg").writeBytes(ByteArray(1)) }
        root.touch("DCIM/hidden_in_big.zim")
        root.touch("Small/ok.zim")

        val found = ArrayList<String>()
        scanner().scanRoot(root, "R", maxDepth = 5, maxEntriesPerDir = 20, onFound = { found.add(it.name) })
        assertEquals(listOf("ok.zim"), found)
    }

    @Test
    fun sharedVisitedSet_avoidsRescanningPriorityRoots() {
        val root = tempRoot()
        root.touch("Download/a.zim")
        val found = ArrayList<String>()
        val s = scanner()
        s.scanRoot(File(root, "Download"), "Download", maxDepth = 8, onFound = { found.add(it.name) })
        s.scanRoot(root, "Sweep", maxDepth = 5, onFound = { found.add(it.name) })
        assertEquals(listOf("a.zim"), found)
        // Scanning the same root twice is a no-op.
        s.scanRoot(root, "Again", maxDepth = 5, onFound = { found.add(it.name) })
        assertEquals(1, found.size)
    }

    @Test
    fun stopsAtDeadline_andOnCancellation() {
        val root = tempRoot()
        root.touch("x/a.zim")
        val expired = FileSystemScanner(deadlineNanos = 0L, clock = { 1L })
        assertFalse(expired.scanRoot(root, "R", maxDepth = 5, onFound = {}))
        assertTrue(expired.timedOut)
        assertTrue(expired.stopped)

        val cancelled = FileSystemScanner(deadlineNanos = Long.MAX_VALUE, isActive = { false })
        val found = ArrayList<String>()
        assertFalse(cancelled.scanRoot(root, "R", maxDepth = 5, onFound = { found.add(it.name) }))
        assertTrue(found.isEmpty())
        assertFalse(cancelled.timedOut)
    }

    @Test
    fun missingRoot_isIgnored() {
        assertTrue(scanner().scanRoot(File("/definitely/not/here"), "R", maxDepth = 3, onFound = {}))
    }
}
