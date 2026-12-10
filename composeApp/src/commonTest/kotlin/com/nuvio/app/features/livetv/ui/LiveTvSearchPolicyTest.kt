package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.data.*
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.sync.SyncPart
import com.nuvio.app.features.livetv.sync.SyncParts
import kotlin.test.*

class LiveTvSearchPolicyTest {
    private val live = LiveTvSearchSource.LIVE
    private val vod = LiveTvSearchSource.ON_DEMAND
    private val catalog = LiveTvSearchSource.CATALOG

    @Test fun unknownDuplicateAndMissingOrderEntriesCannotLoseASection() {
        assertEquals(listOf(catalog, live, vod), parseLiveTvSearchOrder(" catalog,unknown,live,catalog,"))
        assertEquals(listOf(live, vod, catalog), parseLiveTvSearchOrder(null))
    }

    @Test fun hidingLiveTvNeverHidesEnabledProviderMoviesFromGlobalSearch() {
        val settings = LiveTvSettings(showInSidebar = false, onDemandEnabled = true, searchOrder = "catalog,ondemand,live")
        assertEquals(listOf(catalog, vod), liveTvSearchSources(settings, LiveTvSearchOrigin.GLOBAL))
        assertEquals(listOf(catalog), liveTvSearchSources(settings.copy(onDemandEnabled = false), LiveTvSearchOrigin.GLOBAL))
    }

    @Test fun eachInlineOriginKeepsItsOwnDefaultAndFlags() {
        val settings = LiveTvSettings(showInSidebar = true, onDemandEnabled = true)
        assertEquals(listOf(live), liveTvSearchSources(settings, LiveTvSearchOrigin.GUIDE))
        assertEquals(listOf(vod), liveTvSearchSources(settings, LiveTvSearchOrigin.ON_DEMAND))
        assertEquals(listOf(live, catalog), liveTvSearchSources(settings.copy(guideSearchCatalog = true), LiveTvSearchOrigin.GUIDE))
        assertEquals(listOf(vod, catalog), liveTvSearchSources(settings.copy(onDemandSearchCatalog = true), LiveTvSearchOrigin.ON_DEMAND))
    }

    @Test fun allDisabledSavedFlagsFallbackWithoutResurrectingDisabledFeatures() {
        val settings = LiveTvSettings(showInSidebar = false, onDemandEnabled = false, guideSearchLive = false,
            guideSearchCatalog = false, guideSearchOnDemand = false, onDemandSearchLive = false,
            onDemandSearchCatalog = false, onDemandSearchOnDemand = false)
        for (origin in LiveTvSearchOrigin.entries) assertEquals(listOf(catalog), liveTvSearchSources(settings, origin))
    }

    @Test fun aSourceSelectionAndOrderSurvivePortableBackupWithLookDisabled() {
        val source = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
        source.updateSettings { it.copy(searchOrder = "catalog,ondemand,live", guideSearchCatalog = true,
            guideSearchLive = false, guideSearchOnDemand = true, onDemandEnabled = true) }
        val oldLook = SyncParts.isOn(SyncPart.LOOK)
        val oldBehavior = SyncParts.isOn(SyncPart.BEHAVIOR)
        try {
            SyncParts.set(SyncPart.LOOK, false); SyncParts.set(SyncPart.BEHAVIOR, true)
            val target = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
            target.importFromSync(SyncParts.strip(source.exportForSync()))
            assertEquals(listOf(catalog, vod), liveTvSearchSources(target.currentSettings(), LiveTvSearchOrigin.GUIDE))
        } finally { SyncParts.set(SyncPart.LOOK, oldLook); SyncParts.set(SyncPart.BEHAVIOR, oldBehavior) }
    }
}
