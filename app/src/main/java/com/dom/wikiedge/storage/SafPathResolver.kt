package com.dom.wikiedge.storage

import java.io.ByteArrayOutputStream

/**
 * Pure-JVM mapping of an ExternalStorageProvider SAF Uri / document id to the real file path.
 *
 * Why: libkiwix's `Archive(FileDescriptor)` makes libzim re-open "/dev/fd/<n>", which resolves to the
 * real /storage/... path and fails with EACCES unless the app has All-files access. With All-files
 * access we can skip the descriptor entirely and open the real path.
 *
 * Document ids look like `primary:Android/media/org.kiwix.kiwixmobile/Kiwix/x.zim` (internal storage),
 * `1A2B-3C4D:Kiwix/x.zim` (SD card / USB volume by filesystem UUID), `home:x.zim` (Documents) or
 * `raw:/storage/emulated/0/Download/x.zim` (Downloads provider).
 */
object SafPathResolver {

    const val EXTERNAL_STORAGE_AUTHORITY: String = "com.android.externalstorage.documents"
    const val DOWNLOADS_AUTHORITY: String = "com.android.providers.downloads.documents"

    /** A mounted storage volume: [uuid] is null for the primary (emulated) volume. */
    data class VolumeRoot(val uuid: String?, val path: String, val isPrimary: Boolean = uuid == null)

    /**
     * Extracts the document id from a SAF document Uri, a tree-document Uri
     * (`.../tree/<treeId>/document/<docId>`) or a bare tree Uri (`.../tree/<treeId>`).
     * Returns null for other authorities or malformed Uris.
     */
    fun documentIdFromUri(uriString: String): String? {
        val withoutScheme = uriString.substringAfter("content://", missingDelimiterValue = "")
        if (withoutScheme.isEmpty()) return null
        val authority = withoutScheme.substringBefore('/')
        if (authority != EXTERNAL_STORAGE_AUTHORITY && authority != DOWNLOADS_AUTHORITY) return null
        val segments = withoutScheme.substringAfter('/', "").substringBefore('?')
            .split('/').filter { it.isNotEmpty() }.map { percentDecode(it) }
        return when {
            segments.size >= 4 && segments[0] == "tree" && segments[2] == "document" -> segments[3]
            segments.size >= 2 && segments[0] == "document" -> segments[1]
            segments.size >= 2 && segments[0] == "tree" -> segments[1]
            else -> null
        }
    }

    private val SAFE_VOLUME_ID_REGEX = Regex("^[A-Za-z0-9._-]+$")

    /**
     * Maps [documentId] to an absolute path. [primaryRoot] is
     * `Environment.getExternalStorageDirectory()`; [volumes] are the mounted StorageVolumes.
     */
    fun resolveDocumentId(documentId: String, primaryRoot: String, volumes: List<VolumeRoot>): String? {
        val colon = documentId.indexOf(':')
        if (colon <= 0) return null
        val root = documentId.substring(0, colon)
        if (root.contains('/') || root.contains('\\') || root == "." || root == "..") return null

        val rawRel = documentId.substring(colon + 1)
        if (rawRel.contains('\\') || rawRel.contains('\u0000')) return null
        val rel = rawRel.trim('/')
        if (rel.split('/').any { it == ".." }) return null

        val allowedRoots = buildAllowedRoots(primaryRoot, volumes)

        val base: String = when {
            root == "raw" -> {
                if (!rawRel.startsWith("/")) return null
                if (rawRel.split('/').any { it == ".." }) return null
                return rawRel.takeIf { isPathWithinRoots(it, allowedRoots) }
            }
            root.equals("primary", ignoreCase = true) ->
                volumes.firstOrNull { it.isPrimary }?.path ?: primaryRoot
            root == "home" -> return joinPath(joinPath(primaryRoot, "Documents"), rel)
            // msf:/msd: ids from the Downloads/MediaStore providers have no path.
            root == "msf" || root == "msd" -> return null
            else -> {
                val matched = volumes.firstOrNull { it.uuid.equals(root, ignoreCase = true) }?.path
                if (matched != null) {
                    matched
                } else {
                    if (!SAFE_VOLUME_ID_REGEX.matches(root)) return null
                    "/storage/$root"
                }
            }
        }
        return joinPath(base, rel)
    }

    /**
     * Verifies that [candidatePath] (typically canonicalized) is inside at least one of
     * [allowedRoots] and outside all [forbiddenRoots] on a segment boundary.
     */
    fun isPathWithinRoots(
        candidatePath: String,
        allowedRoots: Collection<String>,
        forbiddenRoots: Collection<String> = DEFAULT_FORBIDDEN_ROOTS,
    ): Boolean {
        val normalized = normalizeAbsolutePath(candidatePath) ?: return false
        for (forbidden in forbiddenRoots) {
            val normForbidden = normalizeAbsolutePath(forbidden) ?: continue
            if (isSameOrChild(normalized, normForbidden)) return false
        }
        for (allowed in allowedRoots) {
            val normAllowed = normalizeAbsolutePath(allowed) ?: continue
            if (isSameOrChild(normalized, normAllowed)) return true
        }
        return false
    }

    private fun buildAllowedRoots(primaryRoot: String, volumes: List<VolumeRoot>): List<String> =
        buildList {
            if (primaryRoot.isNotBlank()) add(primaryRoot)
            for (v in volumes) {
                if (v.path.isNotBlank()) add(v.path)
            }
        }

    private fun normalizeAbsolutePath(path: String): String? {
        if (!path.startsWith("/") || path.contains('\u0000') || path.contains('\\')) return null
        val parts = ArrayList<String>()
        for (seg in path.split('/')) {
            when {
                seg.isEmpty() || seg == "." -> Unit
                seg == ".." -> return null
                else -> parts.add(seg)
            }
        }
        return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

    private fun isSameOrChild(path: String, root: String): Boolean {
        if (root == "/") return path.startsWith("/")
        return path == root || path.startsWith("$root/")
    }

    private val DEFAULT_FORBIDDEN_ROOTS = listOf("/proc", "/sys", "/dev")

    /** [documentIdFromUri] + [resolveDocumentId]. */
    fun resolveUri(uriString: String, primaryRoot: String, volumes: List<VolumeRoot>): String? {
        val docId = documentIdFromUri(uriString) ?: return null
        return resolveDocumentId(docId, primaryRoot, volumes)
    }

    private fun joinPath(base: String, rel: String): String {
        val b = base.trimEnd('/')
        return if (rel.isEmpty()) b.ifEmpty { "/" } else "$b/$rel"
    }

    /** RFC 3986 percent-decoding (UTF-8), keeping '+' literal (unlike URLDecoder). */
    fun percentDecode(s: String): String {
        if (!s.contains('%')) return s
        val out = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3)
                val v = if (hex.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) hex.toInt(16) else null
                if (v != null) {
                    out.write(v)
                    i += 3
                    continue
                }
            }
            val n = if (c.isHighSurrogate() && i + 1 < s.length) 2 else 1
            out.write(s.substring(i, i + n).toByteArray(Charsets.UTF_8))
            i += n
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
