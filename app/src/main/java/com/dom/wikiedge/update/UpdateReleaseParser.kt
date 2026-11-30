package com.dom.wikiedge.update

import java.net.URI
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-JVM SemVer representation supporting `v0.6.2`, `0.6.2`, `1.2`, and `1.0.0-beta.1`.
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null,
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        return comparePreRelease(preRelease, other.preRelease)
    }

    override fun toString(): String = buildString {
        append("$major.$minor.$patch")
        if (!preRelease.isNullOrBlank()) {
            append('-')
            append(preRelease)
        }
    }

    companion object {
        private val SEMVER_REGEX = Regex(
            pattern = """^[vV]?(\d+)\.(\d+)(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""",
        )

        fun parse(raw: String?): SemVer? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val match = SEMVER_REGEX.matchEntire(trimmed) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            val pre = match.groupValues[4].takeIf { it.isNotEmpty() }
            return SemVer(major = major, minor = minor, patch = patch, preRelease = pre)
        }

        private fun comparePreRelease(a: String?, b: String?): Int {
            if (a == null && b == null) return 0
            if (a == null) return 1 // Stable release > pre-release
            if (b == null) return -1
            val aParts = a.split('.')
            val bParts = b.split('.')
            val len = maxOf(aParts.size, bParts.size)
            for (i in 0 until len) {
                if (i >= aParts.size) return -1
                if (i >= bParts.size) return 1
                val ap = aParts[i]
                val bp = bParts[i]
                if (ap == bp) continue
                val an = ap.toIntOrNull()
                val bn = bp.toIntOrNull()
                val cmp = when {
                    an != null && bn != null -> an.compareTo(bn)
                    an != null -> -1 // Numeric identifiers have lower precedence than non-numeric
                    bn != null -> 1
                    else -> ap.compareTo(bp, ignoreCase = true)
                }
                if (cmp != 0) return cmp
            }
            return 0
        }
    }
}

/**
 * APK release asset metadata parsed from GitHub Releases.
 */
data class ApkAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256Hex: String?,
)

/**
 * Latest GitHub Release metadata for WikiEdge.
 */
data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val shortNotes: String,
    val htmlUrl: String,
    val publishedAt: String?,
    val apkAsset: ApkAsset?,
)

/**
 * Pure-JVM parser and validator for GitHub Releases API responses (`releases/latest`).
 */
object UpdateReleaseParser {

    const val REPO_OWNER = "NotDomino"
    const val REPO_NAME = "wikiedge-android"
    const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val RELEASES_PAGE_URL =
        "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest"

    private val SHA256_DIGEST_REGEX = Regex("""^(?:sha256:)?([0-9a-fA-F]{64})$""")
    private val SHA256_LINE_REGEX = Regex("""([0-9a-fA-F]{64})\s+([^\s`]+)""")

    fun isUpdateAvailable(currentVersion: String, latestTagOrVersion: String): Boolean {
        val current = SemVer.parse(currentVersion) ?: return false
        val latest = SemVer.parse(latestTagOrVersion) ?: return false
        return latest > current
    }

