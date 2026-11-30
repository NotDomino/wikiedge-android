package com.dom.wikiedge.llm

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LlmComponentsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun systemPromptContainsRequiredRulesAndTools() {
        assertTrue(SYSTEM_PROMPT.contains("search_wiki"))
        assertTrue(SYSTEM_PROMPT.contains("get_article_outline"))
        assertTrue(SYSTEM_PROMPT.contains("read_article_section"))
        assertTrue(SYSTEM_PROMPT.contains("[WikiMed:"))
        assertTrue(SYSTEM_PROMPT.contains("[Wikipedia:"))
        assertTrue(SYSTEM_PROMPT.contains("base model memory", ignoreCase = true))
        assertTrue(SYSTEM_PROMPT.contains("unverified", ignoreCase = true))
    }

    @Test
    fun validateModelFileChecksExistenceTypeAndSize() {
        assertNotNull(LlmManager.validateModelFile(""))
        assertNotNull(LlmManager.validateModelFile("   "))

        val missing = File(tempFolder.root, "missing.litertlm")
        assertNotNull(LlmManager.validateModelFile(missing.absolutePath))

        val dir = tempFolder.newFolder("not-a-file")
        assertNotNull(LlmManager.validateModelFile(dir.absolutePath))

        val empty = tempFolder.newFile("empty.litertlm")
        assertNotNull(LlmManager.validateModelFile(empty.absolutePath))

        val valid = tempFolder.newFile("gemma-4-E4B-it.litertlm").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        assertNull(LlmManager.validateModelFile(valid.absolutePath))
    }

    @Test
    fun metricsPreferBenchmarkValuesWhenAvailable() {
        val metrics = LlmManager.metricsFromValuesOrEstimate(
            decodeTokensPerSecond = 24.8,
            prefillTokensPerSecond = 210.5,
            timeToFirstTokenSec = 0.35,
            decodeTokenCount = 64,
            startTimeNanos = 0L,
            firstTokenNanos = 500_000_000L,
            endTimeNanos = 2_500_000_000L,
            totalChars = 200,
        )

        assertFalse(metrics.isEstimated)
        assertEquals(24.8, metrics.tokensPerSecond, 0.001)
        assertEquals(210.5, metrics.prefillTokensPerSecond!!, 0.001)
        assertEquals(0.35, metrics.timeToFirstTokenSec!!, 0.001)
        assertEquals(64, metrics.decodeTokenCount)
    }

    @Test
    fun metricsFallBackToCharEstimateWhenBenchmarkUnavailable() {
        val metrics = LlmManager.metricsFromValuesOrEstimate(
            decodeTokensPerSecond = null,
            prefillTokensPerSecond = null,
            timeToFirstTokenSec = null,
            decodeTokenCount = 0,
            startTimeNanos = 1_000_000_000L,
            firstTokenNanos = 1_500_000_000L,
            endTimeNanos = 3_500_000_000L, // 2.0s decode elapsed
            totalChars = 400, // ~100 tokens -> ~50 tok/s
        )

        assertTrue(metrics.isEstimated)
        assertEquals(50.0, metrics.tokensPerSecond, 0.01)
        assertEquals(0.5, metrics.timeToFirstTokenSec!!, 0.001)
        assertEquals(100, metrics.decodeTokenCount)
    }

    @Test
    fun sanitizeFileNamePreventsTraversalAndHandlesNull() {
        assertEquals("gemma-4-E4B-it.litertlm", ModelFileImporter.sanitizeFileName("gemma-4-E4B-it.litertlm"))
        assertEquals("model.litertlm", ModelFileImporter.sanitizeFileName("../secret/model.litertlm"))
        assertEquals("my_model.litertlm", ModelFileImporter.sanitizeFileName("my model.litertlm"))
        assertEquals(ModelFileImporter.DEFAULT_MODEL_FILENAME, ModelFileImporter.sanitizeFileName(null))
        assertEquals(ModelFileImporter.DEFAULT_MODEL_FILENAME, ModelFileImporter.sanitizeFileName("   "))
    }

    @Test
    fun shouldSkipExistingOnlyWhenExactSameNonZeroSize() {
        val existing = tempFolder.newFile("gemma.litertlm").apply {
            writeBytes(ByteArray(1024) { 7 })
        }
        assertTrue(ModelFileImporter.shouldSkipExisting(existing, 1024L))
        assertFalse(ModelFileImporter.shouldSkipExisting(existing, 2048L))
        assertFalse(ModelFileImporter.shouldSkipExisting(existing, -1L))
        assertFalse(ModelFileImporter.shouldSkipExisting(existing, 0L))
    }

    @Test
    fun copyStreamCancellableCopiesAndReportsProgress() = runTest {
        val payload = ByteArray(10_000) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        val progressEvents = mutableListOf<Long>()

        val copied = ModelFileImporter.copyStreamCancellable(
            input = ByteArrayInputStream(payload),
            output = output,
            bufferSize = 1024,
            progressIntervalBytes = 3000L,
            onProgress = { progressEvents.add(it) },
        )

        assertEquals(payload.size.toLong(), copied)
        assertArrayEquals(payload, output.toByteArray())
        assertTrue(progressEvents.size >= 3)
        assertEquals(payload.size.toLong(), progressEvents.last())
    }

    @Test
    fun copyStreamCancellableStopsPromptlyOnCancellation() = runTest {
        val infiniteStream = object : InputStream() {
            override fun read(): Int = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(1, off, off + len)
                return len
            }
        }
        val output = ByteArrayOutputStream()
        var cancelled = false
        var bytesBeforeCancel = 0L

        lateinit var copyJob: kotlinx.coroutines.Job
        copyJob = launch {
            try {
                ModelFileImporter.copyStreamCancellable(
                    input = infiniteStream,
                    output = output,
                    bufferSize = 512,
                    progressIntervalBytes = 1024L,
                    onProgress = { copied ->
                        bytesBeforeCancel = copied
                        if (copied >= 2048L) {
                            copyJob.cancel()
                        }
                    },
                )
            } catch (ce: CancellationException) {
                cancelled = true
                throw ce
            }
        }
        copyJob.join()

        assertTrue(cancelled)
        assertTrue(copyJob.isCancelled)
        assertTrue(bytesBeforeCancel >= 2048L)
    }

    @Test
    fun copyStreamCancellableAbortsWhenExceedingMaxBytes() = runTest {
        val payload = ByteArray(10_000) { 1 }
        val output = ByteArrayOutputStream()
        var failed = false
        try {
            ModelFileImporter.copyStreamCancellable(
                input = ByteArrayInputStream(payload),
                output = output,
                bufferSize = 1024,
                maxBytes = 4096L,
                onProgress = {},
            )
        } catch (io: java.io.IOException) {
            failed = io.message?.contains("exceeded maximum allowed size") == true
        }
        assertTrue("Expected IOException when stream exceeds maxBytes", failed)
        assertTrue(output.size() <= 4096)
    }

    @Test
    fun copyStreamCancellableAbortsWhenFreeSpaceDropsBelowMargin() = runTest {
        val payload = ByteArray(10_000) { 2 }
        val output = ByteArrayOutputStream()
        var checks = 0
        var failed = false
        try {
            ModelFileImporter.copyStreamCancellable(
                input = ByteArrayInputStream(payload),
                output = output,
                bufferSize = 1024,
                maxBytes = 100_000L,
                freeSpaceCheckIntervalBytes = 2048L,
                minFreeSpaceBytes = 5000L,
                usableSpaceProvider = {
                    checks++
                    if (checks >= 2) 1000L else 50_000L
                },
                onProgress = {},
            )
        } catch (io: java.io.IOException) {
            failed = io.message?.contains("storage running low") == true
        }
        assertTrue("Expected IOException when free space drops below margin", failed)
        assertTrue(output.size() < payload.size)
    }

    @Test
    fun resolveDestinationFileAvoidsSilentOverwriteWhenDisabled() {
        val dir = tempFolder.newFolder("models_no_clobber")
        val existing = File(dir, "gemma-4-E4B-it.litertlm").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val nonOverwrite = ModelFileImporter.resolveDestinationFile(dir, existing.name, allowOverwrite = false)
        assertEquals("gemma-4-E4B-it_2.litertlm", nonOverwrite.name)

        nonOverwrite.writeBytes(byteArrayOf(4, 5))
        val third = ModelFileImporter.resolveDestinationFile(dir, existing.name, allowOverwrite = false)
        assertEquals("gemma-4-E4B-it_3.litertlm", third.name)

        val overwrite = ModelFileImporter.resolveDestinationFile(dir, existing.name, allowOverwrite = true)
        assertEquals("gemma-4-E4B-it.litertlm", overwrite.name)
    }

    @Test
    fun planBackendOrderPrefersNpuThenGpuThenCpuWhenSupported() {
        assertEquals(
            listOf(LlmManager.BACKEND_NPU, LlmManager.BACKEND_GPU, LlmManager.BACKEND_CPU),
            LlmManager.planBackendOrder(
                supportsNpu = true,
                npuDisabled = false,
                gpuDisabled = false,
            ),
        )
    }

    @Test
    fun planBackendOrderSkipsNpuWhenDisabled() {
        assertEquals(
            listOf(LlmManager.BACKEND_GPU, LlmManager.BACKEND_CPU),
            LlmManager.planBackendOrder(
                supportsNpu = true,
                npuDisabled = true,
                gpuDisabled = false,
            ),
        )
    }

    @Test
    fun chooseMaxNumTokensScalesWithDeviceRam() {
        val gib = 1024L * 1024L * 1024L
        assertEquals(8192, LlmManager.chooseMaxNumTokens(12L * gib))
        assertEquals(4096, LlmManager.chooseMaxNumTokens(8L * gib))
        assertEquals(2048, LlmManager.chooseMaxNumTokens(4L * gib))
        assertEquals(4096, LlmManager.chooseMaxNumTokens(0L))
    }

    @Test
    fun planBackendOrderSkipsGpuWhenDisabled() {
        assertEquals(
            listOf(LlmManager.BACKEND_NPU, LlmManager.BACKEND_CPU),
            LlmManager.planBackendOrder(
                supportsNpu = true,
                npuDisabled = false,
                gpuDisabled = true,
            ),
        )
        assertEquals(
            listOf(LlmManager.BACKEND_CPU),
            LlmManager.planBackendOrder(
                supportsNpu = false,
                npuDisabled = false,
                gpuDisabled = true,
            ),
        )
    }

    @Test
    fun planBackendOrderFallsBackToCpuOnlyWhenBothAcceleratorsDisabled() {
        assertEquals(
            listOf(LlmManager.BACKEND_CPU),
            LlmManager.planBackendOrder(
                supportsNpu = true,
                npuDisabled = true,
                gpuDisabled = true,
            ),
        )
        assertEquals(
            listOf(LlmManager.BACKEND_CPU),
            LlmManager.planBackendOrder(
                supportsNpu = false,
                npuDisabled = true,
                gpuDisabled = true,
            ),
        )
    }

    @Test
    fun planBackendOrderSkipsNpuForNonNpuModels() {
        assertEquals(
            listOf(LlmManager.BACKEND_GPU, LlmManager.BACKEND_CPU),
            LlmManager.planBackendOrder(
                supportsNpu = false,
                npuDisabled = false,
                gpuDisabled = false,
            ),
        )
        assertEquals(
            listOf(LlmManager.BACKEND_GPU, LlmManager.BACKEND_CPU),
            LlmManager.planBackendOrder(
                supportsNpu = false,
                npuDisabled = true,
                gpuDisabled = false,
            ),
        )
    }

    @Test
    fun hasTensorNpuFilenameHintDetectsGoogleTensorModelsOnly() {
        assertTrue(
            LlmManager.hasTensorNpuFilenameHint(
                "/storage/emulated/0/Download/gemma-4-E2B-it_Google_Tensor_G5.litertlm"
            )
        )
        assertTrue(
            LlmManager.hasTensorNpuFilenameHint("gemma-4-e2b-it_google_tensor_g4.litertlm")
        )
        assertFalse(
            LlmManager.hasTensorNpuFilenameHint(
                "/storage/emulated/0/Download/gemma-4-E4B-it.litertlm"
            )
        )
        assertFalse(
            LlmManager.hasTensorNpuFilenameHint(
                "/storage/emulated/0/Download/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm"
            )
        )
    }
}
