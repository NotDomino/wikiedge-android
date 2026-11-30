package com.dom.wikiedge.zim

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ZimFileImporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeZimFileName_enforcesSafeNameAndZimExtension() {
        assertEquals("archive.zim", ZimFileImporter.sanitizeZimFileName(null))
        assertEquals("archive.zim", ZimFileImporter.sanitizeZimFileName("   "))
        assertEquals("wikimed_en.zim", ZimFileImporter.sanitizeZimFileName("/storage/Download/wikimed en.zim"))
        assertEquals("simple_wiki.zim", ZimFileImporter.sanitizeZimFileName("simple wiki"))
    }

    @Test
    fun resolveDestinationFile_avoidsClobberingExistingArchives() {
        val dir = tempFolder.newFolder("zims")
        val first = File(dir, "wikimed.zim").apply { writeBytes(ByteArray(16)) }
        assertTrue(ZimFileImporter.shouldSkipExisting(first, 16L))
        assertFalse(ZimFileImporter.shouldSkipExisting(first, 32L))

        val alt = ZimFileImporter.resolveDestinationFile(dir, "wikimed.zim", allowOverwrite = false)
        assertEquals("wikimed_2.zim", alt.name)
    }

    @Test
    fun copyStreamCancellable_copiesBytesAndEnforcesLimits() = runBlocking {
        val payload = ByteArray(1024 * 10) { (it % 251).toByte() }
        val out = ByteArrayOutputStream()
        var lastReported = 0L

        val total = ZimFileImporter.copyStreamCancellable(
            input = ByteArrayInputStream(payload),
            output = out,
            bufferSize = 1024,
            progressIntervalBytes = 2048,
            maxBytes = 1024 * 20L,
            usableSpaceProvider = { 10L * 1024 * 1024 * 1024 },
        ) { copied ->
            lastReported = copied
        }

        assertEquals(payload.size.toLong(), total)
        assertEquals(payload.size.toLong(), lastReported)
        assertArrayEquals(payload, out.toByteArray())

        // Exceeding maxBytes aborts cleanly
        var threw = false
        try {
            ZimFileImporter.copyStreamCancellable(
                input = ByteArrayInputStream(payload),
                output = ByteArrayOutputStream(),
                bufferSize = 1024,
                maxBytes = 2048L,
            ) {}
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("Expected IOException when stream exceeds maxBytes", threw)
    }
}