    /**
     * Strict HTTPS allowlist for GitHub API, release pages, and release-asset redirect hops.
     */
    fun isAllowedGitHubUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        return host == "github.com" ||
            host == "api.github.com" ||
            host.endsWith(".github.com") ||
            host.endsWith(".githubusercontent.com")
    }

    /**
     * Parses a GitHub `/releases/latest` JSON payload into [AppReleaseInfo].
     * Throws [IllegalArgumentException] if the payload is malformed, a draft, or lacks a valid tag.
     */
    fun parseLatestReleaseJson(json: String): AppReleaseInfo {
        val root = try {
            JSONObject(json)
        } catch (t: Throwable) {
            throw IllegalArgumentException("Invalid GitHub release JSON: ${t.message}", t)
        }
        if (root.optBoolean("draft", false)) {
            throw IllegalArgumentException("Ignoring draft release")
        }
        val tagName = root.optString("tag_name", "").trim()
        val parsedVersion = SemVer.parse(tagName)
            ?: throw IllegalArgumentException("Release tag '$tagName' is not a valid version")
        val title = root.optString("name", "").trim().ifEmpty { "WikiEdge $tagName" }
        val body = root.optString("body", "").trim()
        val rawHtmlUrl = root.optString("html_url", "").trim()
        val htmlUrl = if (isAllowedGitHubUrl(rawHtmlUrl)) rawHtmlUrl else RELEASES_PAGE_URL
        val publishedAt = root.optString("published_at", "").trim().takeIf { it.isNotEmpty() }
        val apkAsset = pickApkAsset(root.optJSONArray("assets"), body)

        return AppReleaseInfo(
            tagName = tagName,
            versionName = parsedVersion.toString(),
            title = title,
            releaseNotes = body,
            shortNotes = formatReleaseHighlights(body),
            htmlUrl = htmlUrl,
            publishedAt = publishedAt,
            apkAsset = apkAsset,
        )
    }

    internal fun pickApkAsset(assets: JSONArray?, releaseBody: String?): ApkAsset? {
        if (assets == null || assets.length() == 0) return null
        val candidates = mutableListOf<ApkAsset>()
        for (i in 0 until assets.length()) {
            val obj = assets.optJSONObject(i) ?: continue
            val name = obj.optString("name", "").trim()
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val downloadUrl = obj.optString("browser_download_url", "").trim()
            if (!isAllowedGitHubUrl(downloadUrl)) continue
            val size = obj.optLong("size", -1L)
            val digest = obj.optString("digest", "").trim().takeIf { it.isNotEmpty() }
            val sha256 = extractSha256(digest = digest, body = releaseBody, assetName = name)
            candidates.add(
                ApkAsset(
                    name = name,
                    downloadUrl = downloadUrl,
                    sizeBytes = size,
                    sha256Hex = sha256,
                ),
            )
        }
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull {
            it.name.startsWith("WikiEdge", ignoreCase = true) &&
                !it.name.contains("debug", ignoreCase = true)
        } ?: candidates.firstOrNull {
            !it.name.contains("debug", ignoreCase = true)
        } ?: candidates.first()
    }

    internal fun extractSha256(digest: String?, body: String?, assetName: String?): String? {
        if (!digest.isNullOrBlank()) {
            val m = SHA256_DIGEST_REGEX.matchEntire(digest.trim())
            if (m != null) return m.groupValues[1].lowercase(Locale.US)
        }
        if (body.isNullOrBlank()) return null
        val targetName = assetName?.trim().orEmpty()
        for (match in SHA256_LINE_REGEX.findAll(body)) {
            val hash = match.groupValues[1].lowercase(Locale.US)
            val file = match.groupValues[2].trim()
            if (targetName.isEmpty() || file.equals(targetName, ignoreCase = true)) {
                return hash
            }
        }
        return null
    }

    /**
     * Produces a concise, readable plain-text summary of GitHub release notes suitable for
     * the Vault update card, stripping checksum footers and raw markdown noise.
     */
    fun formatReleaseHighlights(body: String, maxLines: Int = 6): String {
        if (body.isBlank()) return ""
        val cleaned = mutableListOf<String>()
        var inCodeFence = false
        for (rawLine in body.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```")) {
                inCodeFence = !inCodeFence
                continue
            }
            if (inCodeFence) continue
            if (trimmed == "---" || trimmed.startsWith("### SHA-256", ignoreCase = true) ||
                trimmed.startsWith("## SHA-256", ignoreCase = true)
            ) {
                break
            }
            if (trimmed.isEmpty()) continue
            // Skip redundant top-level title banner (e.g. "## WikiEdge v0.6.2 — ...")
            if (trimmed.startsWith("# ") || trimmed.startsWith("## ")) continue
            if (trimmed.startsWith("### ")) {
                // Skip generic "What's New" header when bullets follow immediately
                val heading = trimmed.removePrefix("### ").trim()
                if (heading.startsWith("What's New", ignoreCase = true)) continue
                cleaned.add(heading)
            } else {
                val plain = trimmed
                    .replace("**", "")
                    .replace("__", "")
                    .replace("`", "")
                    .replace(Regex("""\[([^]]+)]\([^)]+\)"""), "$1")
                val normalized = if (plain.startsWith("- ") || plain.startsWith("* ")) {
                    "• " + plain.substring(2).trim()
                } else {
                    plain
                }
                cleaned.add(normalized)
            }
            if (cleaned.size >= maxLines) break
        }
        return cleaned.joinToString("\n")
    }
}
