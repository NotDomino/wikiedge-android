package com.dom.wikiedge.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZimCatalogTest {

    @Test
    fun allShelves_haveUniqueIdsAndEvergreenHttpsUrls() {
        val ids = ZimCatalog.ALL_SHELVES.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ZimCatalog.ALL_SHELVES.size >= 6)

        for (shelf in ZimCatalog.ALL_SHELVES) {
            assertTrue("Expected https URL for ${shelf.id}", shelf.browseUrl.startsWith("https://library.kiwix.org/"))
            // Must never hardcode dated .zim filenames that 404 on monthly rotations
            assertFalse("Avoid hardcoded .zim file URL in ${shelf.id}", shelf.browseUrl.endsWith(".zim"))
            assertTrue(shelf.title.isNotBlank())
            assertTrue(shelf.description.isNotBlank())
            assertTrue(shelf.downloadTip.isNotBlank())
        }
    }

    @Test
    fun catalog_includesQuickStarterAndDiverseKnowledgeBanks() {
        val ids = ZimCatalog.ALL_SHELVES.map { it.id }.toSet()
        assertTrue(ZimCatalog.ALL_SHELVES.any { it.isQuickStarter })
        assertTrue("wikimed" in ids)
        assertTrue("wikipedia-en" in ids)
        assertTrue("ifixit" in ids)
        assertTrue("wikivoyage" in ids)
        assertTrue("stack-exchange" in ids)
        assertTrue("gutenberg" in ids)
        assertTrue(ZimCatalog.KIWIX_LIBRARY_ALL_URL.startsWith("https://library.kiwix.org/"))
        assertTrue(ZimCatalog.KIWIX_FDROID_URL.startsWith("https://f-droid.org/"))
    }
}
