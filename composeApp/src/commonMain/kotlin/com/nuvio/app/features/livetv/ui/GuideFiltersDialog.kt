package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.features.livetv.model.GuideCoverageFilter
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.guideChannelLanguages
import com.nuvio.app.features.player.languageLabelResForCode
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_clear
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.livetv_guide_filter_all_languages
import nuvio.composeapp.generated.resources.livetv_guide_filter_all_listings
import nuvio.composeapp.generated.resources.livetv_guide_filter_coverage
import nuvio.composeapp.generated.resources.livetv_guide_filter_has_listings
import nuvio.composeapp.generated.resources.livetv_guide_filter_include_unknown
import nuvio.composeapp.generated.resources.livetv_guide_filter_language
import nuvio.composeapp.generated.resources.livetv_guide_filter_loading_languages
import nuvio.composeapp.generated.resources.livetv_guide_filter_no_listings
import nuvio.composeapp.generated.resources.livetv_guide_filter_placeholder
import nuvio.composeapp.generated.resources.livetv_guide_filters
import org.jetbrains.compose.resources.stringResource

internal data class GuideFilterSelection(
    val language: String? = null,
    val includeUnknown: Boolean = true,
    val coverage: GuideCoverageFilter = GuideCoverageFilter.ALL,
)

/** The guide's Channel filters, opened from the round filter button in its header. */
internal object LiveTvGuideFilters {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Kept until cleared and synced with the TV (same saved names as the TV's Channel filters). */
    val selection: StateFlow<GuideFilterSelection> = LiveTvPreferences.settings
        .map { it.guideFilterSelection() }
        .stateIn(scope, SharingStarted.Eagerly, LiveTvPreferences.settings.value.guideFilterSelection())

    fun apply(selection: GuideFilterSelection) {
        LiveTvPreferences.updateSettings {
            it.copy(
                guideFilterLanguage = selection.language.orEmpty(),
                guideFilterIncludeUnknown = selection.includeUnknown,
                guideFilterListings = when (selection.coverage) {
                    GuideCoverageFilter.ALL -> "ALL"
                    GuideCoverageFilter.HAS_LISTINGS -> "AVAILABLE"
                    GuideCoverageFilter.NO_LISTINGS -> "MISSING"
                    GuideCoverageFilter.PLACEHOLDER_ONLY -> "PLACEHOLDER"
                },
            )
        }
    }

    private fun LiveTvSettings.guideFilterSelection() = GuideFilterSelection(
        // The TV's "Unknown language only" has no phone version: shown as all languages here.
        language = guideFilterLanguage.takeIf { it.isNotEmpty() && it != "unknown" },
        includeUnknown = guideFilterIncludeUnknown,
        coverage = when (guideFilterListings) {
            "AVAILABLE" -> GuideCoverageFilter.HAS_LISTINGS
            "MISSING" -> GuideCoverageFilter.NO_LISTINGS
            "PLACEHOLDER" -> GuideCoverageFilter.PLACEHOLDER_ONLY
            else -> GuideCoverageFilter.ALL
        },
    )
}

/** Infer labels from source names, but only for channels already eligible in the Live TV UI. */
@Composable
internal fun rememberGuideChannelLanguages(
    rawChannels: List<LiveChannel>,
    state: LiveTvListState,
    enabled: Boolean = true,
): Map<String, Set<String>>? {
    var languages by remember(rawChannels, state.visible, state.sections) {
        mutableStateOf<Map<String, Set<String>>?>(null)
    }
    LaunchedEffect(rawChannels, state.visible, state.sections, enabled) {
        if (enabled && languages == null) {
            languages = withContext(Dispatchers.Default) {
                val originals = rawChannels.associateBy { it.key }
                (state.visible.asSequence() + state.sections.asSequence().flatMap { it.channels.asSequence() })
                    .distinctBy { it.key }.mapNotNull { channel ->
                        guideChannelLanguages(originals[channel.key] ?: channel)
                            .takeIf { it.isNotEmpty() }?.let { channel.key to it }
                    }.toMap()
            }
        }
    }
    return languages
}

@Composable
internal fun GuideFiltersDialog(languagesByKey: Map<String, Set<String>>?, onDismiss: () -> Unit) {
    val availableLanguages = remember(languagesByKey) { languagesByKey?.values?.flatten()?.toSet() }
    val selection by LiveTvGuideFilters.selection.collectAsStateWithLifecycle()
    var draft by remember(selection) { mutableStateOf(selection) }

    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.livetv_guide_filters)) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 390.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
        ) {
            Text(stringResource(Res.string.livetv_guide_filter_language), style = MaterialTheme.typography.titleSmall)
            DialogOption(
                text = stringResource(Res.string.livetv_guide_filter_all_languages),
                selected = draft.language == null,
                onClick = { draft = draft.copy(language = null) },
            )
            val options = availableLanguages.orEmpty() + setOfNotNull(draft.language)
            val labels = options.map { code -> code to (languageLabelResForCode(code)?.let { stringResource(it) } ?: code) }
            labels.sortedBy { it.second.lowercase() }.forEach { (code, label) ->
                DialogOption(text = label, selected = draft.language == code, onClick = { draft = draft.copy(language = code) })
            }
            if (availableLanguages == null) {
                Text(stringResource(Res.string.livetv_guide_filter_loading_languages), style = MaterialTheme.typography.bodySmall)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
            ) {
                Text(
                    stringResource(Res.string.livetv_guide_filter_include_unknown),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = draft.includeUnknown, onCheckedChange = { draft = draft.copy(includeUnknown = it) })
            }
            Text(stringResource(Res.string.livetv_guide_filter_coverage), style = MaterialTheme.typography.titleSmall)
            GuideCoverageFilter.entries.forEach { mode ->
                val label = when (mode) {
                    GuideCoverageFilter.ALL -> Res.string.livetv_guide_filter_all_listings
                    GuideCoverageFilter.HAS_LISTINGS -> Res.string.livetv_guide_filter_has_listings
                    GuideCoverageFilter.NO_LISTINGS -> Res.string.livetv_guide_filter_no_listings
                    GuideCoverageFilter.PLACEHOLDER_ONLY -> Res.string.livetv_guide_filter_placeholder
                }
                DialogOption(text = stringResource(label), selected = draft.coverage == mode, onClick = { draft = draft.copy(coverage = mode) })
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_clear), onClick = { draft = GuideFilterSelection() })
            DialogButton(text = stringResource(Res.string.action_done), onClick = {
                LiveTvGuideFilters.apply(draft)
                onDismiss()
            })
        }
    }
}
