package com.dom.wikiedge.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VaultPreferencesTest {

    @Test
    fun extractSafFileName_parsesTreeDocumentRawAndProviderUris() {
        assertEquals(
            "wikipedia_en_medicine_nopic_2026-01.zim",
            VaultPreferences.extractSafFileName(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix/document/" +
                    "primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix%2Fwikipedia_en_medicine_nopic_2026-01.zim"
            ),
        )
        assertEquals(
            "my file+v2.zim",
            VaultPreferences.extractSafFileName(
                "content://com.android.externalstorage.documents/document/1A2B-3C4D%3AKiwix%2Fmy%20file+v2.zim"
            ),
        )
        assertEquals(
            "wikimed.zim",
            VaultPreferences.extractSafFileName(
                "content://com.android.providers.downloads.documents/document/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2Fwikimed.zim"
            ),
        )
        assertEquals(
            "wikimed.zim",
            VaultPreferences.extractSafFileName("content://com.android.externalstorage.documents/document/primary%3Awikimed.zim"),
        )
        assertEquals(
            "wikimed.zim",
            VaultPreferences.extractSafFileName("content://org.kiwix.provider/files/wikimed.zim?mode=r"),
        )
        assertNull(
            VaultPreferences.extractSafFileName("/storage/emulated/0/Download/wikimed.zim")
        )
    }

    @Test
    fun removeDisabledZimIds_prunesPrimaryAlternateAndStaleSafUris() {
        val directPath = "/storage/emulated/0/Android/media/org.kiwix.kiwixmobile/Kiwix/wikipedia_en_medicine.zim"
        val staleSafTreeUri =
            "content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix/" +
                "document/primary%3AAndroid%2Fmedia%2Forg.kiwix.kiwixmobile%2FKiwix%2Fwikipedia_en_medicine.zim"
        val staleSafDocUri =
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FWIKIPEDIA_EN_MEDICINE.ZIM"
        val alternateOpaqueUri = "content://com.android.providers.downloads.documents/document/msf%3A9988"
        val otherDirectPath = "/storage/emulated/0/Download/wikipedia_en_all_mini.zim"
        val otherSafUri =
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2Fwikipedia_en_all_mini.zim"
        val sameNameOtherDirectPath = "/storage/emulated/0/Backup/wikipedia_en_medicine.zim"

        val currentIds = linkedSetOf(
            directPath,
            staleSafTreeUri,
            staleSafDocUri,
            alternateOpaqueUri,
            otherDirectPath,
            otherSafUri,
            sameNameOtherDirectPath,
        )

        val remaining = VaultPreferences.removeDisabledZimIds(
            currentIds = currentIds,
            zimId = directPath,
            name = "wikipedia_en_medicine.zim",
            alternateIds = listOf(alternateOpaqueUri),
        )

        assertEquals(
            setOf(otherDirectPath, otherSafUri, sameNameOtherDirectPath),
            remaining,
        )
    }

    @Test
    fun zimSignature_normalizesCaseAndRejectsInvalidSizeOrName() {
        assertEquals("wikimed.zim|1024", VaultPreferences.zimSignature("  WikiMed.ZIM ", 1024L))
        assertNull(VaultPreferences.zimSignature("wikimed.zim", 0L))
        assertNull(VaultPreferences.zimSignature("wikimed.zim", -1L))
        assertNull(VaultPreferences.zimSignature("   ", 1024L))
    }
}
