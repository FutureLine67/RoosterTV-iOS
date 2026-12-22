package com.nuvio.app.features.livetv.ui

import nuvio.composeapp.generated.resources.livetv_guide_filtered
import com.nuvio.app.features.player.languageLabelResForCode
import androidx.compose.material.icons.outlined.FilterAlt
import com.nuvio.app.features.livetv.record.matchesGuideAiring
import com.nuvio.app.features.livetv.record.optionalGuideDetails
import com.nuvio.app.features.livetv.model.descriptionText
import com.nuvio.app.features.livetv.model.subTitle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioProgressBar
import nuvio.composeapp.generated.resources.livetv_search_hint
import nuvio.composeapp.generated.resources.livetv_guide_search_channels
import nuvio.composeapp.generated.resources.livetv_guide_search_shows
import nuvio.composeapp.generated.resources.livetv_guide_search_type_more
import nuvio.composeapp.generated.resources.livetv_guide_search_no_shows
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.model.ChannelGroup
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.data.CatchupUrlBuilder
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.model.GuideCoverage
import com.nuvio.app.features.livetv.model.GuideCoverageFilter
import com.nuvio.app.features.livetv.model.guideCoverage
import com.nuvio.app.features.livetv.model.isGuidePlaceholder
import com.nuvio.app.features.livetv.player.LiveTvCatchup
import com.nuvio.app.features.livetv.record.LiveTvRecordingScheduler
import com.nuvio.app.features.livetv.record.RecordingRules
import com.nuvio.app.features.livetv.reminders.LiveTvReminders
import com.nuvio.app.features.livetv.calendar.CalendarRepository
import com.nuvio.app.features.livetv.calendar.CalendarSources
import com.nuvio.app.features.livetv.model.Reminder
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.CancellationException
import com.nuvio.app.features.livetv.sports.SportsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.livetv_guide_check_action
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.livetv_guide
import nuvio.composeapp.generated.resources.livetv_guide_all
import nuvio.composeapp.generated.resources.livetv_guide_event_estimated_end
import nuvio.composeapp.generated.resources.livetv_guide_event_schedule
import nuvio.composeapp.generated.resources.livetv_guide_filter_empty
import nuvio.composeapp.generated.resources.livetv_guide_filter_guide_unavailable
import nuvio.composeapp.generated.resources.livetv_guide_filter_loading_guide
import nuvio.composeapp.generated.resources.livetv_guide_filter_loading_languages
import nuvio.composeapp.generated.resources.livetv_guide_filters
import nuvio.composeapp.generated.resources.livetv_guide_no_info
import nuvio.composeapp.generated.resources.livetv_guide_now
import nuvio.composeapp.generated.resources.livetv_rec_cancel
import nuvio.composeapp.generated.resources.livetv_rec_record
import nuvio.composeapp.generated.resources.livetv_rec_series
import nuvio.composeapp.generated.resources.livetv_rec_series_new_only
import nuvio.composeapp.generated.resources.livetv_replay
import nuvio.composeapp.generated.resources.livetv_remind_me
import nuvio.composeapp.generated.resources.livetv_find_in_nuvio
import nuvio.composeapp.generated.resources.livetv_find_in_nuvio_finding
import nuvio.composeapp.generated.resources.livetv_find_in_nuvio_pick
import nuvio.composeapp.generated.resources.livetv_reminder_set
import nuvio.composeapp.generated.resources.livetv_watch_from_start
import org.jetbrains.compose.resources.stringResource

private val ChannelColumnWidth = 92.dp
private val RowHeight = 64.dp
private val RowGap = 6.dp
private val HourWidth = 240.dp
private const val HOUR_MS = 60L * 60L * 1000L
private const val SLOT_MS = 30L * 60L * 1000L

/**
 * The TV guide: a time grid, channels down the side, hours across. Tap a show for its details,
 * a channel's logo to play it; "Now" jumps the grid back to the current time.
 */
