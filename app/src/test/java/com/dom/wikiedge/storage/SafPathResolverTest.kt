package com.dom.wikiedge.storage

import com.dom.wikiedge.storage.SafPathResolver.VolumeRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafPathResolverTest {
    private val primary = "/storage/emulated/0"
    private val volumes = listOf(
        VolumeRoot(uuid = null, path = "/storage/emulated/0", isPrimary = true),
        VolumeRoot(uuid = "1A2B-3C4D", path = "/storage/1A2B-3C4D"),
        VolumeRoot(uuid = "ABCD-0001", path = "/mnt/media_rw/ABCD-0001"),
    )

    @Test
    fun primaryDocumentId_mapsToExternalStorageDirectory() {
        assertEquals(
            "/storage/emulated/0/Android/media/org.kiwix.kiwixmobile/Kiwix/wikipedia_en_all_mini_2026-09.zim",
            SafPathResolver.resolveDocumentId(
                "primary:Android/media/org.kiwix.kiwixmobile/Kiwix/wikipedia_en_all_mini_2026-09.zim", primary, volumes,
            ),
        )
        // No primary volume in the list -> fall back to primaryRoot.
        assertEquals("/sdcard0/x.zim", SafPathResolver.resolveDocumentId("primary:x.zim", "/sdcard0", emptyList()))
        assertEquals("/storage/emulated/0", SafPathResolver.resolveDocumentId("primary:", primary, volumes))
    }

    @Test
    fun uuidDocumentId_matchesVolumeByUuid_caseInsensitive_elseStorageUuid() {
        assertEquals("/storage/1A2B-3C4D/Kiwix/a.zim", SafPathResolver.resolveDocumentId("1a2b-3c4d:Kiwix/a.zim", primary, volumes))
        assertEquals("/mnt/media_rw/ABCD-0001/zim/b.zim", SafPathResolver.resolveDocumentId("ABCD-0001:zim/b.zim", primary, volumes))
        assertEquals("/storage/FFFF-0000/c.zim", SafPathResolver.resolveDocumentId("FFFF-0000:c.zim", primary, volumes))
    }

    @Test
    fun otherIdForms() {
        assertEquals("/storage/emulated/0/Documents/notes/m.litertlm", SafPathResolver.resolveDocumentId("home:notes/m.litertlm", primary, volumes))
        assertEquals("/storage/emulated/0/Download/m.litertlm", SafPathResolver.resolveDocumentId("raw:/storage/emulated/0/Download/m.litertlm", primary, volumes))
        assertNull(SafPathResolver.resolveDocumentId("msf:1234", primary, volumes))
        assertNull(SafPathResolver.resolveDocumentId("noColon", primary, volumes))
        assertNull(SafPathResolver.resolveDocumentId("primary:../../data/x", primary, volumes))
    }

    @Test
    fun documentUri_treeDocumentUri_andTreeUri() {
        val doc = "content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix%2Fwikimed%2B1.zim"
        assertEquals("primary:Android/media/org.kiwix.kiwixmobile/Kiwix/wikimed+1.zim", SafPathResolver.documentIdFromUri(doc))
        assertEquals(
            "/storage/emulated/0/Android/media/org.kiwix.kiwixmobile/Kiwix/wikimed+1.zim",
            SafPathResolver.resolveUri(doc, primary, volumes),
        )

        val treeDoc = "content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix" +
            "/document/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix%2Fwikipedia_en_all_mini_2026-09.zim"
        assertEquals(
            "/storage/emulated/0/Android/media/org.kiwix.kiwixmobile/Kiwix/wikipedia_en_all_mini_2026-09.zim",
            SafPathResolver.resolveUri(treeDoc, primary, volumes),
        )

        val tree = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AKiwix"
        assertEquals("/storage/1A2B-3C4D/Kiwix", SafPathResolver.resolveUri(tree, primary, volumes))

        val spaces = "content://com.android.externalstorage.documents/document/primary%3ADownload%2FWiki%20Edge%2Fm%C3%BC.litertlm"
        assertEquals("/storage/emulated/0/Download/Wiki Edge/mü.litertlm", SafPathResolver.resolveUri(spaces, primary, volumes))
    }

    @Test
    fun foreignAuthorities_areNotResolved() {
        assertNull(SafPathResolver.documentIdFromUri("content://com.android.providers.media.documents/document/document%3A42"))
        assertNull(SafPathResolver.documentIdFromUri("file:///sdcard/x.zim"))
        assertNull(SafPathResolver.resolveUri("content://com.android.providers.downloads.documents/document/msf%3A99", primary, volumes))
        assertEquals(
            "/storage/emulated/0/Download/x.zim",
            SafPathResolver.resolveUri(
                "content://com.android.providers.downloads.documents/document/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2Fx.zim",
                primary, volumes,
            ),
        )
    }

    @Test
    fun traversalInRootOrRawOutsideVolumes_isRejected() {
        // Traversal in volume root before ':' must be rejected.
        assertNull(SafPathResolver.resolveDocumentId("../data/user/0/com.dom.wikiedge:files/chat.json", primary, volumes))
        assertNull(SafPathResolver.resolveDocumentId("..:etc/passwd", primary, volumes))
        assertNull(SafPathResolver.resolveDocumentId("foo/bar:x.zim", primary, volumes))

        // raw: paths outside mounted volumes or with '..' must be rejected.
        assertNull(SafPathResolver.resolveDocumentId("raw:/data/user/0/com.dom.wikiedge/files/chat_history_v1.json", primary, volumes))
        assertNull(SafPathResolver.resolveDocumentId("raw:/proc/self/environ", primary, volumes))
        assertNull(SafPathResolver.resolveDocumentId("raw:/storage/emulated/0/../../etc/passwd", primary, volumes))
        assertNull(SafPathResolver.resolveDocumentId("raw:/storage/emulated/00/other.zim", primary, volumes))
    }

    @Test
    fun isPathWithinRoots_enforcesSegmentBoundariesAndForbiddenRoots() {
        val allowed = listOf("/storage/emulated/0", "/storage/1A2B-3C4D")
        val forbidden = listOf("/proc", "/sys", "/dev", "/data/user/0/com.dom.wikiedge")

        assertTrue(SafPathResolver.isPathWithinRoots("/storage/emulated/0/Download/model.litertlm", allowed, forbidden))
        assertTrue(SafPathResolver.isPathWithinRoots("/storage/1A2B-3C4D/Kiwix/wiki.zim", allowed, forbidden))

        // Prefix collision must not match (/storage/emulated/00 != /storage/emulated/0).
        assertFalse(SafPathResolver.isPathWithinRoots("/storage/emulated/00/model.litertlm", allowed, forbidden))
        assertFalse(SafPathResolver.isPathWithinRoots("/data/user/0/com.dom.wikiedge/files/chat.json", allowed, forbidden))
        assertFalse(SafPathResolver.isPathWithinRoots("/storage/emulated/0/../data/secret", allowed, forbidden))
    }
}
