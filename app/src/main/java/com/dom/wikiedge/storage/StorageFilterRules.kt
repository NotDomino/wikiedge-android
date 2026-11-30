package com.dom.wikiedge.storage

import java.net.URLDecoder
import java.util.Locale

/**
 * Pure-JVM filtering, path-skipping, deduplication, and formatting rules for
 * [LibraryScanner] and [StorageDiscovery]. Kept Android-free for fast JVM unit tests.
 */
object StorageFilterRules {

    const val KIWIX_RELATIVE_PATH: String = "Android/media/org.kiwix.kiwixmobile/Kiwix"
    const val KIWIX_DEFAULT_PATH: String = "/storage/emulated/0/Android/media/org.kiwix.kiwixmobile/Kiwix"
    const val KIWIX_INITIAL_URI: String =
        "content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix"

    const val DOWNLOAD_RELATIVE_PATH: String = "Download"
    const val DOWNLOAD_WIKIEDGE_RELATIVE_PATH: String = "Download/WikiEdge"

    const val ZIM_EXTENSION: String = ".zim"
    const val MODEL_EXTENSION: String = ".litertlm"
    /** MediaPipe LLM Inference bundles: listed but greyed out — LiteRT-LM's Engine only loads .litertlm. */
    const val UNSUPPORTED_MODEL_EXTENSION: String = ".task"
    const val MAX_SCAN_DEPTH: Int = 6

    /** Per-volume folders scanned first (fully, up to [PRIORITY_ROOT_DEPTH]) for zims and models. */
    val PRIORITY_RELATIVE_ROOTS: List<Pair<String, String>> = listOf(
        "Android/media/org.kiwix.kiwixmobile" to "Kiwix library",
        "Kiwix" to "Kiwix",
        "Download" to "Download",
        "Documents" to "Documents",
        "Models" to "Models",
        "AI" to "AI",
        "zim" to "zim",
    )
    const val PRIORITY_ROOT_DEPTH: Int = 8

    /** Bounded sweep of each volume root after the priority roots. */
    const val SWEEP_MAX_DEPTH: Int = 5
    const val SWEEP_MAX_ENTRIES_PER_DIR: Int = 5000

    /** Total wall-clock budget for one all-files scan (priority roots + sweep). */
    const val SCAN_TIME_BUDGET_MS: Long = 15_000L

    private val IN_PROGRESS_SUFFIXES = listOf(
        ".crdownload",
        ".part",
        ".tmp",
    )

    private val SKIPPED_DIR_NAMES = setOf(
        "lost.dir",
        ".trash",
        ".thumbnails",
    )

