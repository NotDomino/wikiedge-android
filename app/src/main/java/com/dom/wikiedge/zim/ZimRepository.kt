package com.dom.wikiedge.zim

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Immutable UI/state snapshot describing one loaded ZIM archive.
 */
data class LoadedArchive(
    val id: String,
    val displayName: String,
    val sourceLabel: String,
    val enabled: Boolean = true,
    val articleCount: Int = 0,
    val fileSizeBytes: Long = 0L,
    val hasFulltextIndex: Boolean = false,
    val uriOrPath: String? = null,
)

/**
 * A search hit annotated with the originating archive's citation label.
 */
data class MergedSearchHit(
    val title: String,
    val path: String,
    val source: String,
    val archiveId: String,
    val snippet: String,
    val score: Int = 0,
)

/**
 * Result of searching across all enabled ZIM archives.
 * Never throws; per-archive errors are captured in [errors].
 */
data class ZimSearchResult(
    val hits: List<MergedSearchHit> = emptyList(),
    val errors: List<String> = emptyList(),
)

/**
 * Search hits from ONE archive. [label] is unique across the groups of a single search
 * (e.g. "Wikipedia" vs "Wikipedia (wikipedia_en_all_mini_2026-09)" when two Wikipedia zims are
 * enabled); [sourceLabel] is the plain citation label ("Wikipedia").
 */
data class ArchiveSearchGroup(
    val archiveId: String,
    val archiveName: String,
    val sourceLabel: String,
    val label: String,
    val hits: List<ZimSearchHit>,
    val error: String? = null,
)

/**
 * Result of resolving an article across enabled ZIM archives.
 * Never throws; failures are returned in [error].
 */
data class ZimArticleResult(
    val article: ResolvedArticle? = null,
    val sourceLabel: String? = null,
    val archiveId: String? = null,
    val sourceFallback: Boolean = false,
    val error: String? = null,
)

/**
 * Result of resolving and parsing an article into a cached single-pass [ParsedArticle].
 */
data class ZimParsedArticleResult(
    val title: String? = null,
    val path: String? = null,
    val sourceLabel: String? = null,
    val archiveId: String? = null,
    val parsed: ParsedArticle? = null,
    val sourceFallback: Boolean = false,
    val error: String? = null,
)

/**
 * Thread-safe repository managing multiple offline [ZimSource] archives.
 *
 * Exposes loaded archive state via [archives] (`StateFlow`) and wraps every
 * libzim/JNI invocation in `try/catch(Throwable)` (including `UnsatisfiedLinkError`
 * and `OutOfMemoryError`) so callers receive structured error results instead of crashes.
 */
class ZimRepository : AutoCloseable {

    private data class ManagedSource(
        val source: ZimSource,
        val uriOrPath: String?,
        var enabled: Boolean,
    ) {
        fun toLoadedArchive(): LoadedArchive = LoadedArchive(
            id = source.id,
            displayName = source.displayName,
            sourceLabel = source.sourceLabel,
            enabled = enabled,
            articleCount = source.articleCount,
            fileSizeBytes = source.fileSizeBytes,
            hasFulltextIndex = source.hasFulltextIndex,
            uriOrPath = uriOrPath,
        )
    }

    private val lock = Any()
    private val sources = LinkedHashMap<String, ManagedSource>()

    private data class CachedParsedEntry(
        val archiveId: String,
        val sourceLabel: String,
        val title: String,
        val path: String,
        val parsed: ParsedArticle,
    )

