package com.dom.wikiedge.storage

import android.content.Context
import android.content.SharedPreferences

/**
 * Persists Vault state: granted SAF folder trees, manually picked ZIM/model URIs,
 * enabled ZIM archive IDs, last loaded model, and the auto-load toggle.
 */
class VaultPreferences(context: Context) {

    data class LastModelRecord(
        val uriOrPath: String,
        val isFilePath: Boolean,
        val displayName: String,
    )

    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun getGrantedTreeUris(): Set<String> = readStringSet(KEY_GRANTED_TREE_URIS)

    fun addGrantedTreeUri(uri: String) {
        val updated = getGrantedTreeUris().toMutableSet().apply { add(uri) }
        writeStringSet(KEY_GRANTED_TREE_URIS, updated)
    }

    fun removeGrantedTreeUri(uri: String) {
        val updated = getGrantedTreeUris().toMutableSet().apply { remove(uri) }
        writeStringSet(KEY_GRANTED_TREE_URIS, updated)
    }

    fun getManualZimUris(): Set<String> = readStringSet(KEY_MANUAL_ZIM_URIS)

    fun addManualZimUri(uri: String) {
        val updated = getManualZimUris().toMutableSet().apply { add(uri) }
        writeStringSet(KEY_MANUAL_ZIM_URIS, updated)
    }

    fun removeManualZimUri(uri: String) {
        val updated = getManualZimUris().toMutableSet().apply { remove(uri) }
        writeStringSet(KEY_MANUAL_ZIM_URIS, updated)
    }

    fun getManualModelUris(): Set<String> = readStringSet(KEY_MANUAL_MODEL_URIS)

    fun addManualModelUri(uri: String) {
        val updated = getManualModelUris().toMutableSet().apply { add(uri) }
        writeStringSet(KEY_MANUAL_MODEL_URIS, updated)
    }

    fun removeManualModelUri(uri: String) {
        val updated = getManualModelUris().toMutableSet().apply { remove(uri) }
        writeStringSet(KEY_MANUAL_MODEL_URIS, updated)
    }

    fun getEnabledZimIds(): Set<String> = readStringSet(KEY_ENABLED_ZIM_IDS)

    fun getEnabledZimSignatures(): Set<String> = readStringSet(KEY_ENABLED_ZIM_SIGNATURES)

    fun isZimEnabled(zimId: String, name: String, sizeBytes: Long): Boolean {
        if (zimId in getEnabledZimIds()) return true
        val sig = zimSignature(name, sizeBytes) ?: return false
        return sig in getEnabledZimSignatures()
    }

    fun setZimEnabled(
        zimId: String,
        enabled: Boolean,
        name: String? = null,
        sizeBytes: Long = -1L,
        alternateIds: Collection<String> = emptyList(),
    ) {
        val currentIds = getEnabledZimIds()
        val updatedSigs = getEnabledZimSignatures().toMutableSet()
        val sig = if (!name.isNullOrBlank()) zimSignature(name, sizeBytes) else null
        val updatedIds = if (enabled) {
            currentIds.toMutableSet().apply { add(zimId) }.also {
                if (sig != null) updatedSigs.add(sig)
            }
        } else {
            if (sig != null) updatedSigs.remove(sig)
            removeDisabledZimIds(
                currentIds = currentIds,
                zimId = zimId,
                name = name,
                alternateIds = alternateIds,
            )
        }
        writeStringSet(KEY_ENABLED_ZIM_IDS, updatedIds)
        writeStringSet(KEY_ENABLED_ZIM_SIGNATURES, updatedSigs)
    }

    fun getLastModel(): LastModelRecord? {
        val location = prefs.getString(KEY_LAST_MODEL_URI_OR_PATH, null)?.takeIf { it.isNotBlank() }
            ?: return null
        val isFile = prefs.getBoolean(KEY_LAST_MODEL_IS_FILE_PATH, true)
        val name = prefs.getString(KEY_LAST_MODEL_NAME, null)
            ?.takeIf { it.isNotBlank() }
            ?: location.substringAfterLast('/')
        return LastModelRecord(
            uriOrPath = location,
            isFilePath = isFile,
            displayName = name,
        )
    }