@Composable
fun LiveTvGuideScreen(
    onBack: () -> Unit,
    onPlayChannel: (LiveChannel, nowTitle: String?) -> Unit,
    modifier: Modifier = Modifier,
    /** Replay a show from the provider's catch-up (a past show, or the one on now from its start). */
    onPlayCatchup: (LiveChannel, EpgProgram) -> Unit = { _, _ -> },
    /** Find in Nuvio: the show's movie or series page ("movie"/"series", TMDB id, name). */
    onOpenTitle: ((type: String, tmdbId: Int, title: String) -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    val state by remember {
        LiveTvRepository.ensureLoaded()
        LiveTvViewState.list
    }.collectAsStateWithLifecycle()
    val generation by LiveTvRepository.guideGeneration.collectAsStateWithLifecycle()
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val now by produceState(LiveTvClock.nowMs()) {
        while (true) { value = LiveTvClock.nowMs(); delay(30_000) }
    }
    val playlists by LiveTvPreferences.playlists.collectAsStateWithLifecycle()
    val renameSources = remember(playlists) { playlists.associateBy { it.id } }
    val savedPlaylist by PlaylistFilter.selected.collectAsStateWithLifecycle()
    val allSections = state.sections.filter { it.channels.isNotEmpty() }
    val playlistChoices = remember(allSections, playlists) {
        playlists.mapNotNull { p ->
            val n = allSections.count { it.group.sourceId == p.id }
            if (n > 0) PlaylistChoice(p.id, p.name, if (n == 1) "1 group" else "$n groups") else null
        }
    }
    val playlistId = PlaylistFilter.effective(savedPlaylist, playlistChoices.map { it.id })
    // Playlists with nothing in the guide because they're hidden: shown dimmed in the menu (not ones whose groups are only locked).
    val hiddenPlaylists = rememberHiddenPlaylists(playlists, remember(state.sections) { state.sections.mapNotNullTo(HashSet()) { it.group.sourceId } })
    val sections = if (playlistId == null) allSections else allSections.filter { it.group.sourceId == null || it.group.sourceId == playlistId }
    // Saved, so backing out of a channel returns to the same group and spot in the guide.
    var selectedGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = sections.firstOrNull { it.group.id == selectedGroupId } ?: sections.firstOrNull()
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    // Back from search: closes it, back to the group you were in (not out of Live TV).
    com.nuvio.app.core.ui.PlatformBackHandler(enabled = searching) { searching = false; query = "" }
    val playlistChannels = state.visible.filter { playlistId == null || it.sourceId == playlistId }
    // Search: channels by name, or every airing of a show in the guide.
    var searchShows by rememberSaveable { mutableStateOf(false) }
    val eligibleChannels = when {
        searching && query.isNotBlank() -> remember(playlistChannels, query) { LiveTvViewState.search(playlistChannels, query) }
        selectedGroupId == ChannelGroup.ALL -> remember(state, playlistChannels) { state.guideRows(playlistChannels) }
        else -> selected?.channels.orEmpty()
    }

    var showFilters by rememberSaveable { mutableStateOf(false) }
    val filterSelection by LiveTvGuideFilters.selection.collectAsStateWithLifecycle()
    val (language, includeUnknown, coverageFilter) = filterSelection
    val languageActive = language != null || !includeUnknown
    val coverageActive = coverageFilter != GuideCoverageFilter.ALL
    val rawChannels by LiveTvRepository.channels.collectAsStateWithLifecycle()
    val languagesByKey = rememberGuideChannelLanguages(rawChannels, state, enabled = showFilters || languageActive)
    val languageChannels = remember(eligibleChannels, languagesByKey, language, includeUnknown) {
        if (!languageActive) eligibleChannels else languagesByKey?.let { known ->
            eligibleChannels.filter { channel ->
                val labels = known[channel.key]
                if (labels == null) includeUnknown else language == null || language in labels
            }
        }.orEmpty()
    }

    // The grid goes back as far as the "Guide hours back" setting (so catch-up shows can be
    // picked from it) and 24 hours ahead of now.
    val pastHours = settings.epgPastHours.coerceAtLeast(1)
    val gridStart = remember(now / HOUR_MS, pastHours) { (now / SLOT_MS) * SLOT_MS - pastHours * HOUR_MS }
    val gridEnd = (now / SLOT_MS) * SLOT_MS + 24 * HOUR_MS
    val listState = rememberLazyListState()
    val hScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val connectController = com.nuvio.app.connect.LocalConnectController.current
    val density = LocalDensity.current

    // Coverage only needs a classification per channel. Read a bounded batch at a time
    // instead of retaining a day of programmes for every channel in a large playlist.
    val coverageStart = remember(gridEnd, coverageActive) { now }
    val status by LiveTvRepository.status.collectAsStateWithLifecycle()
    val canCheckCoverage = coverageActive && status.loadedOnce && !status.loading
    var coverageByKey by remember(canCheckCoverage, languageChannels, rawChannels, generation, coverageStart) {
        mutableStateOf<Map<String, GuideCoverage>?>(null)
    }
    var guideReadFailed by remember(canCheckCoverage, languageChannels, rawChannels, generation, coverageStart) {
        mutableStateOf(false)
    }
    LaunchedEffect(canCheckCoverage, languageChannels, rawChannels, generation, coverageStart) {
        if (canCheckCoverage) {
            try {
                coverageByKey = withContext(Dispatchers.Default) {
                    val originals = rawChannels.associateBy { it.key }
                    val end = coverageStart + 24 * HOUR_MS
                    val coverage = HashMap<String, GuideCoverage>(languageChannels.size)
                    for (batch in languageChannels.chunked(150)) {
                        val listings = LiveTvRepository.guideCoverageListings(batch.map { it.key }, coverageStart, end)
                        for (channel in batch) {
                            coverage[channel.key] = guideCoverage(
                                originals[channel.key] ?: channel, listings[channel.key].orEmpty(), coverageStart, end,
                            )
                        }
                    }
                    coverage
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                guideReadFailed = true
            }
        }
    }
    val channels = remember(languageChannels, coverageByKey, coverageFilter) {
        val desired = coverageFilter.coverage
        if (desired == null) languageChannels else coverageByKey?.let { coverage ->
            languageChannels.filter { coverage[it.key] == desired }
        }.orEmpty()
    }

    var cachedPrograms by remember { mutableStateOf<Map<String, List<EpgProgram>>>(emptyMap()) }
    var guideReadComplete by remember(channels, generation, gridStart) { mutableStateOf(false) }
    var archivePrograms by remember(channels, generation, gridStart) {
        mutableStateOf<Map<String, List<EpgProgram>>>(emptyMap())
    }
    val programs = remember(cachedPrograms, archivePrograms) {
        if (archivePrograms.isEmpty()) cachedPrograms else cachedPrograms.toMutableMap().apply {
            archivePrograms.forEach { (key, rows) -> this[key] = mergeGuideArchiveRows(this[key].orEmpty(), rows) }
        }
    }
    LaunchedEffect(channels, generation, gridStart) {
        val keys = channels.map { it.key }
        // The visible group in chunks, so a big group fills in as it's read.
        val out = HashMap<String, List<EpgProgram>>()
        keys.chunked(150).forEach { part ->
            out += LiveTvRepository.programsIn(part, gridStart, gridEnd)
            cachedPrograms = HashMap(out)
        }
        cachedPrograms = out
        guideReadComplete = true
    }
    // Derived entries stay outside the provider cache and the guide coverage filters.
    val sportsEvents by SportsRepository.events.collectAsStateWithLifecycle()
    val sportsMatches by SportsRepository.matches.collectAsStateWithLifecycle()
    val userState by LiveTvPreferences.userState.collectAsStateWithLifecycle()
    val manualAssignments = userState.epgOverrides.keys
    val playlistUpdated = remember(playlists) { playlists.associate { it.id to it.lastUpdatedMs } }
    var scheduledPrograms by remember(channels, rawChannels, manualAssignments, playlistUpdated, generation) {
        mutableStateOf<Map<String, EpgProgram>>(emptyMap())
    }
    LaunchedEffect(channels, rawChannels, sportsEvents, sportsMatches, manualAssignments, playlistUpdated, generation, now / SLOT_MS) {
        scheduledPrograms = try {
            withContext(Dispatchers.Default) {
                val rawByKey = rawChannels.associateBy { it.key }
                val guideChannels = channels.map { rawByKey[it.key] ?: it }
                val candidates = EventGuidePrograms.forGuide(
                    guideChannels, sportsEvents, sportsMatches, manualAssignments, now, playlistUpdated,
                )
                val candidateChannels = guideChannels.filter { it.key in candidates }
                buildMap {
                    for (batch in candidateChannels.chunked(150)) {
                        val events = batch.map { candidates.getValue(it.key) }
                        // The grid's light read omits descriptions. Check the full stored rows
                        // before replacing a channel-name block that could be a real listing.
                        val listings = LiveTvRepository.guideCoverageListings(
                            batch.map { it.key }, events.minOf { it.startMs }, events.maxOf { it.stopMs },
                        )
                        for ((index, channel) in batch.withIndex()) {
                            val event = events[index]
                            val hasListing = listings[channel.key].orEmpty().any {
                                it.startMs < event.stopMs && it.stopMs > event.startMs && !isGuidePlaceholder(it, channel)
                            }
                            if (!hasListing) put(channel.key, event)
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyMap()
        }
    }
    var detail by remember { mutableStateOf<Pair<LiveChannel, EpgProgram>?>(null) }
    var stationToCheck by remember { mutableStateOf<LiveChannel?>(null) }
    LaunchedEffect(scheduledPrograms, programs, guideReadComplete, now) {
        val (channel, open) = detail ?: return@LaunchedEffect
        if (open.eventScheduleEstimatedEnd != null &&
            (!guideReadComplete || open.stopMs <= now || scheduledPrograms[channel.key] != open ||
                open !in EventGuidePrograms.merge(channel, programs[channel.key].orEmpty(), open))
        ) detail = null
    }

    fun pxPerMs(): Float = with(density) { HourWidth.toPx() } / HOUR_MS
    fun jumpToNow() {
        scope.launch {
            val target = ((now - gridStart - 15 * 60_000L).coerceAtLeast(0) * pxPerMs()).toInt()
            hScroll.animateScrollTo(target)
        }
    }
    // Jump to now only on first open; coming back from a channel keeps the guide where it was.
    var jumpedToNow by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!jumpedToNow) { jumpedToNow = true; jumpToNow() } }

    val channelsByKey = remember(channels) { channels.associateBy { it.key } }
    LaunchedEffect(channels, gridStart, generation, now / HOUR_MS) {
        snapshotFlow {
            val rows = listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
            val offset = (hScroll.value / pxPerMs()).toLong()
            val width = (listState.layoutInfo.viewportSize.width - with(density) { ChannelColumnWidth.toPx() }).coerceAtLeast(0f)
            Triple(rows, (gridStart + offset) to minOf(gridEnd, gridStart + offset + (width / pxPerMs()).toLong()),
                hScroll.isScrollInProgress || listState.isScrollInProgress || !jumpedToNow)
        }.distinctUntilChanged().collectLatest { (keys, window, moving) ->
            if (moving || window.first >= minOf(window.second, LiveTvClock.nowMs())) return@collectLatest
            val visible = keys.mapNotNull { channelsByKey[it] }
            // Render the existing cache first. Only missing historical data of on-screen rows uses the portal API.
            val cached = LiveTvRepository.programsIn(keys, window.first, window.second)
            for (channel in visible.filter { it.stalker != null }) {
                val rows = cached[channel.key].orEmpty()
                val current = LiveTvRepository.channels.value.firstOrNull { it.key == channel.key }
                if (rows.isNotEmpty() && current?.stalker?.sourceIdentity == channel.stalker?.sourceIdentity && LiveTvRepository.isCurrentStalkerChannel(channel)) {
                    archivePrograms = archivePrograms + (channel.key to mergeGuideArchiveRows(archivePrograms[channel.key].orEmpty(), rows))
                }
            }
            val needed = archiveChannelsForViewport(visible, window.first, window.second, LiveTvClock.nowMs(), cached)
            for (channel in needed) {
                val history = LiveTvRepository.channelSchedule(channel.key, window.first, window.second)
                val current = LiveTvRepository.channels.value.firstOrNull { it.key == channel.key }
                if (current?.stalker?.sourceIdentity == channel.stalker?.sourceIdentity && LiveTvRepository.isCurrentStalkerChannel(channel)) {
                    archivePrograms = archivePrograms + (channel.key to mergeGuideArchiveRows(archivePrograms[channel.key].orEmpty(), history))
                    detail?.takeIf { it.first.key == channel.key }?.let { open ->
                        history.firstOrNull { it.startMs == open.second.startMs }?.let { detail = channel to it }
                    }
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxSize().background(tokens.colors.background).statusBarsPadding().liveTvSideInsets()) {
        NuvioScreenHeader(
            title = stringResource(Res.string.livetv_guide),
            includeStatusBarPadding = false,
            onBack = onBack,
            modifier = Modifier.padding(horizontal = NuvioTokens.Space.s8),
            actions = {
                GuideRoundButton(
                    icon = if (searching) Icons.Filled.Close else Icons.Filled.Search,
                    description = stringResource(Res.string.livetv_search_hint),
                    onClick = { searching = !searching; if (!searching) query = "" },
                )
                Spacer(Modifier.width(NuvioTokens.Space.s8))
                GuideRoundButton(
                    icon = Icons.Filled.Tune,
                    description = stringResource(Res.string.livetv_guide_filters),
                    onClick = { showFilters = true },
                    active = languageActive || coverageActive,
                )
                Spacer(Modifier.width(NuvioTokens.Space.s8))
                GuideRoundButton(icon = Icons.Filled.Schedule, description = stringResource(Res.string.livetv_guide_now), onClick = ::jumpToNow)
                if (connectController != null) {
                    Spacer(Modifier.width(NuvioTokens.Space.s8))
                    GuideRoundButton(
                        icon = Icons.Filled.Share,
                        description = "Rooster TV",
                        onClick = {
                            connectController.openHost()
                            scope.launch { connectController.loadDevices() }
                        },
                    )
                }
            },
        )
        AnimatedVisibility(visible = searching) {
            NuvioInputField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(Res.string.livetv_search_hint),
                modifier = Modifier.padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s4),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s6),
            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        ) {
            val searchingNow = searching && query.isNotBlank()
            if (searching) {
                SearchPill(stringResource(Res.string.livetv_guide_search_channels), selected = !searchShows) { searchShows = false }
                SearchPill(stringResource(Res.string.livetv_guide_search_shows), selected = searchShows) { searchShows = true }
            }
            // Channel filters on: a small tag first (tap to change them), so filtered-out channels don't look missing.
            if (!searching && (languageActive || coverageActive)) {
                val tagText = if (!coverageActive && language != null) languageLabelResForCode(language)?.let { stringResource(it) } ?: language
                    else stringResource(Res.string.livetv_guide_filtered)
                GuideFilteredTag(tagText) { showFilters = true }
            }
            if (!searching) sections.forEach { s ->
                GroupPill(s.group, selected = !searchingNow && selected?.group?.id == s.group.id && selectedGroupId != ChannelGroup.ALL) {
                    selectedGroupId = s.group.id; searching = false; query = ""
                }
            }
            if (!searching) GroupPill(
                ChannelGroup(ChannelGroup.ALL, stringResource(Res.string.livetv_guide_all), 0, special = true),
                selected = !searchingNow && selectedGroupId == ChannelGroup.ALL,
            ) { selectedGroupId = ChannelGroup.ALL; searching = false; query = "" }
        }
        if (searching && searchShows) {
            GuideShowResults(
                query = query,
                channels = playlistChannels,
                fromMs = gridStart,
                toMs = now + settings.epgFutureDays.coerceAtLeast(1) * 24 * HOUR_MS,
                generation = generation,
                now = now,
                onOpen = { channel, program -> detail = channel to program },
            )
        } else {
        // Time ruler, with the playlist menu in the corner above the channel column.
        Row(modifier = Modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.width(ChannelColumnWidth).padding(start = NuvioTokens.Space.s8, end = NuvioTokens.Space.s4)) {
                PlaylistDropdown(
                    choices = playlistChoices,
                    selectedId = playlistId,
                    allDetail = allSections.count { it.group.sourceId != null }.let { if (it == 1) "1 group" else "$it groups" },
                    onSelect = PlaylistFilter::select,
                    compact = true,
                    hidden = hiddenPlaylists,
                    onRename = { choice, name ->
                        val expected = renameSources[choice.id]?.takeIf { it.name == choice.name }
                        expected != null && LiveTvRepository.renamePlaylist(expected, name)
                    },
                )
            }
            Box(modifier = Modifier.weight(1f).fillMaxHeight().horizontalScroll(hScroll, enabled = false)) {
                Row(modifier = Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                    var t = gridStart
                    while (t < gridEnd) {
                        val current = now >= t && now < t + SLOT_MS
                        Text(
                            text = formatClock(t),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (current) tokens.colors.textPrimary else tokens.colors.textMuted,
                            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            modifier = Modifier.width(HourWidth / 2).padding(start = NuvioTokens.Space.s6),
                        )
                        t += SLOT_MS
                    }
                }
                NowLine(gridStart, now, ::pxPerMs, height = 34.dp)
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(RowGap),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(top = NuvioTokens.Space.s2, bottom = nuvioSafeBottomPadding(NuvioTokens.Space.s16)),
        ) {
            if (channels.isEmpty() && (languageActive || coverageActive)) {
                item {
                    val message = when {
                        languageActive && languagesByKey == null -> Res.string.livetv_guide_filter_loading_languages
                        coverageActive && guideReadFailed -> Res.string.livetv_guide_filter_guide_unavailable
                        coverageActive && coverageByKey == null -> Res.string.livetv_guide_filter_loading_guide
                        else -> Res.string.livetv_guide_filter_empty
                    }
                    Text(
                        text = stringResource(message),
                        color = tokens.colors.textSecondary,
                        modifier = Modifier.padding(NuvioTokens.Space.s16),
                    )
                }
            }
            items(channels, key = { it.key }) { channel ->
                val provider = programs[channel.key].orEmpty()
                val event = scheduledPrograms[channel.key]?.takeIf { guideReadComplete && it.stopMs > now }
                val display = remember(channel, provider, event) { EventGuidePrograms.merge(channel, provider, event) }
                GuideRow(
                    channel = channel,
                    isFavorite = channel.key in state.favoriteKeys,
                    programs = display,
                    gridStart = gridStart,
                    gridEnd = gridEnd,
                    now = now,
                    hScroll = hScroll,
                    pxPerMs = ::pxPerMs,
                    onPlay = { onPlayChannel(channel, programs[channel.key]?.firstOrNull { it.isLive(now) }?.title) },
                    onProgram = { detail = channel to it },
                )
            }
        }
        }
    }

    if (showFilters) {
        GuideFiltersDialog(languagesByKey, onDismiss = { showFilters = false })
    }

    detail?.let { (channel, program) ->
        ProgramDetailsDialog(
            channel, program, now,
            onDismiss = { detail = null },
            onPlay = {
                detail = null
                onPlayChannel(channel, program.title.takeIf { program.eventScheduleEstimatedEnd == null && program.isLive(now) })
            },
            onReplay = if (LiveTvCatchup.isReplayable(channel, program, now)) ({ detail = null; onPlayCatchup(channel, program) }) else null,
            onOpenTitle = onOpenTitle?.let { open -> { type, id, name -> detail = null; open(type, id, name) } },
            onCheckAlternatives = if (CurrentGuideStationProbeHost(channel.key).channels().size >= 2)
                ({ detail = null; stationToCheck = channel }) else null,
        )
    }
    stationToCheck?.let { station ->
        GuideStationChecksDialog(station, onDismiss = { stationToCheck = null }, onPlay = { selected ->
            stationToCheck = null
            onPlayChannel(selected, programs[selected.key]?.firstOrNull { it.isLive(now) }?.title)
        })
    }
}

@Composable
private fun NowLine(gridStart: Long, now: Long, pxPerMs: () -> Float, height: Dp) {
    // Settings > Live TV > Channel Display > Now line (shared with the TV app).
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    if (!settings.showNowLine) return
    val density = LocalDensity.current
    val x = with(density) { ((now - gridStart) * pxPerMs()).toDp() }
    if (x > 0.dp) {
        Box(modifier = Modifier.offset(x = x).width(2.dp).height(height).background(MaterialTheme.nuvio.colors.accent))
    }
}

@Composable
private fun GuideRow(
    channel: LiveChannel,
    isFavorite: Boolean,
    programs: List<EpgProgram>,
    gridStart: Long,
    gridEnd: Long,
    now: Long,
    hScroll: androidx.compose.foundation.ScrollState,
    pxPerMs: () -> Float,
    onPlay: () -> Unit,
    onProgram: (EpgProgram) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val density = LocalDensity.current
    Row(modifier = Modifier.fillMaxWidth().height(RowHeight)) {
        GuideChannelTile(
            channel = channel,
            isFavorite = isFavorite,
            onPlay = onPlay,
            modifier = Modifier.width(ChannelColumnWidth).fillMaxHeight().padding(start = NuvioTokens.Space.s8, end = NuvioTokens.Space.s6),
        )
        Box(modifier = Modifier.weight(1f).fillMaxHeight().horizontalScroll(hScroll)) {
            val totalWidth = with(density) { ((gridEnd - gridStart) * pxPerMs()).toDp() }
            Box(modifier = Modifier.width(totalWidth).fillMaxHeight()) {
                if (programs.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(end = NuvioTokens.Space.s4).clip(RoundedCornerShape(NuvioTokens.Radius.lg)).background(tokens.colors.surface.copy(alpha = 0.6f)),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(stringResource(Res.string.livetv_guide_no_info), style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, modifier = Modifier.padding(start = NuvioTokens.Space.s12))
                    }
                }
                // Already aired on a catch-up channel with nothing listed: an hour at a time, each
                // replayable by the clock (named after the channel). Portals replay listed shows only.
                if (channel.catchup != null && channel.stalker == null) {
                    pastGaps(programs, gridStart, minOf(now, gridEnd)).forEach { gap ->
                        if (!CatchupUrlBuilder.isAvailable(channel.catchup, gap.startMs, now)) return@forEach
                        val x = with(density) { ((gap.startMs - gridStart) * pxPerMs()).toDp() }
                        val w = with(density) { ((gap.stopMs - gap.startMs) * pxPerMs()).toDp() } - NuvioTokens.Space.s4
                        if (w <= 0.dp) return@forEach
                        val shape = RoundedCornerShape(NuvioTokens.Radius.lg)
                        Box(
                            modifier = Modifier
                                .offset(x = x)
                                .width(w)
                                .fillMaxHeight()
                                .clip(shape)
                                .background(tokens.colors.surface)
                                .border(1.dp, tokens.colors.textPrimary.copy(alpha = 0.06f), shape)
                                .clickable { onProgram(EpgProgram(startMs = gap.startMs, stopMs = gap.stopMs, title = channel.name)) },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Row(modifier = Modifier.padding(horizontal = NuvioTokens.Space.s10), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
                                Icon(Icons.Filled.Replay, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.width(12.dp).height(12.dp))
                                Text(formatClock(gap.startMs), style = MaterialTheme.typography.labelSmall, color = tokens.colors.textMuted, maxLines = 1)
                            }
                        }
                    }
                }
                programs.forEach { p ->
                    val start = p.startMs.coerceAtLeast(gridStart)
                    val stop = p.stopMs.coerceAtMost(gridEnd)
                    if (stop <= start) return@forEach
                    val x = with(density) { ((start - gridStart) * pxPerMs()).toDp() }
                    val w = with(density) { ((stop - start) * pxPerMs()).toDp() } - NuvioTokens.Space.s4
                    if (w <= 0.dp) return@forEach
                    val fromSchedule = p.eventScheduleEstimatedEnd != null
                    val live = !fromSchedule && p.isLive(now)
                    val replayable = !live && LiveTvCatchup.isReplayable(channel, p, now)
                    val shape = RoundedCornerShape(NuvioTokens.Radius.lg)
                    Box(
                        modifier = Modifier
                            .offset(x = x)
                            .width(w)
                            .fillMaxHeight()
                            .clip(shape)
                            .background(if (live) tokens.colors.accent.copy(alpha = 0.22f).compositeOver(tokens.colors.surfaceCard) else tokens.colors.surface)
                            .border(1.dp, if (live) tokens.colors.accent.copy(alpha = 0.4f) else tokens.colors.textPrimary.copy(alpha = 0.06f), shape)
                            .clickable { onProgram(p) },
                    ) {
                        Column(modifier = Modifier.padding(horizontal = NuvioTokens.Space.s10, vertical = NuvioTokens.Space.s6)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
                                if (replayable) {
                                    Icon(Icons.Filled.Replay, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.width(12.dp).height(12.dp))
                                }
                                Text(
                                    text = com.nuvio.app.features.livetv.record.RecordingRules.shownTitle(p.title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.colors.textPrimary,
                                    fontWeight = if (live) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (w > 50.dp) {
                                Text(
                                    text = when {
                                        fromSchedule -> stringResource(Res.string.livetv_guide_event_schedule)
                                        w > 120.dp -> formatClock(p.startMs) + " – " + formatClock(p.stopMs)
                                        else -> formatClock(p.startMs)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.textMuted,
                                    maxLines = 1,
                                )
                            }
                        }
                        if (live && w > 70.dp) {
                            NuvioProgressBar(
                                progress = p.progress(now),
                                height = NuvioTokens.Space.s3,
                                fillColor = tokens.colors.accent,
                                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = NuvioTokens.Space.s10, end = NuvioTokens.Space.s10, bottom = NuvioTokens.Space.s6),
                            )
                        }
                    }
                }
                NowLine(gridStart, now, pxPerMs, height = RowHeight)
            }
        }
    }
}

/** The channel's tile in the guide: logo, name and number, as the Channel Display settings say. */
@Composable
private fun GuideChannelTile(channel: LiveChannel, isFavorite: Boolean, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val showLogo = settings.phoneChannelLogos
    val showName = settings.phoneChannelNames
    val showNumber = settings.phoneChannelNumbers
    val shape = RoundedCornerShape(NuvioTokens.Radius.lg)
    Box(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(tokens.colors.surface)
                .border(1.dp, tokens.colors.textPrimary.copy(alpha = 0.06f), shape)
                .clickable(onClick = onPlay)
                .padding(NuvioTokens.Space.s3),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                // Only logos: the logo fills the tile.
                showLogo && !showName && !showNumber -> LogoFill(channel, Modifier.fillMaxSize())
                showLogo -> {
                    LogoFill(channel, Modifier.fillMaxWidth().weight(1f))
                    val line = listOfNotNull(
                        channel.number.toString().takeIf { showNumber },
                        channel.name.takeIf { showName },
                    ).joinToString("  ")
                    Text(line, style = MaterialTheme.typography.labelSmall, color = tokens.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                else -> {
                    if (showNumber) {
                        Text(
                            channel.number.toString(),
                            style = if (showName) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium,
                            color = if (showName) tokens.colors.textMuted else tokens.colors.textPrimary,
                            fontWeight = if (showName) FontWeight.Normal else FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    if (showName) {
                        Text(
                            channel.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.colors.textPrimary,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = if (showNumber) 2 else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        // Favorites: a small star on the tile's corner.
        if (isFavorite) {
            FavoriteBadge(Modifier.align(Alignment.TopEnd).padding(NuvioTokens.Space.s3))
        }
    }
}

@Composable
private fun LogoFill(channel: LiveChannel, modifier: Modifier) {
    val tokens = MaterialTheme.nuvio
    val logo = channel.logo?.takeIf { it.isNotBlank() }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (logo != null) {
            AsyncImage(model = logo, contentDescription = channel.name, modifier = Modifier.fillMaxSize().padding(NuvioTokens.Space.s2), contentScale = ContentScale.Fit)
        } else {
            Text(channel.name.trim().take(3).uppercase(), style = MaterialTheme.typography.labelLarge, color = tokens.colors.textMuted, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** A group in the guide's top row (its name as written in the playlist): filled with the theme colour when picked. */
@Composable
private fun GroupPill(group: ChannelGroup, selected: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val shape = RoundedCornerShape(NuvioTokens.Radius.full)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) tokens.colors.accent else Color.Transparent)
            .border(1.dp, if (selected) tokens.colors.accent else tokens.colors.textPrimary.copy(alpha = 0.16f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6),
    ) {
        val color = if (selected) tokens.colors.onAccent else tokens.colors.textSecondary
        Text(group.title, style = MaterialTheme.typography.labelLarge, color = color, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun GuideFilteredTag(text: String, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val shape = RoundedCornerShape(NuvioTokens.Radius.full)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(tokens.colors.accent.copy(alpha = 0.16f))
            .clickable(onClick = onClick)
            .padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
    ) {
        Icon(Icons.Outlined.FilterAlt, contentDescription = null, tint = tokens.colors.accent, modifier = Modifier.size(14.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = tokens.colors.accent, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun SearchPill(title: String, selected: Boolean, onClick: () -> Unit) {
    GroupPill(ChannelGroup("search:$title", title, 0, special = true), selected = selected, onClick = onClick)
}

/** The guide search's "Shows" list: every airing of a show (past, on now and ahead), soonest first. */
@Composable
private fun GuideShowResults(
    query: String,
    channels: List<LiveChannel>,
    fromMs: Long,
    toMs: Long,
    generation: Any?,
    now: Long,
    onOpen: (LiveChannel, EpgProgram) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val byKey = remember(channels) { channels.associateBy { it.key } }
    val q = query.trim()
    val results by produceState<List<Pair<String, EpgProgram>>?>(null, q, byKey, fromMs / HOUR_MS, generation) {
        if (q.length < 3) { value = emptyList(); return@produceState }
        delay(250) // typing
        value = runCatching { LiveTvRepository.titleAirings(q, byKey.keys, fromMs, toMs) }.getOrDefault(emptyList())
    }
    val list = results
    when {
        q.length < 3 -> GuideSearchNote(stringResource(Res.string.livetv_guide_search_type_more))
        list == null -> Unit
        list.isEmpty() -> GuideSearchNote(stringResource(Res.string.livetv_guide_search_no_shows))
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(RowGap),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = NuvioTokens.Space.s12, end = NuvioTokens.Space.s12,
                top = NuvioTokens.Space.s4, bottom = nuvioSafeBottomPadding(NuvioTokens.Space.s16),
            ),
        ) {
            items(list, key = { (ch, p) -> "$ch|${p.startMs}" }) { (key, p) ->
                val channel = byKey[key] ?: return@items
                val live = p.isLive(now)
                val replayable = !live && LiveTvCatchup.isReplayable(channel, p, now)
                val shape = RoundedCornerShape(NuvioTokens.Radius.lg)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(if (live) tokens.colors.accent.copy(alpha = 0.22f).compositeOver(tokens.colors.surfaceCard) else tokens.colors.surface)
                        .clickable { onOpen(channel, p) }
                        .padding(NuvioTokens.Space.s8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10),
                ) {
                    ChannelLogo(channel, width = 56.dp, height = 36.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            com.nuvio.app.features.livetv.record.RecordingRules.shownTitle(p.title),
                            style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textPrimary,
                            fontWeight = if (live) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            com.nuvio.app.features.livetv.sports.SportsDates.dayLabel(p.startMs) + " · " + formatClock(p.startMs) + " – " + formatClock(p.stopMs) + " · " + channel.name,
                            style = MaterialTheme.typography.labelSmall, color = tokens.colors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (replayable) Icon(Icons.Filled.Replay, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun GuideSearchNote(text: String) {
    Text(
        text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.nuvio.colors.textMuted,
        modifier = Modifier.fillMaxWidth().padding(NuvioTokens.Space.s16),
    )
}

@Composable
private fun GuideRoundButton(icon: ImageVector, description: String, onClick: () -> Unit, active: Boolean = false) {
    val tokens = MaterialTheme.nuvio
    Box(
        modifier = Modifier.size(38.dp).clip(CircleShape).background(tokens.colors.surface).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, contentDescription = description,
            tint = if (active) tokens.colors.accent else tokens.colors.textPrimary,
            modifier = Modifier.size(NuvioTokens.Icon.md),
        )
    }
}

@Composable
internal fun ProgramDetailsDialog(
    channel: LiveChannel,
    program: EpgProgram,
    now: Long,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    /** Set when the show can be replayed from catch-up. */
    onReplay: (() -> Unit)? = null,
    /** Find in Nuvio: opens the show's movie or series page ("movie"/"series", TMDB id, name). */
    onOpenTitle: ((type: String, tmdbId: Int, title: String) -> Unit)? = null,
    onCheckAlternatives: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    val connectController = com.nuvio.app.connect.LocalConnectController.current
    val connectViewer = com.nuvio.app.connect.rememberConnectViewerContext()
    val fromSchedule = program.eventScheduleEstimatedEnd != null
    var full by remember(channel.key, program) { mutableStateOf(program) }
    val findable = !fromSchedule && onOpenTitle != null && NuvioTitleFind.canLookUp(program, channel.name)
    var finding by remember(program) { mutableStateOf(false) }
    var pickFor by remember(program) { mutableStateOf<EpgProgram?>(null) }
    val findScope = rememberCoroutineScope()
    fun openPick(c: com.nuvio.app.features.livetv.data.TitleMatchFixes.Candidate) {
        onOpenTitle?.invoke(if (c.series) "series" else "movie", c.tmdbId, c.name)
    }
    LaunchedEffect(channel.key, program) {
        if (!fromSchedule) {
            optionalGuideDetails { LiveTvRepository.programDetails(channel.key, program.startMs) }
                ?.takeIf { program.matchesGuideAiring(it) }?.let { full = it }
        }
    }
    val schedules by remember { LiveTvRecordingScheduler.start(); LiveTvRecordingScheduler.schedules }.collectAsStateWithLifecycle()
    val scheduled = remember(schedules, program) { LiveTvRecordingScheduler.isScheduled(channel.key, program) }
    val user by LiveTvPreferences.userState.collectAsStateWithLifecycle()
    val reminded = remember(user.reminders, program) { user.reminders.any { it.channelKey == channel.key && it.startMs == program.startMs } }
    val upcoming = !fromSchedule && program.startMs > now
    val calendarBell = rememberCalendarLiveBell(full, channel, enabled = !fromSchedule)
    // Record: a show still to come or on now; a past show too when the channel keeps it in catch-up.
    val recordable = !fromSchedule && !LiveTvRepository.isPlaceholderTitle(program.title) &&
        (program.stopMs > now || LiveTvCatchup.isReplayable(channel, program, now))
    DialogSurface(onDismissRequest = onDismiss, title = com.nuvio.app.features.livetv.model.guideTitleWithSub(com.nuvio.app.features.livetv.record.RecordingRules.shownTitle(full.title), full.subTitle)) {
        Text(
            text = channel.name + "  ·  " + formatClock(full.startMs) + " – " + formatClock(full.stopMs) + (full.episode?.let { "  ·  $it" } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textSecondary,
        )
        if (fromSchedule) {
            Text(
                text = stringResource(
                    if (program.eventScheduleEstimatedEnd == true) Res.string.livetv_guide_event_estimated_end
                    else Res.string.livetv_guide_event_schedule,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
            )
        }
        if (recordable || upcoming || calendarBell != null || findable) {
            Row(horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                // One clear match: its page. Otherwise a short list of likely titles to pick from.
                if (findable) Chip(
                    label = stringResource(if (finding) Res.string.livetv_find_in_nuvio_finding else Res.string.livetv_find_in_nuvio),
                    selected = false,
                    onClick = {
                        if (finding) return@Chip
                        finding = true
                        findScope.launch {
                            val match = NuvioTitleFind.clearMatch(full)
                            finding = false
                            if (match != null) openPick(match) else pickFor = full
                        }
                    },
                )
                calendarBell?.let { CalendarLiveBellChip(it) }
                if (upcoming) {
                    Chip(
                        label = stringResource(if (reminded) Res.string.livetv_reminder_set else Res.string.livetv_remind_me),
                        selected = reminded,
                        onClick = {
                            LiveTvReminders.start()
                            LiveTvReminders.toggle(Reminder(channel.key, channel.name, full.title, program.startMs))
                        },
                    )
                }
                if (recordable) Chip(
                    label = stringResource(if (scheduled) Res.string.livetv_rec_cancel else Res.string.livetv_rec_record),
                    selected = scheduled,
                    onClick = {
                        if (scheduled) LiveTvRecordingScheduler.cancel(channel.key, program.startMs)
                        else NuvioToastController.show(LiveTvRecordingScheduler.add(channel, full))
                        onDismiss()
                    },
                )
                val series = LiveTvRecordingScheduler.seriesFor(channel.key, program.title)
                if (recordable) Chip(
                    label = stringResource(Res.string.livetv_rec_series),
                    selected = series != null,
                    onClick = {
                        if (series != null) LiveTvRecordingScheduler.removeSeries(series.id)
                        else NuvioToastController.show(LiveTvRecordingScheduler.addSeries(channel, full))
                        onDismiss()
                    },
                )
                // Only the airings the guide marks as NEW (no repeats).
                if (recordable && series == null) Chip(
                    label = stringResource(Res.string.livetv_rec_series_new_only),
                    selected = false,
                    onClick = {
                        NuvioToastController.show(LiveTvRecordingScheduler.addSeries(channel, full, newOnly = true))
                        onDismiss()
                    },
                )
            }
        }
        full.category?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = tokens.colors.textMuted) }
        full.descriptionText?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textPrimary, maxLines = 12, overflow = TextOverflow.Ellipsis)
        }
        if (full.people.isNotEmpty()) {
            Text(full.people.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        pickFor?.let { p ->
            val series = NuvioTitleFind.seriesHint(p)
            FixMatchSheet(
                title = channel.name,
                scopeNote = RecordingRules.shownTitle(p.title),
                key = "",
                initialQuery = NuvioTitleFind.queryOf(p, series),
                initialSeries = series,
                initialYear = NuvioTitleFind.yearOf(p, series),
                onDismiss = { pickFor = null },
                heading = stringResource(Res.string.livetv_find_in_nuvio_pick),
                onPicked = { c -> pickFor = null; openPick(c) },
            )
        }
        DialogButtons {
            if (connectController != null && connectViewer != null) {
                DialogButton(text = "Play on TV", onClick = {
                    findScope.launch {
                        connectController.stageTransfer(
                            connectViewer,
                            com.nuvio.app.connect.connectTransferItemForLive(channel, full.title),
                        )
                        onDismiss()
                    }
                })
            }
            DialogButton(text = stringResource(Res.string.action_close), onClick = onDismiss)
            if (onCheckAlternatives != null) DialogButton(text = stringResource(Res.string.livetv_guide_check_action), onClick = onCheckAlternatives)
            if (onReplay != null) {
                DialogButton(
                    text = stringResource(if (program.isLive(now)) Res.string.livetv_watch_from_start else Res.string.livetv_replay),
                    style = if (program.isLive(now)) DialogButtonStyle.Secondary else DialogButtonStyle.Primary,
                    onClick = onReplay,
                )
            }
            if (program.isLive(now)) {
                DialogButton(text = stringResource(Res.string.action_play), style = DialogButtonStyle.Primary, onClick = onPlay)
            }
        }
    }
}

/** A stretch of the guide with nothing listed. */
private class GuideGap(val startMs: Long, val stopMs: Long)

/**
 * The times between [fromMs] and [toMs] (already aired) that no show in [programs] covers, each
 * cut at the hour so every part can be replayed on its own.
 */
private fun pastGaps(programs: List<EpgProgram>, fromMs: Long, toMs: Long): List<GuideGap> {
    if (toMs <= fromMs) return emptyList()
    val hour = 3_600_000L
    val out = ArrayList<GuideGap>()
    var t = fromMs
    fun addGap(a: Long, b: Long) {
        var s = a
        while (s < b) {
            val nextHour = s - ((s % hour) + hour) % hour + hour
            val e = minOf(nextHour, b)
            if (e - s >= 60_000L) out += GuideGap(s, e)
            s = e
        }
    }
    for (p in programs.sortedBy { it.startMs }) {
        if (p.stopMs <= t) continue
        if (p.startMs >= toMs) break
        if (p.startMs > t) addGap(t, p.startMs)
        t = maxOf(t, p.stopMs)
        if (t >= toMs) break
    }
    if (t < toMs) addGap(t, toMs)
    return out
}
