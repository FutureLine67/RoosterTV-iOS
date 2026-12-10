package com.nuvio.app.features.livetv.ui

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.livetv.calendar.*
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.data.EpgStore
import com.nuvio.app.features.livetv.data.TitleMatchFixes
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.parental.ParentalControls
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal data class CalendarLiveTitle(val id: String?, val name: String, val series: Boolean,
    val poster: String? = null, val background: String? = null, val imdb: String? = null)

/** Small menu-owned metadata lookup; nothing is started for guide cells or at app startup. */
internal class CalendarLiveTitleResolver(
    private val lookup: suspend (EpgProgram) -> TitleMatchFixes.Candidate? = NuvioTitleFind::clearMatch,
    private val show: suspend (String) -> CalendarSources.Show? = CalendarSources::findShowByName,
    private val now: () -> Long = LiveTvClock::nowMs,
) {
    private val mutex = Mutex()
    private val gate = Semaphore(2)
    private val cache = LinkedHashMap<String, Pair<Long, CalendarLiveTitle?>>()

    suspend fun resolve(program: EpgProgram, channel: LiveChannel): CalendarLiveTitle? {
        if (program.eventScheduleEstimatedEnd != null || !NuvioTitleFind.canLookUp(program, channel.name) ||
            ParentalControls.isAdultChannel(channel) || ParentalControls.isAdult(program.title)) return null
        val hint = NuvioTitleFind.seriesHint(program)
        val query = NuvioTitleFind.queryOf(program, hint)
        val key = "$query|$hint|${NuvioTitleFind.yearOf(program, hint)}"
        mutex.withLock { cache[key]?.takeIf { now() - it.first in 0 until 6 * 3_600_000L } }?.let { return it.second }
        val found = try { gate.withPermit {
            withTimeoutOrNull(6_000) {
                val hit = lookup(program)
                currentCoroutineContext().ensureActive()
                if (hit != null) {
                    val television = if (hit.series) show(hit.name) else null
                    CalendarLiveTitle(if (hit.series) television?.imdb ?: "tmdb:${hit.tmdbId}" else null,
                        hit.name, hit.series, hit.poster ?: television?.image, hit.backdrop ?: television?.backdrop, television?.imdb)
                }
                else {
                    val strongMovie = Regex("(?i)\\b(movie|film|cinema|feature)\\b").containsMatchIn(program.category.orEmpty()) &&
                        (program.stopMs - program.startMs) >= 60 * 60_000L && program.episode.isNullOrBlank()
                    if (strongMovie) CalendarLiveTitle(null, query, false)
                    else if (hint != false) show(query)?.let { CalendarLiveTitle(it.imdb, it.name, true, it.image, it.backdrop, it.imdb) }
                    else null
                }
            }
        } } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        mutex.withLock {
            if (cache.size >= 256) cache.remove(cache.keys.first())
            cache[key] = now() to found
        }
        return found
    }
}

internal object CalendarLiveBells {
    val resolver = CalendarLiveTitleResolver()

    fun admitted(program: EpgProgram, channel: LiveChannel, profile: Int, generation: Int): Boolean =
        profile == LiveTvPreferences.activeProfile.value && generation == LiveTvRepository.guideGeneration.value &&
            CalendarGuideSessions.currentChannel(channel.key) == channel && program.eventScheduleEstimatedEnd == null &&
            NuvioTitleFind.canLookUp(program, channel.name) && !ParentalControls.isAdultChannel(channel) && !ParentalControls.isAdult(program.title) &&
            !(NuvioTitleFind.seriesHint(program) == false && program.stopMs <= LiveTvClock.nowMs())