    fun saveLastModel(uriOrPath: String, isFilePath: Boolean, displayName: String) {
        prefs.edit()
            .putString(KEY_LAST_MODEL_URI_OR_PATH, uriOrPath)
            .putBoolean(KEY_LAST_MODEL_IS_FILE_PATH, isFilePath)
            .putString(KEY_LAST_MODEL_NAME, displayName)
            .apply()
    }

    fun clearLastModel() {
        prefs.edit()
            .remove(KEY_LAST_MODEL_URI_OR_PATH)
            .remove(KEY_LAST_MODEL_IS_FILE_PATH)
            .remove(KEY_LAST_MODEL_NAME)
            .apply()
    }

    fun isAutoLoadLastModelEnabled(): Boolean =
        prefs.getBoolean(KEY_AUTO_LOAD_LAST_MODEL, true)

    fun setAutoLoadLastModelEnabled(enabled: Boolean) {
        prefs.edit()
            .putBoolean(KEY_AUTO_LOAD_LAST_MODEL, enabled)
            .apply()
    }

    fun hasCompletedInitialSetup(): Boolean =
        prefs.getBoolean(KEY_INITIAL_SETUP_COMPLETED, false)

    fun markInitialSetupCompleted() {
        if (!hasCompletedInitialSetup()) {
            prefs.edit()
                .putBoolean(KEY_INITIAL_SETUP_COMPLETED, true)
                .apply()
        }
    }

    fun hasDismissedOnboarding(): Boolean =
        prefs.getBoolean(KEY_ONBOARDING_DISMISSED, false)

    fun markOnboardingDismissed() {
        if (!hasDismissedOnboarding()) {
            prefs.edit()
                .putBoolean(KEY_ONBOARDING_DISMISSED, true)
                .apply()
        }
    }

    fun getCachedAiSuggestions(expectedFingerprint: String): List<String>? {
        val storedFp = prefs.getString(KEY_SUGGESTION_FINGERPRINT, null) ?: return null
        if (storedFp != expectedFingerprint) return null
        val raw = prefs.getString(KEY_SUGGESTION_ITEMS, null) ?: return null
        return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
    }

    fun saveCachedAiSuggestions(fingerprint: String, suggestions: List<String>) {
        prefs.edit()
            .putString(KEY_SUGGESTION_FINGERPRINT, fingerprint)
            .putString(KEY_SUGGESTION_ITEMS, suggestions.joinToString("\n"))
            .apply()
    }

    fun getAssistantPersonalityId(): String =
        prefs.getString(KEY_ASSISTANT_PERSONALITY, null).orEmpty()

    fun setAssistantPersonalityId(personalityId: String) {
        prefs.edit()
            .putString(KEY_ASSISTANT_PERSONALITY, personalityId.trim())
            .apply()
    }

    fun getAssistantCustomNote(): String =
        prefs.getString(KEY_ASSISTANT_CUSTOM_NOTE, null).orEmpty()

    fun setAssistantCustomNote(note: String) {
        val cleaned = note.trim()
        prefs.edit().apply {
            if (cleaned.isEmpty()) remove(KEY_ASSISTANT_CUSTOM_NOTE) else putString(KEY_ASSISTANT_CUSTOM_NOTE, cleaned)
        }.apply()
    }

    fun getChatBackgroundStyle(): ChatBackgroundStyle =
        ChatBackgroundStyle.fromId(prefs.getString(KEY_CHAT_BACKGROUND_STYLE, null))

    fun setChatBackgroundStyle(style: ChatBackgroundStyle) {
        prefs.edit()
            .putString(KEY_CHAT_BACKGROUND_STYLE, style.id)
            .apply()
    }

    /** Last scan result (JSON, see [ScanCache]); read on a background thread. */
    fun loadScanCache(): ScanCache.Snapshot? = ScanCache.decode(prefs.getString(KEY_SCAN_CACHE, null))