    private val cacheLock = Any()
    private val parsedArticleCache = object : LinkedHashMap<String, CachedParsedEntry>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedParsedEntry>?): Boolean =
            size > MAX_PARSED_CACHE_ENTRIES
    }

    private val searchExecutor by lazy {
        Executors.newFixedThreadPool(4) { runnable ->
            Thread(runnable, "wikiedge-zim-search").apply { isDaemon = true }
        }
    }

    private val _archives = MutableStateFlow<List<LoadedArchive>>(emptyList())
    val archives: StateFlow<List<LoadedArchive>> = _archives.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Releases in-memory parsed article caches (e.g. under memory pressure). */
    fun trimCaches() {
        synchronized(cacheLock) {
            parsedArticleCache.clear()
        }
    }

    /**
     * Adds a [ZimSource] (replacing any existing entry with the same [ZimSource.id]).
     */
    fun addSource(
        source: ZimSource,
        enabled: Boolean = true,
        uriOrPath: String? = null,
    ): Result<LoadedArchive> {
        return try {
            var previousToClose: ZimSource? = null
            val loaded = synchronized(lock) {
                val previous = sources.put(
                    source.id,
                    ManagedSource(source = source, uriOrPath = uriOrPath, enabled = enabled),
                )
                if (previous != null && previous.source !== source) {
                    previousToClose = previous.source
                }
                publishArchivesLocked()
                sources[source.id]!!.toLoadedArchive()
            }
            previousToClose?.let {
                evictCacheForArchive(it.id)
                safeClose(it)
            }
            _lastError.value = null
            Result.success(loaded)
        } catch (t: Throwable) {
            val msg = formatError("Failed to register ZIM archive", t)
            _lastError.value = msg
            Result.failure(RuntimeException(msg, t))
        }
    }

    /**
     * Opens a `.zim` file from a filesystem path via [KiwixZimSource] and registers it.
     */
    fun addFromPath(
        filePath: String,
        context: Context? = null,
        enabled: Boolean = true,
        displayNameOverride: String? = null,
    ): Result<LoadedArchive> {
        return try {
            val source = KiwixZimSource.openFromPath(
                filePath = filePath,
                context = context,
                displayNameOverride = displayNameOverride,
            )
            addSource(source = source, enabled = enabled, uriOrPath = filePath)
        } catch (t: Throwable) {
            val msg = formatError("Failed to open ZIM file '$filePath'", t)
            _lastError.value = msg
            Result.failure(RuntimeException(msg, t))
        }
    }

    /**
     * Opens a `.zim` file from a SAF `content://` [Uri] via [ParcelFileDescriptor] and registers it.
     */
    fun addFromUri(
        context: Context,
        uri: Uri,
        displayNameOverride: String? = null,
        enabled: Boolean = true,
    ): Result<LoadedArchive> {
        return try {
            val source = KiwixZimSource.openFromUri(
                context = context,
                uri = uri,
                displayNameOverride = displayNameOverride,
            )
            addSource(source = source, enabled = enabled, uriOrPath = uri.toString())
        } catch (blocked: SafAccessBlockedException) {
            // The UI shows a dedicated "grant All-files access" banner for this one.
            Result.failure(blocked)
        } catch (t: Throwable) {
            val msg = formatError("Failed to open ZIM Uri '$uri'", t)
            _lastError.value = msg
            Result.failure(RuntimeException(msg, t))
        }
    }

    /**
     * Scans [directory] (e.g. `context.getExternalFilesDir("zim")`) for `.zim` files
     * and loads any that are not already registered.
     */
    fun scanDirectory(
        directory: File?,
        context: Context? = null,
    ): List<Result<LoadedArchive>> {
        if (directory == null || !directory.exists() || !directory.isDirectory) {
            return emptyList()
        }
        val zimFiles = try {
            directory.listFiles { file ->
                file.isFile && file.name.endsWith(".zim", ignoreCase = true)
            }?.sortedBy { it.name.lowercase() }.orEmpty()
        } catch (t: Throwable) {
            _lastError.value = formatError("Failed to scan ZIM directory '${directory.path}'", t)
            return emptyList()
        }

        val existingIds = synchronized(lock) { sources.keys.toSet() }
        val results = ArrayList<Result<LoadedArchive>>()
        for (file in zimFiles) {
            val absPath = file.absolutePath
            if (absPath in existingIds) continue
            results.add(addFromPath(absPath, context = context))
        }
        return results
    }

    /**
     * Removes and closes the archive with [archiveId]. Returns `true` if found and removed.
     */
    fun removeSource(archiveId: String): Boolean {
        val removed = synchronized(lock) {
            val entry = sources.remove(archiveId)
            if (entry != null) {
                publishArchivesLocked()
            }
            entry
        } ?: return false

        evictCacheForArchive(archiveId)
        safeClose(removed.source)
        return true
    }

    /**
     * Sets whether the archive with [archiveId] participates in searches and lookups.
     */
    fun setEnabled(archiveId: String, enabled: Boolean): Boolean {
        return synchronized(lock) {
            val entry = sources[archiveId] ?: return@synchronized false
            if (entry.enabled != enabled) {
                entry.enabled = enabled
                publishArchivesLocked()
            }
            true
        }
    }

    /**
     * Toggles the enabled state of the archive with [archiveId].
     */
    fun toggleEnabled(archiveId: String): Boolean {
        return synchronized(lock) {
            val entry = sources[archiveId] ?: return@synchronized false
            entry.enabled = !entry.enabled
            publishArchivesLocked()
            true
        }
    }

    /**
     * Clears [lastError].
     */
    fun clearLastError() {
        _lastError.value = null
    }

    /**
     * Returns whether at least one archive is currently loaded and enabled.
     */
    fun hasEnabledArchives(): Boolean = synchronized(lock) {
        sources.values.any { it.enabled }
    }

    /**
     * Searches all enabled archives for [query], merging and deduplicating hits
     * fairly across sources up to [maxResults]. Never throws.
     */
    fun search(query: String, maxResults: Int = 5): ZimSearchResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return ZimSearchResult(errors = listOf("Search query must not be empty."))
        }
        val limit = maxResults.coerceIn(1, MAX_SEARCH_RESULTS)

        val enabledSources = snapshotEnabledSources()
        if (enabledSources.isEmpty()) {
            return ZimSearchResult(errors = listOf("No ZIM archives are loaded or enabled."))
        }

        val perSourceHits = ArrayList<List<MergedSearchHit>>(enabledSources.size)
        val errors = ArrayList<String>()

        for (source in enabledSources) {
            try {
                val hits = source.search(trimmed, limit)
                if (hits.isNotEmpty()) {
                    perSourceHits.add(
                        hits.map { hit ->
                            MergedSearchHit(
                                title = hit.title,
                                path = hit.path,
                                source = source.sourceLabel,
                                archiveId = source.id,
                                snippet = hit.snippet,
                                score = hit.score,
                            )
                        }
                    )
                }
            } catch (t: Throwable) {
                val msg = formatError("Search failed in '${source.displayName}'", t)
                errors.add(msg)
                _lastError.value = msg
            }
        }

        val merged = mergePerSourceHits(perSourceHits, limit)
        return ZimSearchResult(hits = merged, errors = errors)
    }

    /**
     * Searches every enabled archive separately and returns one [ArchiveSearchGroup] per archive
     * (including archives with zero hits, so callers can tell the model the archive was searched).
     * [perArchive] is clamped to 1..[MAX_RESULTS_PER_ARCHIVE]. Never throws.
     */
    fun searchGrouped(query: String, perArchive: Int = DEFAULT_RESULTS_PER_ARCHIVE): List<ArchiveSearchGroup> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val limit = perArchive.coerceIn(1, MAX_RESULTS_PER_ARCHIVE)
        val enabledSources = snapshotEnabledSources()
        if (enabledSources.isEmpty()) return emptyList()
        val labels = distinctLabels(enabledSources)

        fun querySingle(source: ZimSource): ArchiveSearchGroup {
            val label = labels.getValue(source.id)
            return try {
                val seen = HashSet<String>()
                val hits = source.search(trimmed, limit)
                    .filter { seen.add(it.path.lowercase() + "|" + it.title.lowercase()) }
                    .take(limit)
                ArchiveSearchGroup(source.id, source.displayName, source.sourceLabel, label, hits)
            } catch (t: Throwable) {
                val msg = formatError("Search failed in '${source.displayName}'", t)
                _lastError.value = msg
                ArchiveSearchGroup(source.id, source.displayName, source.sourceLabel, label, emptyList(), msg)
            }
        }

        if (enabledSources.size == 1) {
            return listOf(querySingle(enabledSources[0]))
        }

        // Parallelize per-archive searches across enabled ZIMs while preserving deterministic archive order.
        val futures = enabledSources.map { source ->
            searchExecutor.submit(Callable { querySingle(source) })
        }
        return futures.mapIndexed { idx, future ->
            val source = enabledSources[idx]
            val label = labels.getValue(source.id)
            try {
                future.get(SEARCH_TIMEOUT_SEC, TimeUnit.SECONDS)
            } catch (t: Throwable) {
                future.cancel(true)
                val msg = formatError("Search failed in '${source.displayName}'", t)
                _lastError.value = msg
                ArchiveSearchGroup(source.id, source.displayName, source.sourceLabel, label, emptyList(), msg)
            }
        }
    }

    /**
     * Resolves an article by title or path across all enabled archives.
     *
     * Pass 1 checks all enabled sources for an exact path, exact title, or case-insensitive
     * title match. Pass 2 falls back to each source's best search hit only if Pass 1 finds
     * nothing. Never throws.
     */
    fun getArticle(titleOrPath: String, source: String? = null): ZimArticleResult {
        val key = titleOrPath.trim()
        if (key.isEmpty()) {
            return ZimArticleResult(error = "Article title must not be empty.")
        }

        val allEnabled = snapshotEnabledSources()
        if (allEnabled.isEmpty()) {
            return ZimArticleResult(error = "No ZIM archives are loaded or enabled.")
        }
        // Optional source filter ("WikiMed", "Wikipedia", a distinct group label or an archive
        // name). If nothing matches the filter, fall back to all enabled archives and flag it.
        val wanted = source?.trim().orEmpty()
        var sourceFallback = false
        val enabledSources = if (wanted.isEmpty()) {
            allEnabled
        } else {
            val labels = distinctLabels(allEnabled)
            val filtered = allEnabled.filter {
                it.sourceLabel.equals(wanted, ignoreCase = true) ||
                    labels[it.id].equals(wanted, ignoreCase = true) ||
                    it.displayName.equals(wanted, ignoreCase = true) ||
                    it.id.equals(wanted, ignoreCase = true)
            }
            if (filtered.isEmpty()) {
                sourceFallback = true
                allEnabled
            } else {
                filtered
            }
        }

        val errors = ArrayList<String>()

        // Pass 1: exact path / exact title / case-insensitive title match across all sources.
        for (src in enabledSources) {
            try {
                val article = src.resolveArticle(key, allowSearchFallback = false)
                if (article != null) {
                    return ZimArticleResult(
                        article = article,
                        sourceLabel = src.sourceLabel,
                        archiveId = src.id,
                        sourceFallback = sourceFallback,
                    )
                }
            } catch (t: Throwable) {
                val msg = formatError("Lookup failed in '${src.displayName}'", t)
                errors.add(msg)
                _lastError.value = msg
            }
        }

        // Pass 2: fallback to best search hit if no exact/case-insensitive match existed.
        for (src in enabledSources) {
            try {
                val article = src.resolveArticle(key, allowSearchFallback = true)
                if (article != null) {
                    return ZimArticleResult(
                        article = article,
                        sourceLabel = src.sourceLabel,
                        archiveId = src.id,
                        sourceFallback = sourceFallback,
                    )
                }
            } catch (t: Throwable) {
                val msg = formatError("Fallback lookup failed in '${src.displayName}'", t)
                errors.add(msg)
                _lastError.value = msg
            }
        }

        val errorDetail = if (errors.isNotEmpty()) {
            "Article '$key' not found (${errors.joinToString("; ")})"
        } else {
            "Article '$key' not found in enabled ZIM archives."
        }
        return ZimArticleResult(sourceFallback = sourceFallback, error = errorDetail)
    }

    /**
     * Resolves and parses an article in a single Jsoup pass with a bounded LRU cache so
     * sequential tool calls (`get_article_outline` -> `read_article_section`) and taps on
     * citation chips never decompress or re-parse the same ZIM article twice.
     */
    fun getParsedArticle(titleOrPath: String, source: String? = null): ZimParsedArticleResult {
        val key = titleOrPath.trim()
        if (key.isEmpty()) {
            return ZimParsedArticleResult(error = "Article title must not be empty.")
        }

        val allEnabled = snapshotEnabledSources()
        if (allEnabled.isEmpty()) {
            return ZimParsedArticleResult(error = "No ZIM archives are loaded or enabled.")
        }

        val wanted = source?.trim().orEmpty()
        val matchingArchiveIds = if (wanted.isEmpty()) {
            allEnabled.map { it.id }.toSet()
        } else {
            val labels = distinctLabels(allEnabled)
            allEnabled.filter {
                it.sourceLabel.equals(wanted, ignoreCase = true) ||
                    labels[it.id].equals(wanted, ignoreCase = true) ||
                    it.displayName.equals(wanted, ignoreCase = true) ||
                    it.id.equals(wanted, ignoreCase = true)
            }.map { it.id }.toSet()
        }
        val sourceFallbackOnCache = wanted.isNotEmpty() && matchingArchiveIds.isEmpty()
        val allowedArchiveIds = if (matchingArchiveIds.isEmpty()) {
            allEnabled.map { it.id }.toSet()
        } else {
            matchingArchiveIds
        }

        // Fast-path cache check by exact title/path among allowed archives.
        synchronized(cacheLock) {
            val cached = parsedArticleCache.values.firstOrNull { entry ->
                entry.archiveId in allowedArchiveIds && (
                    entry.title.equals(key, ignoreCase = true) ||
                        entry.path.equals(key, ignoreCase = true)
                    )
            }
            if (cached != null) {
                // Touch LRU order.
                parsedArticleCache["${cached.archiveId}|${cached.path}"]
                return ZimParsedArticleResult(
                    title = cached.title,
                    path = cached.path,
                    sourceLabel = cached.sourceLabel,
                    archiveId = cached.archiveId,
                    parsed = cached.parsed,
                    sourceFallback = sourceFallbackOnCache,
                )
            }
        }

        val lookup = getArticle(key, source)
        val article = lookup.article
        val sourceLabel = lookup.sourceLabel
        val archiveId = lookup.archiveId
        if (article == null || sourceLabel == null || archiveId == null) {
            return ZimParsedArticleResult(
                sourceFallback = lookup.sourceFallback,
                error = lookup.error ?: "Article '$key' not found.",
            )
        }

        val cacheKey = "$archiveId|${article.path}"
        val parsed = synchronized(cacheLock) {
            parsedArticleCache[cacheKey]?.parsed
        } ?: ArticleParser.parseArticle(article.html).also { fresh ->
            synchronized(cacheLock) {
                parsedArticleCache[cacheKey] = CachedParsedEntry(
                    archiveId = archiveId,
                    sourceLabel = sourceLabel,
                    title = article.title,
                    path = article.path,
                    parsed = fresh,
                )
            }
        }

        return ZimParsedArticleResult(
            title = article.title,
            path = article.path,
            sourceLabel = sourceLabel,
            archiveId = archiveId,
            parsed = parsed,
            sourceFallback = lookup.sourceFallback,
        )
    }

    /**
     * Closes and removes all loaded archives.
     */
    fun clear() {
        trimCaches()
        val toClose = synchronized(lock) {
            val copy = sources.values.map { it.source }
            sources.clear()
            publishArchivesLocked()
            copy
        }
        toClose.forEach { safeClose(it) }
    }

    private fun evictCacheForArchive(archiveId: String) {
        synchronized(cacheLock) {
            val iter = parsedArticleCache.entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().value.archiveId == archiveId) {
                    iter.remove()
                }
            }
        }
    }

    override fun close() {
        clear()
    }

    private fun snapshotEnabledSources(): List<ZimSource> = synchronized(lock) {
        sources.values.filter { it.enabled }.map { it.source }
    }

    /** Unique per-archive labels: the plain source label, or "Label (archive name)" when shared. */
    private fun distinctLabels(sources: List<ZimSource>): Map<String, String> {
        val counts = sources.groupingBy { it.sourceLabel.lowercase() }.eachCount()
        val result = LinkedHashMap<String, String>()
        val used = HashSet<String>()
        for (src in sources) {
            var label = if ((counts[src.sourceLabel.lowercase()] ?: 0) > 1) {
                val stem = src.displayName.substringAfterLast('/').removeSuffix(".zim").ifBlank { src.id }
                "${src.sourceLabel} ($stem)"
            } else {
                src.sourceLabel
            }
            var n = 2
            val base = label
            while (!used.add(label.lowercase())) label = "$base #${n++}"
            result[src.id] = label
        }
        return result
    }

    private fun publishArchivesLocked() {
        _archives.value = sources.values.map { it.toLoadedArchive() }
    }

    private fun mergePerSourceHits(
        perSourceHits: List<List<MergedSearchHit>>,
        maxResults: Int,
    ): List<MergedSearchHit> {
        if (perSourceHits.isEmpty()) return emptyList()
        val maxDepth = perSourceHits.maxOf { it.size }
        val merged = ArrayList<MergedSearchHit>(maxResults)
        val seen = HashSet<String>()

        for (rank in 0 until maxDepth) {
            if (merged.size >= maxResults) break
            // Collect hits at this rank across all sources, ordering higher scores first.
            val rankBucket = perSourceHits.mapNotNull { list -> list.getOrNull(rank) }
                .sortedByDescending { it.score }

            for (hit in rankBucket) {
                if (merged.size >= maxResults) break
                val dedupKey = "${hit.source.lowercase()}|${hit.path.lowercase()}|${hit.title.lowercase()}"
                if (seen.add(dedupKey)) {
                    merged.add(hit)
                }
            }
        }
        return merged
    }

    private fun safeClose(source: ZimSource) {
        try {
            source.close()
        } catch (_: Throwable) {
            // Never crash while closing native resources.
        }
    }

    private fun formatError(prefix: String, t: Throwable): String {
        val reason = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
        return "$prefix: $reason"
    }

    companion object {
        const val MAX_SEARCH_RESULTS: Int = 20
        const val DEFAULT_RESULTS_PER_ARCHIVE: Int = 3
        const val MAX_RESULTS_PER_ARCHIVE: Int = 5
        private const val MAX_PARSED_CACHE_ENTRIES: Int = 6
        private const val SEARCH_TIMEOUT_SEC: Long = 10L
    }
}
