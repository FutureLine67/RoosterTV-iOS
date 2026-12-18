package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.*
import com.nuvio.app.features.livetv.sync.SyncPart
import com.nuvio.app.features.livetv.sync.SyncParts
import kotlin.test.*

class OnDemandTidyBackupTest {
    private fun store() = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }

    @Test fun tidyChoicesUseTheProfileAndSyncWithFavoritesEvenWhenLookIsOff() {
        val source = store()
        source.setVodTidy(true)
        source.setVodTidyHidden(setOf("part:directors"))
        source.hideVodOnHome("movie:playlist:one")
        source.onProfileChanged(2)
        source.setVodTidy(false)
        source.setVodTidyHidden(setOf("part:genres"))
        source.hideVodOnHome("series:playlist:two")
        val oldLook = SyncParts.isOn(SyncPart.LOOK)
        val oldFavorites = SyncParts.isOn(SyncPart.FAVORITES)
        try {
            SyncParts.set(SyncPart.LOOK, false)
            SyncParts.set(SyncPart.FAVORITES, true)
            for (key in listOf(LiveTvKeys.vodTidy, LiveTvKeys.vodTidyHidden, LiveTvKeys.vodHiddenHome,
                LiveTvKeys.vodTidy + "_p2", LiveTvKeys.vodHiddenHome + "_p2"))
                assertEquals(SyncPart.FAVORITES, SyncParts.partOf(key))
            val target = store()
            target.importFromSync(SyncParts.strip(source.exportForSync()))
            assertTrue(target.currentUserState().vodTidy)
            assertEquals(setOf("part:directors"), target.currentUserState().vodTidyHidden)
            assertEquals(setOf("movie:playlist:one"), target.currentUserState().vodHiddenHome)
            target.onProfileChanged(2)
            assertFalse(target.currentUserState().vodTidy)
            assertEquals(setOf("part:genres"), target.currentUserState().vodTidyHidden)
            // Profile 2 was seeded from profile 1 before adding its own removal.
            assertEquals(setOf("movie:playlist:one", "series:playlist:two"), target.currentUserState().vodHiddenHome)
        } finally {
            SyncParts.set(SyncPart.LOOK, oldLook)
            SyncParts.set(SyncPart.FAVORITES, oldFavorites)
        }
    }

    @Test fun matchedProfilesReadAndEditTheSameTidyChoices() {
        val phone = store()
        phone.edit { it[LiveTvKeys.profileMatch] = PrefValue.StringSet(setOf("1,2")) }
        phone.onProfileChanged(2)
        phone.setVodTidy(true)
        phone.setVodTidyHidden(setOf("part:top"))
        phone.hideVodOnHome("movie:playlist:matched")
        phone.onProfileChanged(1)
        assertTrue(phone.currentUserState().vodTidy)
        assertEquals(setOf("part:top"), phone.currentUserState().vodTidyHidden)
        assertEquals(setOf("movie:playlist:matched"), phone.currentUserState().vodHiddenHome)
        assertFalse(phone.rawData.value.containsKey(LiveTvKeys.vodTidy + "_p2"))
        assertFalse(phone.rawData.value.containsKey(LiveTvKeys.vodHiddenHome + "_p2"))
        phone.setVodTidy(false)
        phone.onProfileChanged(2)
        assertFalse(phone.currentUserState().vodTidy)
    }
}
