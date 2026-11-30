package com.dom.wikiedge.storage

import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON codec for the last scan result, so the Vault can show the library instantly on the next
 * launch (then refresh in the background). Pure JVM (org.json), unit-tested.
 */
object ScanCache {
    private const val VERSION = 1

    data class Snapshot(
        val zims: List<DiscoveredZim>,
        val models: List<DiscoveredModel>,
        val savedAtMillis: Long,
    )

    fun encode(zims: List<DiscoveredZim>, models: List<DiscoveredModel>, savedAtMillis: Long): String {
        val z = JSONArray()
        for (it in zims) {
            z.put(
                JSONObject()
                    .put("id", it.id).put("name", it.name).put("size", it.sizeBytes)
                    .put("loc", it.uriOrPath).put("path", it.isFilePath).put("origin", it.origin.name)
                    .put("label", it.sourceLabel).put("folder", it.folderHint).put("mtime", it.lastModified)
            )
        }
        val m = JSONArray()
        for (it in models) {
            m.put(
                JSONObject()
                    .put("id", it.id).put("name", it.name).put("size", it.sizeBytes)
                    .put("loc", it.uriOrPath).put("path", it.isFilePath).put("origin", it.origin.name)
                    .put("folder", it.folderHint).put("mtime", it.lastModified).put("supported", it.supported)
            )
        }
        return JSONObject().put("v", VERSION).put("at", savedAtMillis).put("zims", z).put("models", m).toString()
    }

    /** Returns null for missing, corrupt or other-version caches (never throws). */
    fun decode(json: String?): Snapshot? {
        if (json.isNullOrBlank()) return null
        return try {
            val root = JSONObject(json)
            if (root.optInt("v") != VERSION) return null
            val zims = root.getJSONArray("zims").objects().mapNotNull { o ->
                val origin = origin(o.optString("origin")) ?: return@mapNotNull null
                DiscoveredZim(
                    id = o.getString("id"), name = o.getString("name"), sizeBytes = o.optLong("size", -1L),
                    uriOrPath = o.getString("loc"), isFilePath = o.optBoolean("path"), origin = origin,
                    sourceLabel = o.optString("label", "ZIM"), folderHint = o.optString("folder"),
                    lastModified = o.optLong("mtime"),
                )
            }
            val models = root.getJSONArray("models").objects().mapNotNull { o ->
                val origin = origin(o.optString("origin")) ?: return@mapNotNull null
                DiscoveredModel(
                    id = o.getString("id"), name = o.getString("name"), sizeBytes = o.optLong("size", -1L),
                    uriOrPath = o.getString("loc"), isFilePath = o.optBoolean("path"), origin = origin,
                    folderHint = o.optString("folder"), lastModified = o.optLong("mtime"),
                    supported = o.optBoolean("supported", true),
                )
            }
            Snapshot(zims, models, root.optLong("at"))
        } catch (_: Throwable) {
            null
        }
    }

    private fun origin(name: String): StorageOrigin? = StorageOrigin.entries.firstOrNull { it.name == name }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
}
