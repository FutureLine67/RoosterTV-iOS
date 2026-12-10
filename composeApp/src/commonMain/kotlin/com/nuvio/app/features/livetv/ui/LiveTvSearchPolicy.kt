package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.model.LiveTvSettings

internal enum class LiveTvSearchOrigin { GLOBAL, GUIDE, ON_DEMAND }

internal enum class LiveTvSearchSource(val wire: String) {
    LIVE("live"), ON_DEMAND("ondemand"), CATALOG("catalog")
}

/** Brian's portable order: retain known entries once, append omitted sources in default order. */
internal fun parseLiveTvSearchOrder(raw: String?): List<LiveTvSearchSource> {
    val saved = raw.orEmpty().split(',').mapNotNull { value ->
        LiveTvSearchSource.entries.firstOrNull { it.wire == value.trim() }
    }.distinct()
    return saved + LiveTvSearchSource.entries.filter { it !in saved }
}

/** Search origins share policy, but feature availability is independent for Live and On Demand. */
internal fun liveTvSearchSources(settings: LiveTvSettings, origin: LiveTvSearchOrigin): List<LiveTvSearchSource> {
    val requested = when (origin) {
        LiveTvSearchOrigin.GLOBAL -> setOf(LiveTvSearchSource.LIVE, LiveTvSearchSource.CATALOG, LiveTvSearchSource.ON_DEMAND)
        LiveTvSearchOrigin.GUIDE -> buildSet {
            if (settings.guideSearchLive) add(LiveTvSearchSource.LIVE)
            if (settings.guideSearchCatalog) add(LiveTvSearchSource.CATALOG)
            if (settings.guideSearchOnDemand) add(LiveTvSearchSource.ON_DEMAND)
        }
        LiveTvSearchOrigin.ON_DEMAND -> buildSet {
            if (settings.onDemandSearchLive) add(LiveTvSearchSource.LIVE)
            if (settings.onDemandSearchCatalog) add(LiveTvSearchSource.CATALOG)
            if (settings.onDemandSearchOnDemand) add(LiveTvSearchSource.ON_DEMAND)
        }
    }.ifEmpty { LiveTvSearchSource.entries.toSet() }
    val enabled = requested.filter {
        when (it) {
            LiveTvSearchSource.LIVE -> settings.showInSidebar
            LiveTvSearchSource.ON_DEMAND -> settings.onDemandEnabled
            LiveTvSearchSource.CATALOG -> true
        }
    }.toSet().ifEmpty { setOf(LiveTvSearchSource.CATALOG) }
    return parseLiveTvSearchOrder(settings.searchOrder).filter { it in enabled }
}
