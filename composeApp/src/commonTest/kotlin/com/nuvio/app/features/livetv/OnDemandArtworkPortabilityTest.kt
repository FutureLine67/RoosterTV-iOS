package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.*
import com.nuvio.app.features.livetv.sync.SyncPart
import com.nuvio.app.features.livetv.sync.SyncParts
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

class OnDemandArtworkPortabilityTest {
    private fun store() = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
    private fun bool(value: Boolean) = buildJsonObject { put("t", "b"); put("v", value) }
    private fun text(value: String) = buildJsonObject { put("t", "str"); put("v", value) }

    @Test fun artworkSelectionIsPortableLookWithoutInheritingLegacyAddonConsent() {
        val source = store()
        source.importFromSync(buildJsonObject { put(LiveTvKeys.onDemandAddonPosters, bool(true)) })
        assertEquals("TMDB", source.currentSettings().onDemandArtworkSource)
        source.updateSettings { it.copy(onDemandArtworkSource = "ADDONS") }
        assertEquals(SyncPart.LOOK, SyncParts.partOf(LiveTvKeys.onDemandArtworkSource))
        val portable = source.exportForSync()
        assertEquals(text("ADDONS"), portable[LiveTvKeys.onDemandArtworkSource])
        assertFalse(portable.containsKey(MobileSetupSettings.LAYOUT + LiveTvKeys.onDemandArtworkSource))
        val target = store().apply { importFromSync(portable) }
        assertEquals("ADDONS", target.currentSettings().onDemandArtworkSource)
        target.importFromSync(buildJsonObject { put(LiveTvKeys.onDemandAddonPosters, bool(false)) })
        assertEquals("ADDONS", target.currentSettings().onDemandArtworkSource, "Older clients do not reset the phone's explicit choice")
        val before = target.rawData.value
        assertFailsWith<IllegalArgumentException> {
            target.importFromSync(buildJsonObject { put(LiveTvKeys.onDemandArtworkSource, text("unknown")) })
        }
        assertEquals(before, target.rawData.value)
        target.importFromBackup(store().exportForBackup())
        assertEquals("TMDB", target.currentSettings().onDemandArtworkSource, "Deliberate backups include the untouched default")
    }
}
