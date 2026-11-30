package com.dom.wikiedge.storage

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.dom.wikiedge.llm.ModelFileImporter
import com.dom.wikiedge.zim.deriveSourceLabel
import java.io.File
import java.util.ArrayDeque
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Intermediate scan state streamed to the UI while a scan runs. */
data class ScanUpdate(
    val result: LibraryScanResult,
    val progress: ScanProgress?,
    /** True once app storage, SAF grants and the priority roots (Kiwix, Download, ...) are done. */
    val priorityDone: Boolean,
)

/**
 * Discovers `.zim` archives and models (`.litertlm`; `.task` listed as unsupported). Stages:
 * 1. App-specific storage (`getExternalFilesDir("zim")`, `getExternalFilesDir("models")`).
 * 2. Persisted SAF tree grants (DocumentsContract child queries) and manually picked documents.
 * 3. With All-files access, for EVERY mounted StorageVolume (internal, SD, USB OTG):
 *    `Android/media/org.kiwix.kiwixmobile`, `Kiwix`, `Download`, `Documents`, `zim` (recursively)
 *    (plus the legacy hard-coded Kiwix path).
 * 4. With All-files access, a bounded sweep of each volume root (depth <= 5, skipping Android/data,
 *    Android/obb, hidden dirs and dirs with > 5000 entries).
 * Stages 3+4 share a ~15 s budget. Files are NEVER opened: only name / length / lastModified.
 * Everything runs on Dispatchers.IO and is cancellable.
 */
