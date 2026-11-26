package app.margent.voicespike.pure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SupportTest {
    @Test
    fun matchesExactAndBareLanguageTags() {
        assertTrue(Support.matches("hu-HU", "hu-HU"))
        assertTrue(Support.matches("hu_hu", "hu-HU"))
        assertTrue(Support.matches("hu", "hu-HU"))
        assertTrue(Support.matches("en-US", "en"))
        assertFalse(Support.matches("en-GB", "en-US"))
        assertFalse(Support.matches("de-DE", "hu-HU"))
    }

    @Test
    fun onDeviceStatusPrefersInstalledOverPendingOverDownloadable() {
        val lists = SupportLists(
            installedOnDevice = listOf("en-US"),
            pendingOnDevice = listOf("hu-HU"),
            supportedOnDevice = listOf("en-US", "hu-HU", "de-DE"),
            online = listOf("en-US"),
        )
        assertEquals(OnDeviceStatus.INSTALLED, Support.onDevice(lists, "en-US"))
        assertEquals(OnDeviceStatus.PENDING, Support.onDevice(lists, "hu-HU"))
        assertEquals(OnDeviceStatus.DOWNLOADABLE, Support.onDevice(lists, "de-DE"))
        assertEquals(OnDeviceStatus.NONE, Support.onDevice(lists, "fr-FR"))
        assertTrue(Support.online(lists, "en-US"))
        assertFalse(Support.online(lists, "hu-HU"))
    }

    @Test
    fun formatMentionsOtherRegionsOnlyWhenNothingMatches() {
        val lists = SupportLists(emptyList(), emptyList(), listOf("en-GB", "en-IN"), emptyList())
        val line = Support.format("Svc", "en-US", lists)
        assertTrue("on-device none, online no" in line, line)
        assertTrue("other regions listed: en-GB, en-IN" in line, line)
    }
}
