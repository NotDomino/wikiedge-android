package com.dom.wikiedge.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Coordinates SAF persistable URI permissions, persisted folder/file grants,
 * all-files-access status, and [LibraryScanner] invocations.
 */
class StorageDiscovery(
    context: Context,
    val preferences: VaultPreferences,
    private val scanner: LibraryScanner,
) {
    private val appContext: Context = context.applicationContext

    fun hasAllFilesAccess(): Boolean = scanner.hasAllFilesAccess()

    /**
     * "Not now" on the All-files sheet: process-scoped, so the sheet comes back on the next cold
     * start but not on every resume / activity recreation in this session.
     */
    @Volatile
    var permissionSheetSnoozed: Boolean = false

    /** Real readable path for a SAF Uri when All-files access is granted, else null. */
    fun resolveSafUriToPath(uriString: String): String? = runCatching {
        scanner.resolveSafUriToPath(uriString)
    }.getOrNull()

    /** Canonicalizes and verifies an external `file://` path is within mounted external storage. */
    fun validateExternalDirectPath(rawPath: String): String? = runCatching {
        scanner.validateExternalDirectPath(rawPath)
    }.getOrNull()

    /**
     * Takes a persistable READ permission on a SAF folder tree URI and saves it.
     * Returns an error message if taking permission fails, or null on success.
     */
    fun persistTreeGrant(treeUri: Uri): String? {
        val warning = tryTakePersistableReadPermission(treeUri)
        preferences.addGrantedTreeUri(treeUri.toString())
        return warning
    }

    /**
     * Removes a saved SAF folder tree grant and releases its persistable permission if held.
     */
    fun removeTreeGrant(treeUriString: String) {
        preferences.removeGrantedTreeUri(treeUriString)
        runCatching {
            appContext.contentResolver.releasePersistableUriPermission(
                Uri.parse(treeUriString),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    /**
     * Persists a manually picked SAF ZIM file URI with persistable READ permission.
     */
    fun persistManualZimGrant(uri: Uri): String? {
        val warning = tryTakePersistableReadPermission(uri)
        preferences.addManualZimUri(uri.toString())
        return warning
    }

    /**
     * Persists a manually picked SAF model file URI with persistable READ permission.
     */
    fun persistManualModelGrant(uri: Uri): String? {
        val warning = tryTakePersistableReadPermission(uri)
        preferences.addManualModelUri(uri.toString())
        return warning
    }

    /**
     * Runs a full library scan across all persisted grants, app storage, and (if enabled)
     * all-files-access paths.
     */
    suspend fun scanAll(
        includeSweep: Boolean = true,
        onUpdate: (ScanUpdate) -> Unit = {},
    ): LibraryScanResult = scanner.scan(
        grantedTreeUris = preferences.getGrantedTreeUris(),
        manualZimUris = preferences.getManualZimUris(),
        manualModelUris = preferences.getManualModelUris(),
        includeAllFilesAccess = hasAllFilesAccess(),
        includeSweep = includeSweep,
        onUpdate = onUpdate,
    )

    /**
     * Builds the system Settings intent for optional MANAGE_EXTERNAL_STORAGE opt-in.
     */
    fun createAllFilesAccessIntent(): Intent = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${appContext.packageName}"),
    )

    /**
     * Fallback system Settings intent if the app-specific all-files activity isn't resolved.
     */
    fun createAllFilesAccessFallbackIntent(): Intent = Intent(
        Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION,
    )

    private fun tryTakePersistableReadPermission(uri: Uri): String? {
        return try {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            null
        } catch (se: SecurityException) {
            "Could not persist folder/file permission across restarts (${se.message ?: "SecurityException"})."
        } catch (t: Throwable) {
            "Permission warning: ${t.message ?: t.javaClass.simpleName}"
        }
    }
}