class LibraryScanner(
    context: Context,
    private val modelFileImporter: ModelFileImporter,
) {
    private val appContext: Context = context.applicationContext

    /** A mounted volume with a readable directory. */
    data class Volume(val dir: File, val label: String, val uuid: String?, val isPrimary: Boolean)

    suspend fun scan(
        grantedTreeUris: Set<String>,
        manualZimUris: Set<String>,
        manualModelUris: Set<String>,
        includeAllFilesAccess: Boolean = hasAllFilesAccess(),
        includeSweep: Boolean = true,
        onUpdate: (ScanUpdate) -> Unit = {},
    ): LibraryScanResult = withContext(Dispatchers.IO) {
        val zims = ArrayList<DiscoveredZim>()
        val models = ArrayList<DiscoveredModel>()
        val activeDownloads = ArrayList<InProgressDownload>()
        val folderStatuses = ArrayList<GrantedFolder>()
        val warnings = ArrayList<String>()

        fun snapshot() = LibraryScanResult(
            zims = StorageFilterRules.deduplicateZims(zims),
            models = StorageFilterRules.deduplicateModels(models),
            grantedFolders = folderStatuses.toList(),
            warnings = warnings.distinct(),
            activeDownloads = activeDownloads
                .distinctBy { it.path }
                .sortedWith(
                    compareBy<InProgressDownload> { !it.isModel }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                ),
        )

        val job = currentCoroutineContext()[Job]
        val budgetNanos = StorageFilterRules.SCAN_TIME_BUDGET_MS * 1_000_000L
        val fs = FileSystemScanner(
            deadlineNanos = System.nanoTime() + budgetNanos,
            isActive = { job?.isActive != false },
        )

        // 1. App-specific directories (always accessible).
        val appZimDir = runCatching { appContext.getExternalFilesDir(ZIM_DIR_NAME) }.getOrNull()
        val appModelDir = runCatching { modelFileImporter.getModelsDir() }.getOrNull()
        for ((dir, label) in listOf(appZimDir to "App storage / zim", appModelDir to "App storage / models")) {
            if (dir == null) continue
            fs.scanRoot(dir, label, maxDepth = 2, onFound = { found ->
                addFound(found, StorageOrigin.APP_STORAGE, zims, models, activeDownloads)
            })
        }

        // 2. Granted SAF folder trees + manually picked documents.
        for (treeUriString in grantedTreeUris.sorted()) {
            currentCoroutineContext().ensureActive()
            val folderHint = StorageFilterRules.extractFolderHintFromTreeUri(treeUriString)
            val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull()
            if (treeUri == null) {
                folderStatuses.add(GrantedFolder(treeUriString, folderHint, accessible = false))
                warnings.add("Invalid saved folder URI: $folderHint")
                continue
            }
            val accessible = scanSafTree(treeUri, folderHint, zims, models, activeDownloads, warnings)
            folderStatuses.add(GrantedFolder(treeUriString, folderHint, accessible = accessible))
        }
        for (uriString in manualZimUris.sorted()) {
            currentCoroutineContext().ensureActive()
            inspectManualDocument(uriString, expectZim = true, zims, models, warnings)
        }
        for (uriString in manualModelUris.sorted()) {
            currentCoroutineContext().ensureActive()
            inspectManualDocument(uriString, expectZim = false, zims, models, warnings)
        }

        if (!includeAllFilesAccess) {
            val result = snapshot()
            onUpdate(ScanUpdate(result, null, priorityDone = true))
            return@withContext result
        }

        // Throttled progress/results streaming for the all-files stages.
        var lastEmit = 0L
        fun emit(phase: String, force: Boolean = false, priorityDone: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - lastEmit < PROGRESS_INTERVAL_MS) return
            lastEmit = now
            onUpdate(ScanUpdate(snapshot(), ScanProgress(phase, fs.foldersScanned), priorityDone))
        }
        val onFound: (FoundFile) -> Unit = { found ->
            addFound(found, StorageOrigin.ALL_FILES, zims, models, activeDownloads)
        }

        // 3. Priority roots on every mounted volume.
        val volumes = mountedVolumes()
        val priorityPhase = "Kiwix, Download & Documents folders"
        emit(priorityPhase, force = true)
        val priorityRoots = ArrayList<Pair<File, String>>()
        priorityRoots.add(File(StorageFilterRules.KIWIX_DEFAULT_PATH) to "Kiwix library")
        for (vol in volumes) {
            for ((rel, label) in StorageFilterRules.PRIORITY_RELATIVE_ROOTS) {
                val name = if (vol.isPrimary) label else "${vol.label} / $label"
                priorityRoots.add(File(vol.dir, rel) to name)
            }
        }
        // Download/WikiEdge is inside Download/** already.
        for ((root, label) in priorityRoots) {
            if (fs.stopped) break
            fs.scanRoot(
                root = root,
                rootLabel = label,
                maxDepth = StorageFilterRules.PRIORITY_ROOT_DEPTH,
                onFound = onFound,
                onFolder = { emit(priorityPhase) },
            )
        }
        currentCoroutineContext().ensureActive()
        emit(priorityPhase, force = true, priorityDone = true)

        // 4. Bounded sweep of each volume root.
        if (includeSweep) {
            val sweepPhase = "Sweeping storage"
            for (vol in volumes) {
                if (fs.stopped) break
                fs.scanRoot(
                    root = vol.dir,
                    rootLabel = vol.label,
                    maxDepth = StorageFilterRules.SWEEP_MAX_DEPTH,
                    maxEntriesPerDir = StorageFilterRules.SWEEP_MAX_ENTRIES_PER_DIR,
                    onFound = onFound,
                    onFolder = { emit(sweepPhase, priorityDone = true) },
                )
            }
        }
        currentCoroutineContext().ensureActive()
        if (fs.timedOut) {
            warnings.add(
                "Storage sweep stopped after ${StorageFilterRules.SCAN_TIME_BUDGET_MS / 1000} s " +
                    "(${fs.foldersScanned} folders). Kiwix, Download and Documents were scanned first; " +
                    "use \"Choose folder manually\" for files elsewhere."
            )
        }
        val result = snapshot()
        onUpdate(ScanUpdate(result, null, priorityDone = true))
        result
    }

    fun hasAllFilesAccess(): Boolean = runCatching {
        Environment.isExternalStorageManager()
    }.getOrDefault(false)

    /** Mounted (read-write or read-only) storage volumes with a readable directory. */
    fun mountedVolumes(): List<Volume> {
        val storageManager = appContext.getSystemService(StorageManager::class.java) ?: return emptyList()
        val volumes = runCatching { storageManager.storageVolumes }.getOrNull().orEmpty()
        return volumes.mapNotNull { volume ->
            val state = volume.state
            if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) {
                return@mapNotNull null
            }
            val dir = runCatching { volume.directory }.getOrNull() ?: return@mapNotNull null
            val label = runCatching { volume.getDescription(appContext) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: if (volume.isPrimary) "Internal storage" else "External volume"
            Volume(dir, label, volume.uuid, volume.isPrimary)
        }
    }

    /**
     * With All-files access, maps an ExternalStorageProvider SAF Uri (document, tree-document or tree)
     * to a readable real path inside a mounted storage volume, so libkiwix / LiteRT-LM can open it in
     * place. Null otherwise.
     */
    fun resolveSafUriToPath(uriString: String): String? {
        if (!hasAllFilesAccess()) return null
        val primary = runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrDefault("/storage/emulated/0")
        val volumes = mountedVolumes()
        val roots = volumes.map {
            SafPathResolver.VolumeRoot(uuid = if (it.isPrimary) null else it.uuid, path = it.dir.absolutePath, isPrimary = it.isPrimary)
        }
        val path = SafPathResolver.resolveUri(uriString, primary, roots) ?: return null
        return validateExternalDirectPath(path, volumes)
    }

    /**
     * Canonicalizes [rawPath] and verifies it is a readable regular file located on a mounted
     * external storage volume (or app-specific external files dir) and never inside app-private
     * internal data storage (`/data/user/...`) or pseudo-filesystems (`/proc`, `/sys`, `/dev`).
     */
    fun validateExternalDirectPath(
        rawPath: String,
        cachedVolumes: List<Volume>? = null,
    ): String? {
        if (rawPath.isBlank()) return null
        val file = File(rawPath)
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return null
        val volumes = cachedVolumes ?: mountedVolumes()
        val allowedRoots = buildList {
            for (v in volumes) {
                runCatching { v.dir.canonicalPath }.getOrNull()?.let { add(it) }
                add(v.dir.absolutePath)
            }
            runCatching { Environment.getExternalStorageDirectory().canonicalPath }.getOrNull()?.let { add(it) }
            runCatching { appContext.getExternalFilesDir(null)?.canonicalPath }.getOrNull()?.let { add(it) }
        }
        val forbiddenRoots = buildList {
            add("/proc")
            add("/sys")
            add("/dev")
            runCatching { appContext.dataDir.canonicalPath }.getOrNull()?.let { add(it) }
            runCatching { appContext.filesDir.canonicalPath }.getOrNull()?.let { add(it) }
            runCatching { appContext.cacheDir.canonicalPath }.getOrNull()?.let { add(it) }
        }
        if (!SafPathResolver.isPathWithinRoots(canonical, allowedRoots, forbiddenRoots)) {
            return null
        }
        return if (runCatching { file.isFile && file.canRead() }.getOrDefault(false)) canonical else null
    }

    private fun addFound(
        found: FoundFile,
        origin: StorageOrigin,
        zims: MutableList<DiscoveredZim>,
        models: MutableList<DiscoveredModel>,
        activeDownloads: MutableList<InProgressDownload>,
    ) {
        when (found.kind) {
            FoundKind.ZIM -> zims.add(
                DiscoveredZim(
                    id = found.canonicalPath,
                    name = found.name,
                    sizeBytes = found.sizeBytes,
                    uriOrPath = found.canonicalPath,
                    isFilePath = true,
                    origin = origin,
                    sourceLabel = deriveSourceLabel(null, null, found.name),
                    folderHint = found.folderHint,
                    lastModified = found.lastModified,
                )
            )
            FoundKind.MODEL, FoundKind.UNSUPPORTED_MODEL -> models.add(
                DiscoveredModel(
                    id = found.canonicalPath,
                    name = found.name,
                    sizeBytes = found.sizeBytes,
                    uriOrPath = found.canonicalPath,
                    isFilePath = true,
                    origin = origin,
                    folderHint = found.folderHint,
                    lastModified = found.lastModified,
                    supported = found.kind == FoundKind.MODEL,
                )
            )
            FoundKind.IN_PROGRESS_MODEL, FoundKind.IN_PROGRESS_ZIM -> activeDownloads.add(
                InProgressDownload(
                    path = found.canonicalPath,
                    name = found.name,
                    sizeBytes = found.sizeBytes,
                    isModel = found.kind == FoundKind.IN_PROGRESS_MODEL,
                    folderHint = found.folderHint,
                )
            )
        }
    }

    private suspend fun scanSafTree(
        treeUri: Uri,
        folderHint: String,
        zims: MutableList<DiscoveredZim>,
        models: MutableList<DiscoveredModel>,
        activeDownloads: MutableList<InProgressDownload>,
        warnings: MutableList<String>,
    ): Boolean {
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (se: SecurityException) {
            warnings.add("Permission revoked for folder: $folderHint")
            return false
        } catch (t: Throwable) {
            warnings.add("Could not open folder '$folderHint': ${t.message ?: t.javaClass.simpleName}")
            return false
        }

        data class TreeNode(val docId: String, val depth: Int, val relPath: String)

        val visitedDocIds = HashSet<String>()
        val queue = ArrayDeque<TreeNode>()
        visitedDocIds.add(rootDocId)
        queue.add(TreeNode(rootDocId, 0, ""))

        var rootAccessible = false
        var queriedRoot = false

        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val node = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, node.docId)

            val querySucceeded = try {
                appContext.contentResolver.query(
                    childrenUri,
                    SAF_PROJECTION,
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (!queriedRoot) {
                        queriedRoot = true
                        rootAccessible = true
                    }
                    val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                    while (cursor.moveToNext()) {
                        val childDocId = if (idCol >= 0) cursor.getString(idCol) else null
                        val displayName = if (nameCol >= 0) cursor.getString(nameCol) else null
                        val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                        val sizeBytes = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                            cursor.getLong(sizeCol)
                        } else {
                            -1L
                        }

                        if (childDocId.isNullOrBlank() || displayName.isNullOrBlank()) continue

                        val childRelPath = if (node.relPath.isEmpty()) {
                            displayName
                        } else {
                            "${node.relPath}/$displayName"
                        }

                        if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (StorageFilterRules.shouldDescend(
                                    currentDepth = node.depth,
                                    maxDepth = StorageFilterRules.MAX_SCAN_DEPTH,
                                    dirName = displayName,
                                    fullOrRelativePath = childRelPath,
                                ) && visitedDocIds.add(childDocId)
                            ) {
                                queue.add(TreeNode(childDocId, node.depth + 1, childRelPath))
                            }
                        } else {
                            val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                            val uriStr = fileUri.toString()
                            val itemFolderHint = if (node.relPath.isEmpty()) {
                                folderHint
                            } else {
                                "$folderHint / ${node.relPath}"
                            }
                            when {
                                StorageFilterRules.isZimFileName(displayName) -> {
                                    zims.add(
                                        DiscoveredZim(
                                            id = uriStr,
                                            name = displayName,
                                            sizeBytes = sizeBytes,
                                            uriOrPath = uriStr,
                                            isFilePath = false,
                                            origin = StorageOrigin.SAF_TREE,
                                            sourceLabel = deriveSourceLabel(null, null, displayName),
                                            folderHint = itemFolderHint,
                                        )
                                    )
                                }
                                StorageFilterRules.isModelFileName(displayName) ||
                                    StorageFilterRules.isUnsupportedModelFileName(displayName) -> {
                                    models.add(
                                        DiscoveredModel(
                                            id = uriStr,
                                            name = displayName,
                                            sizeBytes = sizeBytes,
                                            uriOrPath = uriStr,
                                            isFilePath = false,
                                            origin = StorageOrigin.SAF_TREE,
                                            folderHint = itemFolderHint,
                                            supported = StorageFilterRules.isModelFileName(displayName),
                                        )
                                    )
                                }
                                StorageFilterRules.isInProgressModelFileName(displayName) ||
                                    StorageFilterRules.isInProgressZimFileName(displayName) -> {
                                    activeDownloads.add(
                                        InProgressDownload(
                                            path = uriStr,
                                            name = displayName,
                                            sizeBytes = sizeBytes,
                                            isModel = StorageFilterRules.isInProgressModelFileName(displayName),
                                            folderHint = itemFolderHint,
                                        )
                                    )
                                }
                            }
                        }
                    }
                    true
                } ?: false
            } catch (se: SecurityException) {
                if (!queriedRoot) {
                    warnings.add("Permission revoked for folder: $folderHint")
                }
                false
            } catch (t: Throwable) {
                if (!queriedRoot) {
                    warnings.add("Failed scanning '$folderHint': ${t.message ?: t.javaClass.simpleName}")
                }
                false
            }

            if (!queriedRoot) {
                queriedRoot = true
                rootAccessible = querySucceeded
            }
        }

        return rootAccessible
    }

    private fun inspectManualDocument(
        uriString: String,
        expectZim: Boolean,
        zims: MutableList<DiscoveredZim>,
        models: MutableList<DiscoveredModel>,
        warnings: MutableList<String>,
    ) {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return
        try {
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
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
            val resolvedName = displayName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: return

            if (expectZim) {
                zims.add(
                    DiscoveredZim(
                        id = uriString,
                        name = resolvedName,
                        sizeBytes = sizeBytes,
                        uriOrPath = uriString,
                        isFilePath = false,
                        origin = StorageOrigin.SAF_DOCUMENT,
                        sourceLabel = deriveSourceLabel(null, null, resolvedName),
                        folderHint = "Picked file",
                    )
                )
            } else {
                models.add(
                    DiscoveredModel(
                        id = uriString,
                        name = resolvedName,
                        sizeBytes = sizeBytes,
                        uriOrPath = uriString,
                        isFilePath = false,
                        origin = StorageOrigin.SAF_DOCUMENT,
                        folderHint = "Picked file",
                        supported = !StorageFilterRules.isUnsupportedModelFileName(resolvedName),
                    )
                )
            }
        } catch (se: SecurityException) {
            warnings.add("Saved file permission was revoked: ${uri.lastPathSegment ?: uriString}")
        } catch (t: Throwable) {
            warnings.add("Could not access saved file: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    companion object {
        const val ZIM_DIR_NAME: String = "zim"
        private const val PROGRESS_INTERVAL_MS: Long = 250L

        private val SAF_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
    }
}