    /** A lookup remains tied to this actual provider listing, even when metadata is cached. */
    internal suspend fun isCurrentProgram(program: EpgProgram, channel: LiveChannel, profile: Int, generation: Int): Boolean = withContext(Dispatchers.Default) {
        if (!admitted(program, channel, profile, generation)) return@withContext false
        val shift = LiveTvPreferences.currentSettings().epgOffsetMinutes * 60_000L
        val raw = try { EpgStore.program(channel.key, program.startMs - shift) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        val candidate = raw?.copy(startMs = raw.startMs + shift, stopMs = raw.stopMs + shift)
            ?: LiveTvRepository.programs.value[channel.key].orEmpty().firstOrNull { it.startMs == program.startMs }
        admitted(program, channel, profile, generation) && candidate != null && candidate.startMs == program.startMs &&
            candidate.stopMs == program.stopMs && LiveTvRepository.normalize(candidate.title) == LiveTvRepository.normalize(program.title)
    }

    fun on(title: CalendarLiveTitle, program: EpgProgram, channel: LiveChannel, follows: List<CalendarFollow>): Boolean =
        if (title.series) follows.any { !it.isAiring && (it.id == title.id || (title.imdb != null && (it.id == title.imdb || it.imdbId == title.imdb))) }
        else follows.any { it.id == CalendarFollow.airingId(channel.key, program.startMs) }

    /** Returns current bell state, or null when a stale/expired listing cannot be changed. */
    fun toggle(title: CalendarLiveTitle, program: EpgProgram, channel: LiveChannel, profile: Int, generation: Int): Boolean? {
        if (!admitted(program, channel, profile, generation)) return null
        if (!title.series && program.stopMs <= LiveTvClock.nowMs()) return null
        val existing = CalendarRepository.follows.value.firstOrNull { f ->
            if (title.series) !f.isAiring && (f.id == title.id || (title.imdb != null && (f.id == title.imdb || f.imdbId == title.imdb)))
            else f.id == CalendarFollow.airingId(channel.key, program.startMs)
        }
        val follow = existing ?: if (title.series) {
            CalendarFollow(title.id ?: return null, "series", title.name, title.poster, title.background, title.imdb, addedAt = LiveTvClock.nowMs())
        } else CalendarFollow(CalendarFollow.airingId(channel.key, program.startMs), "airing", title.name, title.poster, title.background,
            title.imdb, addedAt = LiveTvClock.nowMs(), channelKey = channel.key, channelName = channel.name,
            startMs = program.startMs, stopMs = program.stopMs)
        return CalendarRepository.toggleFollow(follow, expectedProfile = profile)
    }
}

internal data class CalendarLiveBellUi(val on: Boolean, val movie: Boolean, val toggle: () -> Unit)

@Composable
internal fun rememberCalendarLiveBell(program: EpgProgram, channel: LiveChannel, enabled: Boolean = true,
    resolver: CalendarLiveTitleResolver = CalendarLiveBells.resolver): CalendarLiveBellUi? {
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val generation by LiveTvRepository.guideGeneration.collectAsStateWithLifecycle()
    val follows by CalendarRepository.follows.collectAsStateWithLifecycle()
    val user by LiveTvPreferences.userState.collectAsStateWithLifecycle()
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val providers by LiveTvPreferences.playlists.collectAsStateWithLifecycle()
    val unlocked by ParentalControls.unlocked.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val visible = enabled && LocalScreenActive.current
    var title by remember(program, channel, profile, generation, user.hiddenChannels, user.hiddenGroups, user.hiddenPlaylists,
        user.lockedGroups, settings.parentalPin, settings.lockAdultContent, providers, unlocked) { mutableStateOf<CalendarLiveTitle?>(null) }
    LaunchedEffect(visible, lifecycle, program, channel, profile, generation, user.hiddenChannels, user.hiddenGroups,
        user.hiddenPlaylists, user.lockedGroups, settings.parentalPin, settings.lockAdultContent, providers, unlocked) {
        if (!visible || !CalendarLiveBells.admitted(program, channel, profile, generation)) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            CalendarRepository.ensureLoaded()
            if (!CalendarLiveBells.isCurrentProgram(program, channel, profile, generation)) return@repeatOnLifecycle
            val found = withContext(Dispatchers.Default) { resolver.resolve(program, channel) }
            currentCoroutineContext().ensureActive()
            if (CalendarLiveBells.admitted(program, channel, profile, generation)) title = found
        }
    }
    val found = title ?: return null
    if (!visible || !CalendarLiveBells.admitted(program, channel, profile, generation) || (!found.series && program.stopMs <= LiveTvClock.nowMs())) return null
    val on = CalendarLiveBells.on(found, program, channel, follows)
    val added = stringResource(Res.string.livetv_calendar_bell_added)
    val removed = stringResource(Res.string.livetv_calendar_bell_removed)
    val unavailable = stringResource(Res.string.livetv_calendar_bell_unavailable)
    return CalendarLiveBellUi(on, !found.series) {
        val changed = if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) CalendarLiveBells.toggle(found, program, channel, profile, generation) else null
        NuvioToastController.show(if (changed == true) added else if (changed == false) removed else unavailable)
    }
}

@Composable
internal fun CalendarLiveBellChip(bell: CalendarLiveBellUi) {
    Chip(label = stringResource(if (bell.movie) {
        if (bell.on) Res.string.livetv_calendar_bell_movie_remove else Res.string.livetv_calendar_bell_movie_add
    } else if (bell.on) Res.string.livetv_calendar_bell_following else Res.string.livetv_calendar_bell_follow), selected = bell.on, onClick = bell.toggle)
}
