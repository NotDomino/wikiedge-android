package com.dom.wikiedge.zim

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.dom.wikiedge.llm.ImportProgress
import com.dom.wikiedge.storage.LibraryScanner
import com.dom.wikiedge.storage.StorageFilterRules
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
 * Copies user-selected SAF `.zim` URIs (`content://...`) into app-specific external storage
 * (`getExternalFilesDir("zim")/<name>`) so `libkiwix` / `libzim` can open them by direct
 * filesystem path even when the user chooses not to grant Android "All files access".
 *
 * Mirrors [com.dom.wikiedge.llm.ModelFileImporter]'s safety invariants:
 * - 256 KB buffered streaming copy on [Dispatchers.IO].
 * - Pre-flight and periodic free-space checks.
 * - Cooperative coroutine cancellation with `.part` cleanup.
 * - Skips re-copying if a file with the exact same byte size already exists.
 */
class ZimFileImporter(
    context: Context,
) {
    private val appContext: Context = context.applicationContext

    fun getZimsDir(): File {
        val dir = appContext.getExternalFilesDir(LibraryScanner.ZIM_DIR_NAME)
            ?: File(appContext.filesDir, LibraryScanner.ZIM_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun importZim(
        uri: Uri,
        displayNameOverride: String? = null,
        allowOverwrite: Boolean = false,
    ): Flow<ImportProgress> = flow {
        val metadata = try {
            queryMetadata(uri, displayNameOverride)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            emit(ImportProgress.Failed("Permission denied reading selected ZIM file.", se))
            return@flow
        } catch (t: Throwable) {
            emit(ImportProgress.Failed("Failed to inspect selected ZIM file: ${t.message ?: t.javaClass.simpleName}", t))
            return@flow
        }

        if (metadata.sizeBytes > MAX_IMPORT_BYTES) {
            emit(
                ImportProgress.Failed(
                    "Archive exceeds maximum supported copy size (${StorageFilterRules.formatByteSize(MAX_IMPORT_BYTES)}). " +
                        "Grant All-files access to open huge archives in place without copying.",
                ),
            )
            return@flow
        }

        val safeName = sanitizeZimFileName(metadata.displayName)
        val zimsDir = getZimsDir()
        val initialDest = File(zimsDir, safeName)

        if (shouldSkipExisting(initialDest, metadata.sizeBytes)) {
            emit(ImportProgress.Completed(file = initialDest, skipped = true))
            return@flow
        }

        val destFile = resolveDestinationFile(
            zimsDir = zimsDir,
            safeName = safeName,
            allowOverwrite = allowOverwrite,
        )
        val effectiveName = destFile.name
        val tempFile = File(zimsDir, "$effectiveName$PART_SUFFIX")
        runCatching { if (tempFile.exists()) tempFile.delete() }

        val initialFree = runCatching { zimsDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
        val requiredFree = if (metadata.sizeBytes > 0L) {
            metadata.sizeBytes + COPY_FREE_SPACE_MARGIN_BYTES
        } else {
            COPY_FREE_SPACE_MARGIN_BYTES
        }
        if (initialFree < requiredFree) {
            emit(
                ImportProgress.Failed(
                    "Not enough free space to copy '$effectiveName' into WikiEdge storage: " +
                        (if (metadata.sizeBytes > 0L) {
                            "needs ${StorageFilterRules.formatByteSize(metadata.sizeBytes)} (+ margin), "
                        } else {
                            "less than ${StorageFilterRules.formatByteSize(COPY_FREE_SPACE_MARGIN_BYTES)} free, "
                        }) +
                        "only ${StorageFilterRules.formatByteSize(initialFree)} free. " +
                        "Grant All-files access instead to open it in place without copying.",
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
                emit(ImportProgress.Failed("Unable to open input stream for selected ZIM file."))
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
                        usableSpaceProvider = { runCatching { zimsDir.usableSpace }.getOrDefault(Long.MAX_VALUE) },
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
                throw IOException("Could not replace existing ZIM file: ${destFile.name}")
            }
            if (!tempFile.renameTo(destFile)) {
                throw IOException("Could not finalize imported ZIM file: ${destFile.name}")
            }
            succeeded = true
            emit(ImportProgress.Completed(file = destFile, skipped = false))
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            emit(ImportProgress.Failed("Permission error while copying ZIM file.", se))
        } catch (oom: OutOfMemoryError) {
            emit(ImportProgress.Failed("Out of memory while copying ZIM file.", oom))
        } catch (io: IOException) {
            emit(ImportProgress.Failed("I/O error while copying ZIM file: ${io.message ?: "unknown"}", io))
        } catch (t: Throwable) {
            emit(ImportProgress.Failed("Failed to import ZIM file: ${t.message ?: t.javaClass.simpleName}", t))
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

    private fun queryMetadata(uri: Uri, displayNameOverride: String?): UriMetadata {
        var displayName: String? = displayNameOverride?.takeIf { it.isNotBlank() }
        var sizeBytes = -1L

        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    if (displayName == null) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                            displayName = cursor.getString(nameIndex)
                        }
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        sizeBytes = cursor.getLong(sizeIndex)
                    }
                }
            }
        }

        if (displayName.isNullOrBlank()) {
            displayName = uri.lastPathSegment?.substringAfterLast('/')
        }
        return UriMetadata(displayName = displayName, sizeBytes = sizeBytes)
    }

    companion object {
        const val DEFAULT_ZIM_FILENAME = "archive.zim"
        const val PART_SUFFIX = ".part"
        const val COPY_FREE_SPACE_MARGIN_BYTES = 256L * 1024 * 1024
        const val COPY_BUFFER_BYTES = 256 * 1024
        const val PROGRESS_EMIT_INTERVAL_BYTES = 4L * 1024L * 1024L
        const val FREE_SPACE_CHECK_INTERVAL_BYTES = 16L * 1024L * 1024L
        const val MAX_IMPORT_BYTES = 64L * 1024L * 1024L * 1024L // 64 GB ceiling
        const val REPORTED_SIZE_TOLERANCE_BYTES = 1L * 1024L * 1024L

        internal fun sanitizeZimFileName(rawName: String?): String {
            val trimmed = rawName?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT_ZIM_FILENAME
            val base = trimmed
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .trim()
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('.', '_')
            if (base.isBlank()) return DEFAULT_ZIM_FILENAME
            return if (base.endsWith(StorageFilterRules.ZIM_EXTENSION, ignoreCase = true)) {
                base
            } else {
                "$base${StorageFilterRules.ZIM_EXTENSION}"
            }
        }

        internal fun resolveDestinationFile(
            zimsDir: File,
            safeName: String,
            allowOverwrite: Boolean,
        ): File {
            val candidate = File(zimsDir, safeName)
            if (allowOverwrite || !candidate.exists()) return candidate
            val dotIdx = safeName.lastIndexOf('.')
            val (stem, ext) = if (dotIdx > 0) {
                safeName.substring(0, dotIdx) to safeName.substring(dotIdx)
            } else {
                safeName to StorageFilterRules.ZIM_EXTENSION
            }
            for (suffix in 2..999) {
                val alt = File(zimsDir, "${stem}_$suffix$ext")
                if (!alt.exists()) return alt
            }
            return File(zimsDir, "${stem}_${System.currentTimeMillis()}$ext")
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
                        "Import aborted: stream exceeded maximum allowed size (${StorageFilterRules.formatByteSize(maxBytes)}).",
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
                            "Import aborted: device storage running low (${StorageFilterRules.formatByteSize(freeBytes)} free).",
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
