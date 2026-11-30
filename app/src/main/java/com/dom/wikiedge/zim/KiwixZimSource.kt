package com.dom.wikiedge.zim

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import org.kiwix.libkiwix.JNIKiwix
import org.kiwix.libzim.Archive
import org.kiwix.libzim.Entry
import org.kiwix.libzim.EntryNotFoundException
import org.kiwix.libzim.FdInput
import org.kiwix.libzim.Query
import org.kiwix.libzim.Searcher
import org.kiwix.libzim.SuggestionSearcher

/**
 * [ZimSource] implementation backed by `org.kiwix:libkiwix:2.7.0` (`org.kiwix.libzim.*`).
 *
 * Supports opening archives both by direct filesystem path (`Archive(String)`) and by
 * file descriptor (`Archive(FileDescriptor)`) from a Storage Access Framework `content://` Uri
 * via [ParcelFileDescriptor], avoiding copying multi-GB ZIM files.
 */
/** Opening a SAF document by descriptor was refused by the OS; All-files access fixes it. */
class SafAccessBlockedException(message: String, cause: Throwable? = null) : IOException(message, cause)

class KiwixZimSource private constructor(
    private val archive: Archive,
    private val parcelFileDescriptor: ParcelFileDescriptor?,
    override val id: String,
    override val displayName: String,
    override val sourceLabel: String,
) : ZimSource {

    private val lock = Any()

    @Volatile
    private var closed: Boolean = false

    // Metadata is read lazily and guarded by [lock] so it can never race with close() -> archive.dispose().
    override val articleCount: Int by lazy {
        synchronized(lock) { if (closed) 0 else runCatching { archive.articleCount }.getOrDefault(0) }
    }
    override val fileSizeBytes: Long by lazy {
        synchronized(lock) { if (closed) 0L else runCatching { archive.filesize }.getOrDefault(0L) }
    }
    override val hasFulltextIndex: Boolean by lazy {
        synchronized(lock) { !closed && runCatching { archive.hasFulltextIndex() }.getOrDefault(false) }
    }
    private val hasTitleIndex: Boolean by lazy {
        synchronized(lock) { !closed && runCatching { archive.hasTitleIndex() }.getOrDefault(false) }
    }

    private var cachedSearcher: Searcher? = null
    private var cachedSuggestionSearcher: SuggestionSearcher? = null

    override fun search(query: String, maxResults: Int): List<ZimSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || maxResults <= 0 || closed) return emptyList()

        return synchronized(lock) {
            if (closed) return@synchronized emptyList()

            val candidateLimit = (maxResults * 2).coerceAtLeast(6)

            // 1. Direct exact/CI title probes for the raw query and its core encyclopedic terms
            //    (prevents canonical articles like "Burn" from being buried by Xapian BM25).
            val exactHits = ArrayList<ZimSearchHit>(4)
            val seenExactPaths = HashSet<String>()
            for (candidate in ZimSearchRanker.extractCoreTitleCandidates(trimmed)) {
                val entry = runCatching { findEntryExactOrCaseInsensitiveLocked(candidate) }.getOrNull()
                    ?: continue
                val path = runCatching { entry.path }.getOrNull().orEmpty()
                val title = runCatching { entry.title }.getOrNull().orEmpty()
                if ((path.isNotBlank() || title.isNotBlank()) && seenExactPaths.add(path.ifBlank { title })) {
                    exactHits.add(
                        ZimSearchHit(
                            title = title.ifBlank { path },
                            path = path.ifBlank { title },
                            snippet = "",
                            score = 100,
                        )
                    )
                }
            }

            // 2. Title suggestion search (fast prefix/title index).
            val suggestionHits = if (hasTitleIndex) {
                runCatching { searchSuggestionsLocked(trimmed, candidateLimit) }.getOrElse { emptyList() }
            } else {
                emptyList()
            }

            // 3. Full-text Xapian search (with relaxed keyword fallback when the full phrase has 0 hits).
            val fulltextHits = if (hasFulltextIndex) {
                val primary = runCatching {
                    searchFulltextLocked(trimmed, candidateLimit)
                }.getOrElse { emptyList() }
                if (primary.isNotEmpty()) {
                    primary
                } else {
                    val relaxed = ZimSearchRanker.buildRelaxedQuery(trimmed)
                    if (relaxed != null) {
                        runCatching { searchFulltextLocked(relaxed, candidateLimit) }.getOrElse { emptyList() }
                    } else {
                        emptyList()
                    }
                }
            } else {
                emptyList()
            }

            val fused = ZimSearchRanker.fuseHybridHits(
                query = trimmed,
                exactHits = exactHits,
                suggestionHits = suggestionHits,
                fulltextHits = fulltextHits,
                maxResults = maxResults,
            )
            if (fused.isNotEmpty()) {
                return@synchronized fused
            }

            runCatching {
                searchByTitlePrefixLocked(trimmed, maxResults)
            }.getOrElse { emptyList() }
        }
    }

    override fun getArticleHtml(titleOrPath: String): String? {
        return resolveArticle(titleOrPath, allowSearchFallback = true)?.html
    }

    override fun resolveArticle(
        titleOrPath: String,
        allowSearchFallback: Boolean,
    ): ResolvedArticle? {
        val key = titleOrPath.trim()
        if (key.isEmpty() || closed) return null

        return synchronized(lock) {
            if (closed) return@synchronized null

            val entry = findEntryExactOrCaseInsensitiveLocked(key)
                ?: (if (allowSearchFallback) findEntryViaBestSearchHitLocked(key) else null)
                ?: return@synchronized null

            readEntryHtmlLocked(entry)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { cachedSearcher?.dispose() }
            cachedSearcher = null
            runCatching { cachedSuggestionSearcher?.dispose() }
            cachedSuggestionSearcher = null
            runCatching { archive.dispose() }
            runCatching { parcelFileDescriptor?.close() }
        }
    }

    private fun getOrCreateSearcherLocked(): Searcher {
        cachedSearcher?.let { return it }
        return Searcher(archive).also { cachedSearcher = it }
    }

    private fun getOrCreateSuggestionSearcherLocked(): SuggestionSearcher {
        cachedSuggestionSearcher?.let { return it }
        return SuggestionSearcher(archive).also { cachedSuggestionSearcher = it }
    }

    private fun searchFulltextLocked(queryText: String, maxResults: Int): List<ZimSearchHit> {
        val searcher = getOrCreateSearcherLocked()
        val query = Query(queryText)
        try {
            val search = searcher.search(query)
            try {
                val iterator = search.getResults(0, maxResults)
                try {
                    val hits = ArrayList<ZimSearchHit>(maxResults)
                    while (iterator.hasNext() && hits.size < maxResults) {
                        // In java-libzim, SearchIterator getters read the current position
                        // before next() post-increments the native iterator.
                        val rawTitle = runCatching { iterator.title }.getOrNull().orEmpty()
                        val rawPath = runCatching { iterator.path }.getOrNull().orEmpty()
                        val rawSnippet = runCatching { iterator.snippet }.getOrNull().orEmpty()
                        val score = runCatching { iterator.score }.getOrDefault(0)
                        val entry = iterator.next()

                        val title = rawTitle.ifBlank {
                            runCatching { entry.title }.getOrNull().orEmpty()
                        }
                        val path = rawPath.ifBlank {
                            runCatching { entry.path }.getOrNull().orEmpty()
                        }
                        if (path.isNotBlank() || title.isNotBlank()) {
                            hits.add(
                                ZimSearchHit(
                                    title = title.ifBlank { path },
                                    path = path.ifBlank { title },
                                    snippet = ArticleParser.cleanSnippet(rawSnippet),
                                    score = score,
                                )
                            )
                        }
                    }
                    return hits
                } finally {
                    runCatching { iterator.dispose() }
                }
            } finally {
                runCatching { search.dispose() }
            }
        } finally {
            runCatching { query.dispose() }
        }
    }

    private fun searchSuggestionsLocked(queryText: String, maxResults: Int): List<ZimSearchHit> {
        val suggestionSearcher = getOrCreateSuggestionSearcherLocked()
        val suggestionSearch = suggestionSearcher.suggest(queryText)
        try {
            val iterator = suggestionSearch.getResults(0, maxResults)
            try {
                val hits = ArrayList<ZimSearchHit>(maxResults)
                while (iterator.hasNext() && hits.size < maxResults) {
                    val item = iterator.next()
                    val title = item.title.orEmpty()
                    val path = item.path.orEmpty()
                    val rawSnippet = if (runCatching { item.hasSnippet() }.getOrDefault(false)) {
                        runCatching { item.snippet }.getOrNull().orEmpty()
                    } else {
                        ""
                    }
                    if (path.isNotBlank() || title.isNotBlank()) {
                        hits.add(
                            ZimSearchHit(
                                title = title.ifBlank { path },
                                path = path.ifBlank { title },
                                snippet = ArticleParser.cleanSnippet(rawSnippet),
                                score = 0,
                            )
                        )
                    }
                }
                return hits
            } finally {
                runCatching { iterator.dispose() }
            }
        } finally {
            runCatching { suggestionSearch.dispose() }
        }
    }

    private fun searchByTitlePrefixLocked(queryText: String, maxResults: Int): List<ZimSearchHit> {
        val candidates = linkedSetOf(
            queryText,
            queryText.replaceFirstChar { it.uppercaseChar() },
        ).apply {
            if (queryText.length in 2..8) {
                add(queryText.uppercase(java.util.Locale.ROOT))
            }
        }
        val hits = ArrayList<ZimSearchHit>(maxResults)
        val seenPaths = HashSet<String>()

        for (prefix in candidates) {
            if (hits.size >= maxResults) break
            val iterator = archive.findByTitle(prefix)
            try {
                var scanned = 0
                while (iterator.hasNext() && hits.size < maxResults && scanned < maxResults * 4) {
                    val entry = iterator.next()
                    scanned++
                    val title = runCatching { entry.title }.getOrNull().orEmpty()
                    val path = runCatching { entry.path }.getOrNull().orEmpty()
                    if (!title.startsWith(prefix, ignoreCase = true)) {
                        break
                    }
                    if (path.isNotBlank() && seenPaths.add(path)) {
                        hits.add(ZimSearchHit(title = title.ifBlank { path }, path = path))
                    }
                }
            } finally {
                runCatching { iterator.dispose() }
            }
        }
        return hits
    }

    private fun findEntryExactOrCaseInsensitiveLocked(key: String): Entry? {
        // 1. Exact path lookup (direct, plus space->underscore variant).
        val pathCandidates = linkedSetOf(
            key,
            key.replace(' ', '_'),
            "A/$key",
            "A/${key.replace(' ', '_')}",
            "C/$key",
            "C/${key.replace(' ', '_')}",
        )
        for (candidate in pathCandidates) {
            if (safeHasEntryByPath(candidate)) {
                safeGetEntryByPath(candidate)?.let { return it }
            }
        }

        // 2. Exact title lookup (raw, underscore->space, dash-normalized, and capitalized first char).
        val asciiDashKey = key.replace('\u2013', '-').replace('\u2014', '-').replace('\u2212', '-')
        val enDashKey = key.replace('-', '\u2013')
        val titleCandidates = linkedSetOf(
            key,
            asciiDashKey,
            enDashKey,
            key.replace('_', ' '),
            asciiDashKey.replace('_', ' '),
            key.replaceFirstChar { it.uppercaseChar() },
            asciiDashKey.replaceFirstChar { it.uppercaseChar() },
            key.replace('_', ' ').replaceFirstChar { it.uppercaseChar() },
            key.lowercase().replaceFirstChar { it.uppercaseChar() },
            asciiDashKey.lowercase().replaceFirstChar { it.uppercaseChar() },
        )
        for (candidate in titleCandidates) {
            if (safeHasEntryByTitle(candidate)) {
                safeGetEntryByTitle(candidate)?.let { return it }
            }
        }

        // 3. Case-insensitive title match via SuggestionSearcher.
        if (hasTitleIndex) {
            val normalizedKey = normalizeTitleKey(key)
            val suggestionHits = runCatching {
                searchSuggestionsLocked(key, 10)
            }.getOrElse { emptyList() }

            val exactCaseInsensitive = suggestionHits.firstOrNull { hit ->
                normalizeTitleKey(hit.title) == normalizedKey
            }
            if (exactCaseInsensitive != null) {
                safeGetEntryByPath(exactCaseInsensitive.path)?.let { return it }
                safeGetEntryByTitle(exactCaseInsensitive.title)?.let { return it }
            }
        }

        return null
    }

    private fun findEntryViaBestSearchHitLocked(key: String): Entry? {
        val topHits = if (hasFulltextIndex) {
            runCatching { searchFulltextLocked(key, 1) }.getOrElse { emptyList() }
        } else {
            emptyList()
        }.ifEmpty {
            if (hasTitleIndex) {
                runCatching { searchSuggestionsLocked(key, 1) }.getOrElse { emptyList() }
            } else {
                emptyList()
            }
        }.ifEmpty {
            runCatching { searchByTitlePrefixLocked(key, 1) }.getOrElse { emptyList() }
        }

        val best = topHits.firstOrNull() ?: return null
        return safeGetEntryByPath(best.path) ?: safeGetEntryByTitle(best.title)
    }

    private fun readEntryHtmlLocked(entry: Entry): ResolvedArticle? {
        val item = entry.getItem(true) // follow redirects
        val mimeType = runCatching { item.mimetype }.getOrNull()
        if (!isAllowedArticleMimeType(mimeType)) return null

        val declaredSize = runCatching { item.size }.getOrDefault(-1L)
        if (declaredSize > MAX_ARTICLE_HTML_BYTES) return null

        val blob = item.data ?: return null
        val bytes = try {
            val blobSize = runCatching { blob.size() }.getOrDefault(-1L)
            if (blobSize > MAX_ARTICLE_HTML_BYTES) return null
            blob.data
        } finally {
            runCatching { blob.dispose() }
        } ?: return null
        if (bytes.size.toLong() > MAX_ARTICLE_HTML_BYTES) return null

        val html = bytes.toString(Charsets.UTF_8)
        val canonicalTitle = runCatching { item.title }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: runCatching { entry.title }.getOrNull().orEmpty()
        val canonicalPath = runCatching { item.path }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: runCatching { entry.path }.getOrNull().orEmpty()

        return ResolvedArticle(
            title = canonicalTitle,
            path = canonicalPath,
            html = html,
        )
    }

    private fun safeHasEntryByPath(path: String): Boolean =
        runCatching { archive.hasEntryByPath(path) }.getOrDefault(false)

    private fun safeGetEntryByPath(path: String): Entry? =
        try {
            archive.getEntryByPath(path)
        } catch (_: EntryNotFoundException) {
            null
        }

    private fun safeHasEntryByTitle(title: String): Boolean =
        runCatching { archive.hasEntryByTitle(title) }.getOrDefault(false)

    private fun safeGetEntryByTitle(title: String): Entry? =
        try {
            archive.getEntryByTitle(title)
        } catch (_: EntryNotFoundException) {
            null
        }

    private fun normalizeTitleKey(value: String): String =
        value.trim().replace('_', ' ').replace(WHITESPACE_REGEX, " ").lowercase()

    companion object {
        const val MAX_ARTICLE_HTML_BYTES: Long = 5L * 1024L * 1024L // 5 MB safety cap per article
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val nativeInitLock = Any()

        @Volatile
        private var nativeInitialized: Boolean = false

        internal fun isAllowedArticleMimeType(mimeType: String?): Boolean {
            val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (normalized.isEmpty()) return true // allow legacy archives without MIME metadata
            return normalized.startsWith("text/") || normalized == "application/xhtml+xml"
        }

        /**
         * Ensures libkiwix/libzim native libraries are loaded once per process.
         * Uses [JNIKiwix] with ReLinker when [context] is available, falling back to
         * `System.loadLibrary` otherwise.
         */
        fun ensureNativeInitialized(context: Context? = null) {
            if (nativeInitialized) return
            synchronized(nativeInitLock) {
                if (nativeInitialized) return
                if (context != null) {
                    JNIKiwix(context.applicationContext)
                } else {
                    System.loadLibrary("c++_shared")
                    System.loadLibrary("kiwix")
                    System.loadLibrary("zim")
                    System.loadLibrary("kiwix_wrapper")
                    System.loadLibrary("zim_wrapper")
                }
                nativeInitialized = true
            }
        }

        /**
         * Opens a `.zim` archive directly from a filesystem path.
         */
        fun openFromPath(
            filePath: String,
            context: Context? = null,
            displayNameOverride: String? = null,
            idOverride: String? = null,
        ): KiwixZimSource {
            ensureNativeInitialized(context)
            val file = File(filePath)
            if (!file.exists() || !file.canRead()) {
                throw IOException("ZIM file does not exist or cannot be read: $filePath")
            }
            val archive = Archive(filePath)
            return try {
                fromArchive(
                    archive = archive,
                    pfd = null,
                    fallbackFileName = file.name,
                    displayNameOverride = displayNameOverride,
                    idOverride = idOverride ?: runCatching { file.canonicalPath }.getOrDefault(file.absolutePath),
                )
            } catch (t: Throwable) {
                runCatching { archive.dispose() }
                throw t
            }
        }

        /**
         * Opens a `.zim` archive from an open [ParcelFileDescriptor] (e.g. from SAF `content://`).
         * Ownership of [parcelFileDescriptor] transfers to the returned [KiwixZimSource] and it
         * will be closed when [close] is called (or immediately if opening fails).
         */
        fun openFromFileDescriptor(
            parcelFileDescriptor: ParcelFileDescriptor,
            displayName: String,
            id: String,
            context: Context? = null,
        ): KiwixZimSource {
            ensureNativeInitialized(context)
            // libkiwix 2.7 Archive(FileDescriptor) makes libzim re-open "/dev/fd/<n>", which resolves to the
            // real /storage/... path and fails with EACCES without All-files access. Try the offset/size
            // variants first (FdInput, then fd+range); they may use the descriptor directly.
            val fd = parcelFileDescriptor.fileDescriptor
            val size = runCatching { parcelFileDescriptor.statSize }.getOrDefault(-1L)
            val attempts = ArrayList<Pair<String, () -> Archive>>()
            if (size > 0L) {
                attempts.add("FdInput" to { Archive(FdInput(fd, 0L, size)) })
                attempts.add("fd+range" to { Archive(fd, 0L, size) })
            }
            attempts.add("fd" to { Archive(fd) })

            val failures = ArrayList<Throwable>()
            var archive: Archive? = null
            for ((_, open) in attempts) {
                try {
                    archive = open()
                    break
                } catch (t: Throwable) {
                    failures.add(t)
                }
            }
            if (archive == null) {
                runCatching { parcelFileDescriptor.close() }
                val details = failures.joinToString("; ") { it.message ?: it.javaClass.simpleName }
                if (failures.any { isPermissionError(it) }) {
                    throw SafAccessBlockedException(
                        "Android blocks opening '$displayName' through the folder picker — grant All-files access. ($details)",
                        failures.last(),
                    )
                }
                throw IOException("Could not open '$displayName' by file descriptor: $details", failures.lastOrNull())
            }
            return try {
                fromArchive(
                    archive = archive,
                    pfd = parcelFileDescriptor,
                    fallbackFileName = displayName,
                    displayNameOverride = displayName,
                    idOverride = id,
                )
            } catch (t: Throwable) {
                runCatching { archive.dispose() }
                runCatching { parcelFileDescriptor.close() }
                throw t
            }
        }

        /** EACCES / re-open failures from libzim (message text is all JNI gives us). */
        fun isPermissionError(t: Throwable): Boolean {
            val msg = generateSequence(t) { it.cause }.mapNotNull { it.message }.joinToString(" ").lowercase()
            return t is SecurityException || "permission denied" in msg || "eacces" in msg ||
                "/dev/fd/" in msg || "error opening file" in msg
        }

        /**
         * Opens a `.zim` archive from an Android SAF [Uri] via [ParcelFileDescriptor]
         * without copying the file to app storage.
         */
        fun openFromUri(
            context: Context,
            uri: Uri,
            displayNameOverride: String? = null,
        ): KiwixZimSource {
            ensureNativeInitialized(context)
            val resolvedName = displayNameOverride?.takeIf { it.isNotBlank() }
                ?: queryDisplayName(context, uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "archive.zim"

            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IOException("Unable to open file descriptor for Uri: $uri")

            return openFromFileDescriptor(
                parcelFileDescriptor = pfd,
                displayName = resolvedName,
                id = uri.toString(),
                context = context,
            )
        }

        private fun fromArchive(
            archive: Archive,
            pfd: ParcelFileDescriptor?,
            fallbackFileName: String,
            displayNameOverride: String?,
            idOverride: String?,
        ): KiwixZimSource {
            val metaTitle = safeMetadata(archive, "Title")
            val metaName = safeMetadata(archive, "Name")
            val uuid = if (idOverride.isNullOrBlank()) {
                runCatching { archive.uuid }.getOrNull()?.takeIf { it.isNotBlank() }
            } else {
                null
            }

            val sourceLabel = deriveSourceLabel(
                name = metaName,
                title = metaTitle,
                fileName = fallbackFileName,
            )
            val displayName = displayNameOverride?.takeIf { it.isNotBlank() }
                ?: metaTitle?.takeIf { it.isNotBlank() }
                ?: fallbackFileName

            val id = idOverride?.takeIf { it.isNotBlank() }
                ?: uuid
                ?: fallbackFileName

            return KiwixZimSource(
                archive = archive,
                parcelFileDescriptor = pfd,
                id = id,
                displayName = displayName,
                sourceLabel = sourceLabel,
            )
        }

        private fun safeMetadata(archive: Archive, key: String): String? =
            try {
                archive.getMetadata(key)?.takeIf { it.isNotBlank() }
            } catch (_: EntryNotFoundException) {
                null
            } catch (_: Throwable) {
                null
            }

        private fun queryDisplayName(context: Context, uri: Uri): String? =
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
            }.getOrNull()
    }
}
