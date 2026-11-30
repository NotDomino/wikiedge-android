package com.dom.wikiedge.storage

/**
 * How a model or ZIM file was discovered on device storage.
 */
enum class StorageOrigin(val badge: String) {
    ALL_FILES("Direct"),
    APP_STORAGE("App storage"),
    SAF_TREE("Folder"),
    SAF_DOCUMENT("Picked"),
}

/**
 * A discovered `.zim` archive before or after being opened by [com.dom.wikiedge.zim.ZimRepository].
 */
data class DiscoveredZim(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val uriOrPath: String,
    val isFilePath: Boolean,
    val origin: StorageOrigin,
    val sourceLabel: String,
    val folderHint: String,
    val lastModified: Long = 0L,
)

/**
 * A discovered `.litertlm` model file.
 */
data class DiscoveredModel(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val uriOrPath: String,
    val isFilePath: Boolean,
    val origin: StorageOrigin,
    val folderHint: String,
    val lastModified: Long = 0L,
    /** False for `.task` (MediaPipe) bundles, which LiteRT-LM's Engine cannot load. */
    val supported: Boolean = true,
)

/**
 * Progress of a running library scan. [phase] is human readable ("Kiwix & Download folders",
 * "Sweeping storage"); [foldersScanned] counts directories listed so far.
 */
data class ScanProgress(
    val phase: String,
    val foldersScanned: Int,
)

/**
 * A persisted SAF directory tree grant.
 */
data class GrantedFolder(
    val uri: String,
    val displayName: String,
    val accessible: Boolean,
)

/**
 * A partially downloaded `.litertlm` or `.zim` file (`.crdownload`, `.part`, `.tmp`)
 * detected while a browser download is in progress.
 */
data class InProgressDownload(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val isModel: Boolean,
    val folderHint: String,
)

/**
 * Aggregated result from scanning persisted SAF trees, manual document URIs,
 * app-specific directories, and (when enabled) all-files-access storage paths.
 */
data class LibraryScanResult(
    val zims: List<DiscoveredZim> = emptyList(),
    val models: List<DiscoveredModel> = emptyList(),
    val grantedFolders: List<GrantedFolder> = emptyList(),
    val warnings: List<String> = emptyList(),
    val activeDownloads: List<InProgressDownload> = emptyList(),
)
