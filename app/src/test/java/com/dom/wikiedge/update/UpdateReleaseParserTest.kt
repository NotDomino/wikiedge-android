package com.dom.wikiedge.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateReleaseParserTest {

    @Test
    fun semVer_parsesAndComparesCorrectly() {
        assertEquals(SemVer(0, 6, 2), SemVer.parse("v0.6.2"))
        assertEquals(SemVer(0, 6, 2), SemVer.parse("0.6.2"))
        assertEquals(SemVer(1, 2, 0), SemVer.parse("V1.2"))
        assertEquals(SemVer(1, 0, 0, "beta.2"), SemVer.parse("v1.0.0-beta.2"))
        assertNull(SemVer.parse("not-a-version"))
        assertNull(SemVer.parse(""))

        assertTrue(UpdateReleaseParser.isUpdateAvailable("0.6.2", "v0.6.3"))
        assertTrue(UpdateReleaseParser.isUpdateAvailable("0.6.2", "v0.7.0"))
        assertTrue(UpdateReleaseParser.isUpdateAvailable("0.6.2", "v1.0.0"))
        assertTrue(UpdateReleaseParser.isUpdateAvailable("0.7.0-beta.1", "v0.7.0"))
        assertTrue(UpdateReleaseParser.isUpdateAvailable("0.7.0-beta.1", "v0.7.0-beta.2"))
        assertTrue(UpdateReleaseParser.isUpdateAvailable("0.7.0-beta.2", "v0.7.0-beta.10"))

        assertFalse(UpdateReleaseParser.isUpdateAvailable("0.6.2", "v0.6.2"))
        assertFalse(UpdateReleaseParser.isUpdateAvailable("0.6.3", "v0.6.2"))
        assertFalse(UpdateReleaseParser.isUpdateAvailable("0.7.0", "v0.7.0-beta.1"))
    }

    @Test
    fun isAllowedGitHubUrl_enforcesHttpsAndGitHubHostsOnly() {
        assertTrue(UpdateReleaseParser.isAllowedGitHubUrl("https://api.github.com/repos/NotDomino/wikiedge-android/releases/latest"))
        assertTrue(UpdateReleaseParser.isAllowedGitHubUrl("https://github.com/NotDomino/wikiedge-android/releases/download/v0.6.3/WikiEdge-v0.6.3.apk"))
        assertTrue(UpdateReleaseParser.isAllowedGitHubUrl("https://objects.githubusercontent.com/github-production-release-asset-123/file.apk"))
        assertTrue(UpdateReleaseParser.isAllowedGitHubUrl("https://release-assets.githubusercontent.com/abc"))

        assertFalse(UpdateReleaseParser.isAllowedGitHubUrl("http://github.com/NotDomino/wikiedge-android/releases/latest"))
        assertFalse(UpdateReleaseParser.isAllowedGitHubUrl("https://evil.example.com/WikiEdge.apk"))
        assertFalse(UpdateReleaseParser.isAllowedGitHubUrl("https://github.com.evil.example.com/WikiEdge.apk"))
        assertFalse(UpdateReleaseParser.isAllowedGitHubUrl("https://user@github.com/NotDomino/wikiedge-android"))
        assertFalse(UpdateReleaseParser.isAllowedGitHubUrl("https://github.com:8443/NotDomino/wikiedge-android"))
    }

    @Test
    fun parseLatestReleaseJson_parsesRealGitHubPayloadWithNativeDigest() {
        val json = """
            {
              "tag_name": "v0.6.3",
              "name": "WikiEdge v0.6.3",
              "draft": false,
              "html_url": "https://github.com/NotDomino/wikiedge-android/releases/tag/v0.6.3",
              "published_at": "2026-12-01T12:00:00Z",
              "body": "## WikiEdge v0.6.3\n\n### What's New in v0.6.3\n- **Manual update check:** Check GitHub Releases from Vault.\n- **SHA-256 verification:** Verifies APK integrity before install.\n\n---\n\n### SHA-256 Checksum\n```text\n11fa9e58093892de3c4b7e4f3bce8d2ff659b4c668693f7307d2e20e08a4c5b5  WikiEdge-v0.6.3.apk\n```",
              "assets": [
                {
                  "name": "WikiEdge-v0.6.3.apk",
                  "size": 82967590,
                  "digest": "sha256:11fa9e58093892de3c4b7e4f3bce8d2ff659b4c668693f7307d2e20e08a4c5b5",
                  "browser_download_url": "https://github.com/NotDomino/wikiedge-android/releases/download/v0.6.3/WikiEdge-v0.6.3.apk"
                }
              ]
            }
        """.trimIndent()

        val info = UpdateReleaseParser.parseLatestReleaseJson(json)
        assertEquals("v0.6.3", info.tagName)
        assertEquals("0.6.3", info.versionName)
        assertEquals("WikiEdge v0.6.3", info.title)
        assertEquals("https://github.com/NotDomino/wikiedge-android/releases/tag/v0.6.3", info.htmlUrl)

        val asset = info.apkAsset
        assertNotNull(asset)
        assertEquals("WikiEdge-v0.6.3.apk", asset!!.name)
        assertEquals(82967590L, asset.sizeBytes)
        assertEquals("11fa9e58093892de3c4b7e4f3bce8d2ff659b4c668693f7307d2e20e08a4c5b5", asset.sha256Hex)
        assertTrue(info.shortNotes.contains("• Manual update check: Check GitHub Releases from Vault."))
        assertFalse(info.shortNotes.contains("11fa9e58093892"))
    }

    @Test
    fun parseLatestReleaseJson_fallsBackToChecksumInBodyWhenDigestMissing() {
        val hash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val json = """
            {
              "tag_name": "v0.7.0",
              "name": "WikiEdge v0.7.0",
              "draft": false,
              "html_url": "https://github.com/NotDomino/wikiedge-android/releases/tag/v0.7.0",
              "body": "### What's New\n- Faster search\n\n---\n### SHA-256 Checksum\n```\n$hash  WikiEdge-v0.7.0.apk\n```",
              "assets": [
                {
                  "name": "WikiEdge-v0.7.0.apk",
                  "size": 80000000,
                  "browser_download_url": "https://github.com/NotDomino/wikiedge-android/releases/download/v0.7.0/WikiEdge-v0.7.0.apk"
                }
              ]
            }
        """.trimIndent()

        val info = UpdateReleaseParser.parseLatestReleaseJson(json)
        assertEquals(hash, info.apkAsset?.sha256Hex)
    }

    @Test
    fun parseLatestReleaseJson_rejectsNonGitHubAssetUrls() {
        val json = """
            {
              "tag_name": "v0.7.0",
              "name": "WikiEdge v0.7.0",
              "draft": false,
              "html_url": "https://evil.example.com/release",
              "body": "- Update",
              "assets": [
                {
                  "name": "WikiEdge-v0.7.0.apk",
                  "size": 80000000,
                  "browser_download_url": "https://evil.example.com/WikiEdge-v0.7.0.apk"
                }
              ]
            }
        """.trimIndent()

        val info = UpdateReleaseParser.parseLatestReleaseJson(json)
        assertEquals(UpdateReleaseParser.RELEASES_PAGE_URL, info.htmlUrl)
        assertNull(info.apkAsset)
    }

    @Test(expected = IllegalArgumentException::class)
    fun parseLatestReleaseJson_rejectsDraftRelease() {
        val json = """
            {
              "tag_name": "v0.9.0",
              "draft": true
            }
        """.trimIndent()
        UpdateReleaseParser.parseLatestReleaseJson(json)
    }
}
