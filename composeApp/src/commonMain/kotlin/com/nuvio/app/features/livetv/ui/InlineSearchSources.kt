package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.features.livetv.ondemand.VodKind
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.livetv_on_demand
import org.jetbrains.compose.resources.stringResource

/** Provider cards remain in the host grid; the other sections use their saved relative order. */
@Composable
internal fun InlineSearchSources(query: String, kind: VodKind, actions: OnDemandActions,
    sources: List<LiveTvSearchSource>, beforeProviders: Boolean) {
    val provider = sources.indexOf(LiveTvSearchSource.ON_DEMAND).takeIf { it >= 0 } ?: sources.size
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12)) {
        sources.forEachIndexed { index, source ->
            if (source != LiveTvSearchSource.ON_DEMAND && (index < provider) == beforeProviders) when (source) {
                LiveTvSearchSource.LIVE -> LiveTvSearchRow(query)
                LiveTvSearchSource.CATALOG -> OnDemandCatalogSearchRows(query, kind, actions)
                LiveTvSearchSource.ON_DEMAND -> Unit
            }
        }
        if (beforeProviders && provider < sources.size && provider > 0) {
            Text(stringResource(Res.string.livetv_on_demand), style = MaterialTheme.typography.titleMedium)
        }
    }
}
