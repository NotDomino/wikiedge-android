package com.dom.wikiedge.storage

import java.io.File
import java.util.ArrayDeque

/** What a scanned file is. */
enum class FoundKind { ZIM, MODEL, UNSUPPORTED_MODEL, IN_PROGRESS_MODEL, IN_PROGRESS_ZIM }

/** A file found by [FileSystemScanner]. Only `File.length()`/`lastModified()` are read — never opened. */
data class FoundFile(
    val canonicalPath: String,
    val name: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val kind: FoundKind,
    val folderHint: String,
)

/**
 * Pure-JVM, bounded, breadth-first `*.zim` / `*.litertlm` / `*.task` finder.
 *
 * - Shares one visited set (canonical dir paths) across all [scanRoot] calls, so the broad
 *   volume sweep never re-lists folders the priority roots already covered (and symlink loops end).
 * - Stops when [deadlineNanos] passes ([timedOut] = true) or [isActive] turns false (cancellation).
 * - Skips `Android/data`, `Android/obb`, hidden dirs and `LOST.DIR` via [StorageFilterRules.shouldDescend];
 *   optionally skips directories with more than `maxEntriesPerDir` entries (e.g. photo dumps).
 * - Never opens files: only name / `length()` / `lastModified()`.
 */
class FileSystemScanner(
    private val deadlineNanos: Long,
    private val clock: () -> Long = System::nanoTime,
    private val isActive: () -> Boolean = { true },
) {
    private val visited = HashSet<String>()

    var foldersScanned: Int = 0
        private set

    var timedOut: Boolean = false
        private set

    val stopped: Boolean
        get() = timedOut || !isActive()

    /**
     * Scans [root] up to [maxDepth] levels below it. [rootLabel] prefixes the folder hints.
     * Returns false if the scan stopped early (deadline/cancel).
     */
    fun scanRoot(
        root: File,
        rootLabel: String,
        maxDepth: Int,
        maxEntriesPerDir: Int = Int.MAX_VALUE,
        onFound: (FoundFile) -> Unit,
        onFolder: (Int) -> Unit = {},
    ): Boolean {
        if (safe { root.isDirectory } != true) return true
        if (!visited.add(canonical(root))) return true

        data class Node(val dir: File, val depth: Int, val rel: String)
        val queue = ArrayDeque<Node>()
        queue.add(Node(root, 0, ""))

        while (queue.isNotEmpty()) {
            if (!isActive()) return false
            if (clock() > deadlineNanos) {
                timedOut = true
                return false
            }
            val node = queue.removeFirst()
            val children = safe { node.dir.listFiles() } ?: continue
            foldersScanned++
            onFolder(foldersScanned)
            if (children.size > maxEntriesPerDir) continue

            for (child in children) {
                val name = child.name
                val kind = classify(name)
                if (kind != null) {
                    if (safe { child.isFile } == true) {
                        onFound(
                            FoundFile(
                                canonicalPath = canonical(child),
                                name = name,
                                sizeBytes = safe { child.length() } ?: -1L,
                                lastModified = safe { child.lastModified() } ?: 0L,
                                kind = kind,
                                folderHint = if (node.rel.isEmpty()) rootLabel else "$rootLabel / ${node.rel}",
                            )
                        )
                    }
                    continue
                }
                val childRel = if (node.rel.isEmpty()) name else "${node.rel}/$name"
                if (!StorageFilterRules.shouldDescend(node.depth, maxDepth, name, childRel)) continue
                if (safe { child.isDirectory } != true) continue
                if (visited.add(canonical(child))) {
                    queue.add(Node(child, node.depth + 1, childRel))
                }
            }
        }
        return true
    }

    /** Marks [dir] as already covered (e.g. listed by another scanner). */
    fun markVisited(dir: File) {
        visited.add(canonical(dir))
    }

    companion object {
        fun classify(name: String): FoundKind? = when {
            StorageFilterRules.isZimFileName(name) -> FoundKind.ZIM
            StorageFilterRules.isModelFileName(name) -> FoundKind.MODEL
            StorageFilterRules.isUnsupportedModelFileName(name) -> FoundKind.UNSUPPORTED_MODEL
            StorageFilterRules.isInProgressModelFileName(name) -> FoundKind.IN_PROGRESS_MODEL
            StorageFilterRules.isInProgressZimFileName(name) -> FoundKind.IN_PROGRESS_ZIM
            else -> null
        }

        fun canonical(file: File): String = try {
            file.canonicalPath
        } catch (_: Throwable) {
            file.absolutePath
        }

        private inline fun <T> safe(block: () -> T): T? = try {
            block()
        } catch (_: Throwable) {
            null
        }
    }
}
