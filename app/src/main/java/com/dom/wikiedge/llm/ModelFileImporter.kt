package com.dom.wikiedge.llm

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Progress states emitted by [ModelFileImporter.importModel].
 */
sealed interface ImportProgress {
    data class Copying(
        val fileName: String,
        val bytesCopied: Long,
        val totalBytes: Long, // -1L when SAF does not report size
    ) : ImportProgress {
        val fraction: Float?
            get() = if (totalBytes > 0L) {
                (bytesCopied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
    }

    data class Completed(
        val file: File,
        val skipped: Boolean,
    ) : ImportProgress

    data class Failed(
        val message: String,
        val cause: Throwable? = null,
    ) : ImportProgress
}

/**
 * Copies user-selected SAF model URIs (`content://...`) into app-specific storage
 * (`getExternalFilesDir("models")/<name>`) so LiteRT-LM can open them by real filesystem path.
 *
 * Features:
 * - Large-file buffered streaming copy (256 KB buffer).
 * - Cooperative coroutine cancellation with cleanup of partial `.part` files.
 * - Skips copying if a destination file with the exact same byte size already exists.
 */
class ModelFileImporter(
    context: Context,
) {
    private val appContext: Context = context.applicationContext

    /**
     * Returns (and ensures creation of) the app-specific directory where imported models live.
     */
    fun getModelsDir(): File {
        val dir = appContext.getExternalFilesDir(MODELS_DIR_NAME)
            ?: File(appContext.filesDir, MODELS_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * Returns already-imported model files in [getModelsDir], ignoring incomplete `.part` files.
     */
    fun listImportedModels(): List<File> {
        val dir = getModelsDir()
        return dir.listFiles()
            ?.filter { it.isFile && it.canRead() && !it.name.endsWith(PART_SUFFIX) }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }

    /**
     * Checks whether a model with [rawDisplayName] already exists in [getModelsDir].
     */
    fun hasExistingModelWithName(rawDisplayName: String?): Boolean {
        val safeName = sanitizeFileName(rawDisplayName)
        val file = File(getModelsDir(), safeName)
        return file.exists() && file.isFile
    }

    /**
     * Imports a SAF [Uri] into `getExternalFilesDir("models")/<displayName>`, emitting
     * [ImportProgress] updates on [Dispatchers.IO].
     *
     * When [allowOverwrite] is false and a differently sized file with the same sanitized name
     * already exists, writes to a disambiguated filename (`name_2.litertlm`, ...) instead of
     * clobbering the existing model.
     */
    fun importModel(
        uri: Uri,
        allowOverwrite: Boolean = false,
    ): Flow<ImportProgress> = flow {
        val metadata = try {
            queryMetadata(uri)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            emit(ImportProgress.Failed("Permission denied reading selected model file.", se))
            return@flow
        } catch (t: Throwable) {
            emit(ImportProgress.Failed("Failed to inspect selected model file: ${t.message ?: t.javaClass.simpleName}", t))
            return@flow
        }

        if (metadata.sizeBytes > MAX_IMPORT_BYTES) {
            emit(
                ImportProgress.Failed(
                    "Model file exceeds maximum supported import size (${com.dom.wikiedge.storage.StorageFilterRules.formatByteSize(MAX_IMPORT_BYTES)}).",
                ),
            )
            return@flow
        }

        val safeName = sanitizeFileName(metadata.displayName)
        val modelsDir = getModelsDir()
        val initialDest = File(modelsDir, safeName)

        if (shouldSkipExisting(initialDest, metadata.sizeBytes)) {
            emit(ImportProgress.Completed(file = initialDest, skipped = true))
            return@flow
        }

        val destFile = resolveDestinationFile(
            modelsDir = modelsDir,
            safeName = safeName,
            allowOverwrite = allowOverwrite,
        )
        val effectiveName = destFile.name
        val tempFile = File(modelsDir, "$effectiveName$PART_SUFFIX")
        // Remove a stale partial copy from an earlier interrupted import before measuring space.
        runCatching { if (tempFile.exists()) tempFile.delete() }

        val initialFree = runCatching { modelsDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
        val requiredFree = if (metadata.sizeBytes > 0L) {
            metadata.sizeBytes + COPY_FREE_SPACE_MARGIN_BYTES
        } else {
            COPY_FREE_SPACE_MARGIN_BYTES
        }
        if (initialFree < requiredFree) {
            emit(
                ImportProgress.Failed(
                    "Not enough free space to copy the model into app storage: " +
                        (if (metadata.sizeBytes > 0L) {
                            "needs ${com.dom.wikiedge.storage.StorageFilterRules.formatByteSize(metadata.sizeBytes)} (+ margin), "
                        } else {
                            "less than ${com.dom.wikiedge.storage.StorageFilterRules.formatByteSize(COPY_FREE_SPACE_MARGIN_BYTES)} free, "
                        }) +
                        "only ${com.dom.wikiedge.storage.StorageFilterRules.formatByteSize(initialFree)} free. " +
                        "Free up space, or grant All-files access so the model loads in place without copying.",
                ),
            )
            return@flow
        }

        val effectiveMaxBytes = if (metadata.sizeBytes > 0L) {
            minOf(MAX_IMPORT_BYTES, metadata.sizeBytes + REPORTED_SIZE_TOLERANCE_BYTES)
        } else {
            MAX_IMPORT_BYTES
        }

        var succeeded = false
        try {
            val inputStream = appContext.contentResolver.openInputStream(uri)
            if (inputStream == null) {
                emit(ImportProgress.Failed("Unable to open input stream for selected model file."))
                return@flow
            }

            inputStream.use { input ->
                emit(
                    ImportProgress.Copying(
                        fileName = effectiveName,
                        bytesCopied = 0L,
                        totalBytes = metadata.sizeBytes,
                    ),
                )

                FileOutputStream(tempFile).use { output ->
                    copyStreamCancellable(
                        input = input,
                        output = output,
                        bufferSize = COPY_BUFFER_BYTES,
                        progressIntervalBytes = PROGRESS_EMIT_INTERVAL_BYTES,
                        maxBytes = effectiveMaxBytes,
                        freeSpaceCheckIntervalBytes = FREE_SPACE_CHECK_INTERVAL_BYTES,
                        minFreeSpaceBytes = COPY_FREE_SPACE_MARGIN_BYTES,
                        usableSpaceProvider = { runCatching { modelsDir.usableSpace }.getOrDefault(Long.MAX_VALUE) },
                    ) { copied ->
                        emit(
                            ImportProgress.Copying(
                                fileName = effectiveName,
                                bytesCopied = copied,
                                totalBytes = metadata.sizeBytes,
                            ),
                        )
                    }
                    output.fd.sync()
                }
            }

            if (destFile.exists() && !destFile.delete()) {
                throw IOException("Could not replace existing model file: ${destFile.name}")
            }
            if (!tempFile.renameTo(destFile)) {
                throw IOException("Could not finalize imported model file: ${destFile.name}")
            }
            succeeded = true
            emit(ImportProgress.Completed(file = destFile, skipped = false))
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            emit(ImportProgress.Failed("Permission error while copying model file.", se))
        } catch (oom: OutOfMemoryError) {
            emit(ImportProgress.Failed("Out of memory while copying model file.", oom))
        } catch (io: IOException) {
            emit(ImportProgress.Failed("I/O error while copying model file: ${io.message ?: "unknown"}", io))
        } catch (t: Throwable) {
            emit(ImportProgress.Failed("Failed to import model file: ${t.message ?: t.javaClass.simpleName}", t))
        } finally {
            if (!succeeded && tempFile.exists()) {
                tempFile.delete()
            }
        }
    }.flowOn(Dispatchers.IO)

    private data class UriMetadata(
        val displayName: String?,
        val sizeBytes: Long,
    )

    private fun queryMetadata(uri: Uri): UriMetadata {
        var displayName: String? = null
        var sizeBytes = -1L

        appContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    displayName = cursor.getString(nameIndex)
                }
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    sizeBytes = cursor.getLong(sizeIndex)
                }
            }
        }

        if (displayName.isNullOrBlank()) {
            displayName = uri.lastPathSegment?.substringAfterLast('/')
        }
        return UriMetadata(displayName = displayName, sizeBytes = sizeBytes)
    }

    companion object {
        const val MODELS_DIR_NAME = "models"
        const val DEFAULT_MODEL_FILENAME = "model.litertlm"
        const val PART_SUFFIX = ".part"
        const val COPY_FREE_SPACE_MARGIN_BYTES = 256L * 1024 * 1024
        const val COPY_BUFFER_BYTES = 256 * 1024 // 256 KB
        const val PROGRESS_EMIT_INTERVAL_BYTES = 4L * 1024L * 1024L // 4 MB
        const val FREE_SPACE_CHECK_INTERVAL_BYTES = 16L * 1024L * 1024L // 16 MB
        const val MAX_IMPORT_BYTES = 16L * 1024L * 1024L * 1024L // 16 GB hard safety ceiling
        const val REPORTED_SIZE_TOLERANCE_BYTES = 1L * 1024L * 1024L // 1 MB tolerance above reported SIZE

        internal fun sanitizeFileName(rawName: String?): String {
            val trimmed = rawName?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT_MODEL_FILENAME
            val base = trimmed
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .trim()
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('.', '_')
            return base.ifBlank { DEFAULT_MODEL_FILENAME }
        }

        internal fun resolveDestinationFile(
            modelsDir: File,
            safeName: String,
            allowOverwrite: Boolean,
        ): File {
            val candidate = File(modelsDir, safeName)
            if (allowOverwrite || !candidate.exists()) return candidate
            val dotIdx = safeName.lastIndexOf('.')
            val (stem, ext) = if (dotIdx > 0) {
                safeName.substring(0, dotIdx) to safeName.substring(dotIdx)
            } else {
                safeName to ""
            }
            for (suffix in 2..999) {
                val alt = File(modelsDir, "${stem}_$suffix$ext")
                if (!alt.exists()) return alt
            }
            return File(modelsDir, "${stem}_${System.currentTimeMillis()}$ext")
        }

        internal fun shouldSkipExisting(destFile: File, expectedSizeBytes: Long): Boolean {
            return expectedSizeBytes > 0L &&
                destFile.exists() &&
                destFile.isFile &&
                destFile.length() == expectedSizeBytes
        }

        internal suspend fun copyStreamCancellable(
            input: InputStream,
            output: OutputStream,
            bufferSize: Int = COPY_BUFFER_BYTES,
            progressIntervalBytes: Long = PROGRESS_EMIT_INTERVAL_BYTES,
            maxBytes: Long = MAX_IMPORT_BYTES,
            freeSpaceCheckIntervalBytes: Long = FREE_SPACE_CHECK_INTERVAL_BYTES,
            minFreeSpaceBytes: Long = COPY_FREE_SPACE_MARGIN_BYTES,
            usableSpaceProvider: (() -> Long)? = null,
            onProgress: suspend (bytesCopied: Long) -> Unit,
        ): Long {
            val buffer = ByteArray(bufferSize)
            var totalCopied = 0L
            var lastReported = 0L
            var lastFreeSpaceCheck = 0L

            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue

                val nextTotal = totalCopied + read
                if (maxBytes > 0L && nextTotal > maxBytes) {
                    throw IOException(
                        "Import aborted: stream exceeded maximum allowed size (${com.dom.wikiedge.storage.StorageFilterRules.formatByteSize(maxBytes)}).",
                    )
                }

                output.write(buffer, 0, read)
                totalCopied = nextTotal

                if (usableSpaceProvider != null &&
                    freeSpaceCheckIntervalBytes > 0L &&
                    totalCopied - lastFreeSpaceCheck >= freeSpaceCheckIntervalBytes
                ) {
                    lastFreeSpaceCheck = totalCopied
                    val freeBytes = usableSpaceProvider()
                    if (freeBytes < minFreeSpaceBytes) {
                        throw IOException(
                            "Import aborted: device storage running low (${com.dom.wikiedge.storage.StorageFilterRules.formatByteSize(freeBytes)} free).",
                        )
                    }
                }

                if (totalCopied - lastReported >= progressIntervalBytes) {
                    lastReported = totalCopied
                    onProgress(totalCopied)
                }
            }
            output.flush()
            if (totalCopied != lastReported) {
                onProgress(totalCopied)
            }
            return totalCopied
        }
    }
}