    fun saveScanCache(zims: List<DiscoveredZim>, models: List<DiscoveredModel>) {
        prefs.edit()
            .putString(KEY_SCAN_CACHE, ScanCache.encode(zims, models, System.currentTimeMillis()))
            .apply()
    }

    private fun readStringSet(key: String): Set<String> {
        val raw = prefs.getStringSet(key, null) ?: return emptySet()
        return LinkedHashSet(raw)
    }

    private fun writeStringSet(key: String, values: Set<String>) {
        prefs.edit()
            .putStringSet(key, LinkedHashSet(values))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "wikiedge_vault_prefs"
        private const val KEY_GRANTED_TREE_URIS = "granted_tree_uris"
        private const val KEY_MANUAL_ZIM_URIS = "manual_zim_uris"
        private const val KEY_MANUAL_MODEL_URIS = "manual_model_uris"
        private const val KEY_ENABLED_ZIM_IDS = "enabled_zim_ids"
        private const val KEY_ENABLED_ZIM_SIGNATURES = "enabled_zim_signatures"
        private const val KEY_LAST_MODEL_URI_OR_PATH = "last_model_uri_or_path"
        private const val KEY_LAST_MODEL_IS_FILE_PATH = "last_model_is_file_path"
        private const val KEY_LAST_MODEL_NAME = "last_model_name"
        private const val KEY_AUTO_LOAD_LAST_MODEL = "auto_load_last_model"
        private const val KEY_INITIAL_SETUP_COMPLETED = "initial_setup_completed"
        private const val KEY_ONBOARDING_DISMISSED = "onboarding_dismissed"
        private const val KEY_SUGGESTION_FINGERPRINT = "ai_suggestion_fingerprint"
        private const val KEY_SUGGESTION_ITEMS = "ai_suggestion_items"
        private const val KEY_ASSISTANT_PERSONALITY = "assistant_personality"
        private const val KEY_ASSISTANT_CUSTOM_NOTE = "assistant_custom_note"
        private const val KEY_CHAT_BACKGROUND_STYLE = "chat_background_style"
        private const val KEY_SCAN_CACHE = "scan_cache_v1"

        fun zimSignature(name: String, sizeBytes: Long): String? {
            if (sizeBytes <= 0L) return null
            val normalized = name.trim().lowercase()
            if (normalized.isEmpty()) return null
            return "$normalized|$sizeBytes"
        }

        /**
         * Extracts the filename from a `content://` SAF URI after percent-decoding, or returns
         * null if [uriString] is not a `content://` URI or has no filename segment.
         */
        internal fun extractSafFileName(uriString: String): String? {
            if (!uriString.startsWith("content://", ignoreCase = true)) return null
            val withoutQuery = uriString.substringBefore('?').substringBefore('#')
            val lastSegment = withoutQuery.substringAfterLast('/', missingDelimiterValue = "")
            if (lastSegment.isEmpty()) return null
            val decoded = SafPathResolver.percentDecode(lastSegment)
            val docPath = if (decoded.substringBefore('/').contains(':')) {
                decoded.substringAfter(':')
            } else {
                decoded
            }
            return docPath.substringAfterLast('/').trim().takeIf { it.isNotEmpty() }
        }

        /**
         * Returns [currentIds] minus [zimId], any [alternateIds], and any stale `content://` SAF
         * URI whose decoded filename matches [name] (case-insensitive). Prevents a ZIM migrated
         * from SAF URI to direct path from re-enabling if All-files access is later revoked.
         */
        internal fun removeDisabledZimIds(
            currentIds: Set<String>,
            zimId: String,
            name: String? = null,
            alternateIds: Collection<String> = emptyList(),
        ): Set<String> {
            val targetName = name?.trim()?.takeIf { it.isNotEmpty() }
            val result = LinkedHashSet<String>(currentIds.size)
            for (id in currentIds) {
                if (id == zimId) continue
                if (id in alternateIds) continue
                if (targetName != null) {
                    val safName = extractSafFileName(id)
                    if (safName != null && safName.equals(targetName, ignoreCase = true)) {
                        continue
                    }
                }
                result.add(id)
            }
            return result
        }
    }
}
