package com.nuvio.app.features.livetv.data

import com.nuvio.app.features.livetv.model.EpgAssignment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class GuideIdsMigrationTest {
    @Test
    fun builtInIdsUseTheTvSha1Convention() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", GuideIds.sha1Hex("abc"))
        assertEquals("auto_a9993e364706816a", GuideIds.builtIn("abc"))
        assertNotEquals(GuideIds.oldBuiltIn("abc"), GuideIds.builtIn("abc"))
    }

    @Test
    fun oldManualAssignmentsAreAliasedWithoutRewritingSavedData() {
        val store = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
        val url = "https://example.com/guide.xml"
        val key = "playlist:channel"
        val oldId = GuideIds.oldBuiltIn(url)
        val currentId = GuideIds.builtIn(url)
        val assignment = EpgAssignment(oldId, "channel.xmltv")
        store.setEpgOverride(key, assignment)

        store.setGuideIdAliases(mapOf(oldId to currentId))

        assertEquals(EpgAssignment(currentId, "channel.xmltv"), store.currentUserState().epgOverrides[key])
        val saved = LiveTvCodec.decodeStringMap((store.rawData.value[LiveTvKeys.epgOverrides] as PrefValue.Str).value)
        assertEquals(oldId + LiveTvKeys.EPG_SEP + "channel.xmltv", saved[key])
    }
}