    /**
     * Returns true if [fileName] is a regular `.zim` file (ignoring hidden or partial files).
     */
    fun isZimFileName(fileName: String?): Boolean {
        val trimmed = fileName?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith(".")) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (IN_PROGRESS_SUFFIXES.any { lower.endsWith(it) }) {
            return false
        }
        return lower.endsWith(ZIM_EXTENSION) && trimmed.length > ZIM_EXTENSION.length
    }

    /**
     * Returns true if [fileName] is a regular `.litertlm` model file (ignoring hidden or partial files).
     */
    fun isModelFileName(fileName: String?): Boolean {
        val trimmed = fileName?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith(".")) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (IN_PROGRESS_SUFFIXES.any { lower.endsWith(it) }) {
            return false
        }
        return lower.endsWith(MODEL_EXTENSION) && trimmed.length > MODEL_EXTENSION.length
    }

    /**
     * Returns true if [fileName] is an in-progress browser download of a `.litertlm` model
     * (e.g. `*.litertlm.crdownload`, `*.litertlm.part`, `*.litertlm.tmp`).
     */
    fun isInProgressModelFileName(fileName: String?): Boolean {
        val trimmed = fileName?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith(".")) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        val suffix = IN_PROGRESS_SUFFIXES.firstOrNull { lower.endsWith(it) } ?: return false
        return isModelFileName(trimmed.dropLast(suffix.length))
    }

    /**
     * Returns true if [fileName] is an in-progress browser download of a `.zim` archive
     * (e.g. `*.zim.crdownload`, `*.zim.part`, `*.zim.tmp`).
     */
    fun isInProgressZimFileName(fileName: String?): Boolean {
        val trimmed = fileName?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith(".")) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        val suffix = IN_PROGRESS_SUFFIXES.firstOrNull { lower.endsWith(it) } ?: return false
        return isZimFileName(trimmed.dropLast(suffix.length))
    }

    /**
     * Returns true if [fileName] is a MediaPipe `.task` bundle (shown as "not supported by LiteRT-LM").
     */
    fun isUnsupportedModelFileName(fileName: String?): Boolean {
        val trimmed = fileName?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith(".")) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        return lower.endsWith(UNSUPPORTED_MODEL_EXTENSION) && trimmed.length > UNSUPPORTED_MODEL_EXTENSION.length
    }

    /**
     * Returns true if [path] points to or inside a restricted or irrelevant directory
     * (`Android/data`, `Android/obb`, hidden dot-directories, or `LOST.DIR`).
     *
     * Explicitly allows `Android/media/...` (including Kiwix shared storage).
     */
    fun shouldSkipDirectoryPath(path: String): Boolean {
        if (path.isBlank()) return false
        val normalized = normalizePathForMatching(path)
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return false

        for (i in segments.indices) {
            val seg = segments[i]
            val lowerSeg = seg.lowercase(Locale.ROOT)
            if (seg.startsWith(".") || lowerSeg in SKIPPED_DIR_NAMES) {
                return true
            }
            if (lowerSeg == "android" && i + 1 < segments.size) {
                val nextLower = segments[i + 1].lowercase(Locale.ROOT)
                if (nextLower == "data" || nextLower == "obb") {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Determines whether recursive traversal at [currentDepth] should descend into a child
     * directory named [dirName] with full/relative path [fullOrRelativePath].
     */
    fun shouldDescend(
        currentDepth: Int,
        maxDepth: Int = MAX_SCAN_DEPTH,
        dirName: String,
        fullOrRelativePath: String,
    ): Boolean {
        if (currentDepth < 0 || currentDepth >= maxDepth) return false
        val trimmedName = dirName.trim()
        if (trimmedName.isEmpty() || trimmedName.startsWith(".")) return false
        if (trimmedName.lowercase(Locale.ROOT) in SKIPPED_DIR_NAMES) return false
        return !shouldSkipDirectoryPath(fullOrRelativePath)
    }

    /**
     * Deduplicates discovered ZIMs, preferring direct filesystem paths (`ALL_FILES`, `APP_STORAGE`)
     * over SAF URIs when the same path or same `(lowercaseName, sizeBytes)` is encountered.
     */
    fun deduplicateZims(items: List<DiscoveredZim>): List<DiscoveredZim> {
        val byExactKey = LinkedHashMap<String, DiscoveredZim>()
        for (item in items) {
            val key = item.uriOrPath
            val existing = byExactKey[key]
            if (existing == null || originPriority(item.origin) < originPriority(existing.origin)) {
                byExactKey[key] = item
            }
        }

        val byIdentity = LinkedHashMap<String, DiscoveredZim>()
        val result = ArrayList<DiscoveredZim>(byExactKey.size)
        for (item in byExactKey.values) {
            if (item.sizeBytes > 0L) {
                val identity = "${item.name.lowercase(Locale.ROOT)}|${item.sizeBytes}"
                val existing = byIdentity[identity]
                if (existing == null) {
                    byIdentity[identity] = item
                } else if (originPriority(item.origin) < originPriority(existing.origin)) {
                    byIdentity[identity] = item
                }
            } else {
                result.add(item)
            }
        }
        result.addAll(byIdentity.values)
        return result.sortedWith(
            compareBy<DiscoveredZim> { it.sourceLabel.lowercase(Locale.ROOT) }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    /**
     * Deduplicates discovered models, preferring direct filesystem paths (`ALL_FILES`, `APP_STORAGE`)
     * over SAF URIs so LiteRT-LM can load models in-place without copying whenever possible.
     */
    fun deduplicateModels(items: List<DiscoveredModel>): List<DiscoveredModel> {
        val byExactKey = LinkedHashMap<String, DiscoveredModel>()
        for (item in items) {
            val key = item.uriOrPath
            val existing = byExactKey[key]
            if (existing == null || originPriority(item.origin) < originPriority(existing.origin)) {
                byExactKey[key] = item
            }
        }

        val byIdentity = LinkedHashMap<String, DiscoveredModel>()
        val result = ArrayList<DiscoveredModel>(byExactKey.size)
        for (item in byExactKey.values) {
            if (item.sizeBytes > 0L) {
                val identity = "${item.name.lowercase(Locale.ROOT)}|${item.sizeBytes}"
                val existing = byIdentity[identity]
                if (existing == null) {
                    byIdentity[identity] = item
                } else if (originPriority(item.origin) < originPriority(existing.origin)) {
                    byIdentity[identity] = item
                }
            } else {
                result.add(item)
            }
        }
        result.addAll(byIdentity.values)
        return result.sortedWith(
            compareBy<DiscoveredModel> { !it.supported }.thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    /**
     * Extracts a compact, human-readable label from a SAF tree URI string.
     */
    fun extractFolderHintFromTreeUri(treeUriString: String): String {
        val decoded = runCatching {
            URLDecoder.decode(treeUriString, Charsets.UTF_8.name())
        }.getOrDefault(treeUriString)

        val treePart = decoded.substringAfter("/tree/", missingDelimiterValue = decoded)
            .substringBefore("/document/")
        val colonIdx = treePart.indexOf(':')
        if (colonIdx > 0) {
            val volume = treePart.substring(0, colonIdx)
            val relPath = treePart.substring(colonIdx + 1).trim('/')
            val volumeLabel = if (volume.equals("primary", ignoreCase = true)) {
                "Internal"
            } else {
                "External ($volume)"
            }
            return if (relPath.isEmpty()) volumeLabel else "$volumeLabel / $relPath"
        }
        return treePart.substringAfterLast('/').ifBlank { "Selected folder" }
    }

    /**
     * Formats a byte count into a readable string (e.g. "4.21 GB", "512 MB").
     */
    fun formatByteSize(bytes: Long): String {
        if (bytes < 0L) return "Unknown size"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    private fun originPriority(origin: StorageOrigin): Int = when (origin) {
        StorageOrigin.ALL_FILES -> 0
        StorageOrigin.APP_STORAGE -> 1
        StorageOrigin.SAF_TREE -> 2
        StorageOrigin.SAF_DOCUMENT -> 3
    }

    private fun normalizePathForMatching(rawPath: String): String {
        val replaced = rawPath.replace('\\', '/')
        // Handle SAF document IDs like "primary:Android/data/foo" or "1234-5678:Android/obb".
        val afterColon = if (replaced.contains(':') && !replaced.startsWith("/")) {
            replaced.substringAfter(':')
        } else {
            replaced
        }
        return afterColon.trim('/')
    }
}
