package com.nuvio.app.features.livetv.calendar

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.parental.ParentalControls
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class CalendarGuideSources(val profile: Int = -1, val revision: Long = 0,
    val entries: List<CalendarEntry> = emptyList(), val airing: List<CalendarEntry> = emptyList(), val airingDay: Long? = null)

internal data class CalendarAiringTicket(val profile: Int, val day: Long, val generation: Long)

/** Exact admission/scoring inputs, excluding unrelated user history and now/next state. */
internal data class CalendarGuideAccess(
    val profile: Int, val offsetMinutes: Int, val favorites: Set<String>,
    val hiddenChannels: Set<String>, val hiddenGroups: Set<String>, val hiddenPlaylists: Set<String>,
    val lockedGroups: Set<String>, val parentalPin: String, val lockAdult: Boolean, val unlocked: Set<String>,
    val providers: List<PlaylistSource>,
) {
    fun allows(ch: LiveChannel): Boolean {
        if (ch.key in hiddenChannels || ch.groupId in hiddenGroups || ch.sourceId in hiddenPlaylists) return false
        if (ch.sourceId.isNotBlank() && providers.none { it.id == ch.sourceId && it.enabled && it.importLive }) return false
        val locked = parentalPin.length >= 4 && ch.groupId !in unlocked &&
            (ch.groupId in lockedGroups || (lockAdult && ParentalControls.isAdult("${ch.group} ${ch.name}")))
        return !locked
    }
}

internal data class CalendarGuideRequest(val source: CalendarGuideSources, val access: CalendarGuideAccess,
    val guideGeneration: Int, val channels: List<LiveChannel>, val picks: Map<String, String>)

internal class CalendarGuideLease(private val release: () -> Unit) {
    private val lock = SynchronizedObject()
    private var closed = false
    fun close() = synchronized(lock) { if (!closed) { closed = true; release() } }
}

/** One cancellable matcher, only while a visible consumer owns it and no player is open. */
@OptIn(FlowPreview::class)
internal class CalendarVisibleGuideWork(
    private val scope: CoroutineScope,
    private val requests: () -> Flow<CalendarGuideRequest>,
    private val playback: StateFlow<Int>,
    private val match: suspend (CalendarGuideRequest) -> Map<String, List<CalendarGuideHit>>,
    private val current: (CalendarGuideRequest) -> Boolean,
    private val publish: (CalendarGuideRequest, Map<String, List<CalendarGuideHit>>) -> Unit,
    private val debounceMs: Long = 250,
) {
    private val lock = SynchronizedObject()
    private val matching = Mutex()
    private var consumers = 0
    private var worker: Job? = null

    fun acquire(): CalendarGuideLease = synchronized(lock) {
        consumers++
        if (worker == null) worker = scope.launch {
            playback.map { it > 0 }.distinctUntilChanged().collectLatest { playing ->
                if (!playing) requests().debounce(debounceMs).distinctUntilChanged().collectLatest { request ->
                    if (!current(request)) return@collectLatest
                    matching.withLock {
                        try {
                            val result = match(request)
                            currentCoroutineContext().ensureActive()
                            if (playback.value == 0 && current(request)) publish(request, result)
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* next real invalidation or foreground lease can retry */ }
                    }
                }
            }
        }
        CalendarGuideLease {
            synchronized(lock) {
                consumers--
                if (consumers == 0) { worker?.cancel(); worker = null }
            }
        }
    }
}

internal object CalendarGuideSessions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    internal fun access(): CalendarGuideAccess {
        val s = LiveTvPreferences.currentSettings()
        val u = LiveTvPreferences.currentUserState()
        return CalendarGuideAccess(LiveTvPreferences.activeProfile.value, s.epgOffsetMinutes, u.favorites.toSet(),
            u.hiddenChannels, u.hiddenGroups, u.hiddenPlaylists, u.lockedGroups, s.parentalPin, s.lockAdultContent,
            ParentalControls.unlocked.value, LiveTvPreferences.currentPlaylists())
    }

    private fun snapshot(): CalendarGuideRequest {
        val access = access()
        return CalendarGuideRequest(CalendarRepository.guideSources.value, access, LiveTvRepository.guideGeneration.value,
            LiveTvRepository.displayChannels.value.filter(access::allows), CalendarRepository.channelPicks.value)
    }

    fun isCurrent(request: CalendarGuideRequest): Boolean =
        request.source.profile == request.access.profile && CalendarRepository.guideSources.value === request.source &&
            request == snapshot()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun requests(): Flow<CalendarGuideRequest> = merge(
        CalendarRepository.guideSources.map { Unit },
        LiveTvPreferences.activeProfile.map { Unit },
        LiveTvRepository.displayChannels.map { Unit },
        LiveTvRepository.guideGeneration.map { Unit },
        CalendarRepository.channelPicks.map { Unit },
        LiveTvPreferences.settings.map { Triple(it.epgOffsetMinutes, it.parentalPin, it.lockAdultContent) }.distinctUntilChanged().map { Unit },
        LiveTvPreferences.userState.map { listOf(it.favorites, it.hiddenChannels, it.hiddenGroups, it.hiddenPlaylists, it.lockedGroups) }.distinctUntilChanged().map { Unit },
        LiveTvPreferences.playlists.map { Unit },
        ParentalControls.unlocked.map { Unit },
    ).map { snapshot() }

    private val work by lazy { CalendarVisibleGuideWork(scope, ::requests, VideoPlaying.open,
        CalendarGuide::find, ::isCurrent, CalendarRepository::publishGuide) }

    fun acquire(): CalendarGuideLease = work.acquire()

    /** Recheck action admission rather than trusting an old cached guide row. */
    fun currentChannel(key: String): LiveChannel? {
        val access = access()
        return LiveTvRepository.displayChannels.value.firstOrNull { it.key == key && access.allows(it) }
    }
}
