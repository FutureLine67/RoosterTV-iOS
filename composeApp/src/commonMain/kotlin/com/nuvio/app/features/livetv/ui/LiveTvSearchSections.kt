package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.livetv.model.LiveTvSettings

/** Adds IPTV sections around the host's existing catalog block, without replacing its search. */
internal fun LazyListScope.liveTvSearchSections(query: String, settings: LiveTvSettings, beforeCatalog: Boolean) {
    val sources = liveTvSearchSources(settings, LiveTvSearchOrigin.GLOBAL)
    val catalog = sources.indexOf(LiveTvSearchSource.CATALOG).takeIf { it >= 0 } ?: sources.size
    sources.forEachIndexed { index, source ->
        if ((index < catalog) == beforeCatalog) when (source) {
            LiveTvSearchSource.LIVE -> item(key = "live_tv_search_row") {
                LiveTvSearchRow(query = query, modifier = Modifier.padding(bottom = 12.dp))
            }
            LiveTvSearchSource.ON_DEMAND -> if (settings.vodCatalog || com.nuvio.app.core.build.AppFeaturePolicy.sourceLibraryOnly) item(key = "on_demand_search_rows") { OnDemandSearchRows(query = query) }
            LiveTvSearchSource.CATALOG -> Unit
        }
    }
}
