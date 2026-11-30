package com.dom.wikiedge.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ScanCacheTest {
    @Test
    fun roundTrip_keepsAllFields() {
        val zims = listOf(
            DiscoveredZim("/k/wikimed.zim", "wikimed.zim", 999L, "/k/wikimed.zim", true, StorageOrigin.ALL_FILES, "WikiMed", "Kiwix library", 42L),
            DiscoveredZim("content://x", "w.zim", -1L, "content://x", false, StorageOrigin.SAF_TREE, "Wikipedia", "Internal / Kiwix"),
        )
        val models = listOf(
            DiscoveredModel("/d/m.litertlm", "m.litertlm", 3_660_000_000L, "/d/m.litertlm", true, StorageOrigin.ALL_FILES, "Download", 7L),
            DiscoveredModel("/d/g.task", "g.task", 5L, "/d/g.task", true, StorageOrigin.ALL_FILES, "Download", supported = false),
        )
        val snap = ScanCache.decode(ScanCache.encode(zims, models, 1234L))!!
        assertEquals(zims, snap.zims)
        assertEquals(models, snap.models)
        assertEquals(1234L, snap.savedAtMillis)
        assertFalse(snap.models[1].supported)
    }

    @Test
    fun corruptOrMissing_returnsNull() {
        assertNull(ScanCache.decode(null))
        assertNull(ScanCache.decode(""))
        assertNull(ScanCache.decode("{not json"))
        assertNull(ScanCache.decode("""{"v":99,"zims":[],"models":[]}"""))
    }
}
