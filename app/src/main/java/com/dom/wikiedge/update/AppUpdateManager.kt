package com.dom.wikiedge.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import com.dom.wikiedge.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * UI-ready state machine for manual GitHub Releases update checking and optional in-app APK download.
 * Defaults to [Idle] — WikiEdge never makes any automatic or background network requests.
 */
sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class UpToDate(val latestTag: String) : AppUpdateState
    data class Available(val release: AppReleaseInfo) : AppUpdateState
    data class Downloading(
        val release: AppReleaseInfo,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : AppUpdateState {
        val fraction: Float?
            get() = if (totalBytes > 0L) {
                (bytesDownloaded.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                null
            }
    }

    data class ReadyToInstall(
        val release: AppReleaseInfo,
        val apkFilePath: String,
        val sha256Verified: Boolean,
        val awaitingInstallPermission: Boolean = false,
    ) : AppUpdateState

    data class Error(
        val message: String,
        val release: AppReleaseInfo? = null,
    ) : AppUpdateState
}

/**
 * Handles strictly user-initiated GitHub Releases checks and verified APK downloads.
 *
 * Privacy / security invariants:
 * - Zero background or startup network calls; methods only execute when the user taps a button.
 * - HTTPS-only with strict GitHub host allowlisting across all redirect hops.
 * - Verifies SHA-256 against GitHub's release asset digest before exposing the APK to the installer.
 */
class AppUpdateManager(context: Context) {

    sealed interface CheckResult {
        data class UpToDate(val latestTag: String) : CheckResult
        data class UpdateAvailable(val release: AppReleaseInfo) : CheckResult
        data class Failure(val message: String) : CheckResult
    }

    sealed interface DownloadResult {
        data class Success(val apkFile: File, val sha256Verified: Boolean) : DownloadResult
        data class Failure(val message: String) : DownloadResult
    }

    private val appContext: Context = context.applicationContext

    val currentVersionName: String
        get() = BuildConfig.VERSION_NAME

    private val updatesDir: File
        get() = File(appContext.cacheDir, UPDATES_SUBDIR)

    /**
     * Deletes any cached update APK / partial files from earlier sessions so cache stays lean.
     */
    suspend fun cleanupStaleDownloads() = withContext(Dispatchers.IO) {
        val dir = updatesDir
        if (!dir.exists()) return@withContext
        dir.listFiles()?.forEach { file ->
            runCatching { file.delete() }
        }
    }

    /**
     * Queries GitHub's `/releases/latest` endpoint once and compares its tag against [currentVersionName].
     */
    suspend fun checkLatestRelease(): CheckResult = withContext(Dispatchers.IO) {
        var conn: HttpsURLConnection? = null
        try {
            conn = openHttpsConnection(
                urlString = UpdateReleaseParser.LATEST_RELEASE_API_URL,
                acceptHeader = "application/vnd.github+json",
                readTimeoutMs = API_READ_TIMEOUT_MS,
            )
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            val code = conn.responseCode
            when {
                code == HttpURLConnection.HTTP_OK -> {
                    val payload = conn.inputStream.use { readBoundedUtf8(it, MAX_API_RESPONSE_BYTES) }
                    val release = UpdateReleaseParser.parseLatestReleaseJson(payload)
                    if (UpdateReleaseParser.isUpdateAvailable(currentVersionName, release.tagName)) {
                        CheckResult.UpdateAvailable(release)
                    } else {
                        CheckResult.UpToDate(release.tagName)
                    }
                }
                code == HttpURLConnection.HTTP_NOT_FOUND -> {
                    CheckResult.Failure("No published releases found on GitHub yet.")
                }
                code == HttpURLConnection.HTTP_FORBIDDEN || code == 429 -> {
                    CheckResult.Failure(
                        "GitHub rate limit reached. Try again later or open the Releases page in your browser.",
                    )
                }
                else -> {
                    CheckResult.Failure("GitHub returned HTTP $code. Try again later.")
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: UnknownHostException) {
            CheckResult.Failure("No internet connection — couldn't reach GitHub.")
        } catch (_: SocketTimeoutException) {
            CheckResult.Failure("Connection to GitHub timed out. Try again when online.")
        } catch (t: Throwable) {
            CheckResult.Failure(
                "Couldn't check for updates: ${t.message?.take(140) ?: t.javaClass.simpleName}",
            )
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Downloads [release]'s APK into `cacheDir/updates/`, verifying SHA-256 if available.
     * Cleans up partial files on error or cancellation.
     */
    suspend fun downloadReleaseApk(
        release: AppReleaseInfo,
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val asset = release.apkAsset
            ?: return@withContext DownloadResult.Failure(
                "No APK asset attached to ${release.tagName}. Open the GitHub release page instead.",
            )
        if (!UpdateReleaseParser.isAllowedGitHubUrl(asset.downloadUrl)) {
            return@withContext DownloadResult.Failure("Blocked non-GitHub download URL.")
        }

        val dir = updatesDir
        if (!dir.exists() && !dir.mkdirs()) {
            return@withContext DownloadResult.Failure("Could not prepare update cache directory.")
        }

        // Remove older cached APKs before writing the new one.
        dir.listFiles()?.forEach { runCatching { it.delete() } }

        val safeName = sanitizeApkFileName(asset.name, release.tagName)
        val finalFile = File(dir, safeName)
        val partFile = File(dir, "$safeName.part")

        if (asset.sizeBytes > 0L) {
            val available = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(-1L)
            val needed = asset.sizeBytes + FREE_SPACE_HEADROOM_BYTES
            if (available in 0L until needed) {
                return@withContext DownloadResult.Failure(
                    "Not enough free storage to download ${asset.name}.",
                )
            }
        }

        var conn: HttpsURLConnection? = null
        try {
            conn = openWithVerifiedRedirects(asset.downloadUrl)
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                return@withContext DownloadResult.Failure("Download failed (HTTP $code).")
            }

            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: asset.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
            var downloaded = 0L
            var lastReportedBytes = -1L

            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReportedBytes >= PROGRESS_NOTIFY_STEP_BYTES ||
                            (totalBytes > 0L && downloaded >= totalBytes)
                        ) {
                            lastReportedBytes = downloaded
                            onProgress(downloaded, totalBytes)
                        }
                    }
                    output.fd.sync()
                }
            }

            onProgress(downloaded, totalBytes)

            val expectedSha = asset.sha256Hex
            val verified = if (!expectedSha.isNullOrBlank()) {
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    runCatching { partFile.delete() }
                    return@withContext DownloadResult.Failure(
                        "SHA-256 checksum mismatch — download deleted for safety. Try again or download from GitHub.",
                    )
                }
                true
            } else {
                false
            }

            if (finalFile.exists()) {
                runCatching { finalFile.delete() }
            }
            if (!partFile.renameTo(finalFile)) {
                runCatching { partFile.delete() }
                return@withContext DownloadResult.Failure("Failed to finalize downloaded APK.")
            }

            DownloadResult.Success(apkFile = finalFile, sha256Verified = verified)
        } catch (ce: CancellationException) {
            runCatching { partFile.delete() }
            throw ce
        } catch (_: UnknownHostException) {
            runCatching { partFile.delete() }
            DownloadResult.Failure("Lost internet connection while downloading update.")
        } catch (_: SocketTimeoutException) {
            runCatching { partFile.delete() }
            DownloadResult.Failure("Download timed out. Try again when your connection is stable.")
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            DownloadResult.Failure(
                "Download failed: ${t.message?.take(140) ?: t.javaClass.simpleName}",
            )
        } finally {
            conn?.disconnect()
        }
    }

    fun canRequestPackageInstalls(): Boolean =
        appContext.packageManager.canRequestPackageInstalls()

    fun createInstallPermissionIntent(): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun createInstallApkIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.updateprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Follows up to [MAX_REDIRECTS] HTTP 301/302/303/307/308 redirects manually so every single
     * hop is checked against [UpdateReleaseParser.isAllowedGitHubUrl] (HTTPS + GitHub hosts only).
     */
    private fun openWithVerifiedRedirects(initialUrl: String): HttpsURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!UpdateReleaseParser.isAllowedGitHubUrl(currentUrl)) {
                throw IOException("Blocked redirect outside GitHub: $currentUrl")
            }
            val conn = openHttpsConnection(
                urlString = currentUrl,
                acceptHeader = "application/octet-stream",
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
            )
            conn.instanceFollowRedirects = false
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")?.trim()
                conn.disconnect()
                if (location.isNullOrEmpty()) {
                    throw IOException("Redirect missing Location header")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }
            return conn
        }
        throw IOException("Too many redirects while downloading APK")
    }

    private fun openHttpsConnection(
        urlString: String,
        acceptHeader: String,
        readTimeoutMs: Int,
    ): HttpsURLConnection {
        val url = URL(urlString)
        val conn = (url.openConnection() as? HttpsURLConnection)
            ?: throw IOException("Expected HTTPS connection")
        conn.requestMethod = "GET"
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        conn.setRequestProperty("Accept", acceptHeader)
        conn.setRequestProperty("User-Agent", "WikiEdge/$currentVersionName (Android)")
        return conn
    }

    private fun readBoundedUtf8(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("GitHub API response exceeded $maxBytes bytes")
            }
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun sanitizeApkFileName(rawName: String, tagName: String): String {
        val cleaned = rawName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
        val base = if (cleaned.endsWith(".apk", ignoreCase = true) && cleaned.length > 4) {
            cleaned
        } else {
            "WikiEdge-${tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk"
        }
        return base
    }

    companion object {
        private const val UPDATES_SUBDIR = "updates"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val API_READ_TIMEOUT_MS = 15_000
        private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
        private const val MAX_API_RESPONSE_BYTES = 512 * 1024
        private const val MAX_REDIRECTS = 5
        private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_NOTIFY_STEP_BYTES = 256 * 1024L
        private const val FREE_SPACE_HEADROOM_BYTES = 32L * 1024L * 1024L
    }
}
