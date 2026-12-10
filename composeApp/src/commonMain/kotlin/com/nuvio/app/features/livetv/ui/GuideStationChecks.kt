package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.data.AddonChannels
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.player.LiveTvPlayback
import com.nuvio.app.features.livetv.record.LiveTvRecorder
import com.nuvio.app.features.livetv.record.RecordingOptimizationPlatform
import com.nuvio.app.features.livetv.sports.probe.*
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

internal data class GuideFeedCheck(val channel: LiveChannel, val result: SportsProbeResult?)
internal data class GuideStationCheckState(val rows: List<GuideFeedCheck> = emptyList(), val checking: Boolean = false,
    val deferred: Boolean = false, val canCheck: Boolean = false)

internal interface GuideStationProbeHost {
    fun channels(): List<LiveChannel>
    fun currentProfile(profile: Int): Boolean
    fun blocked(): Boolean
    fun nowMs(): Long
    fun transportEpoch(): String
    suspend fun probe(channel: LiveChannel, current: () -> Boolean): SportsProbeResult
}

/** Main-dispatcher controller. Constructing, refreshing or scrolling never requests media.
 * Only checkAlternatives() may start a manual batch, bound to this real station owner. */
internal class GuideStationChecks(
    private val scope: CoroutineScope,
    private val profile: Int,
    private val station: String,
    private val host: GuideStationProbeHost,
    private val lease: ChannelProbeLease = LiveChannelProbeLease,
    private val history: SportsProbeHistory = LiveChannelProbeEvidence.history,
) {
    private val mutable = MutableStateFlow(GuideStationCheckState())
    val state = mutable.asStateFlow()
    private var present = true
    private var visible = false
    private var closing = false
    private var revision = 0L
    private var owner: LiveChannelProbeOwner.Guide? = null
    private var job: Job? = null
    private var candidates = emptyList<LiveChannel>()
    private var transport = host.transportEpoch()
    private val local = HashMap<String, SportsProbeResult>()

    fun setVisible(value: Boolean) {
        visible = value
        if (!value) stop()
        refresh()
    }

    fun refresh() {
        val epoch = host.transportEpoch()
        if (transport != epoch) { stop(); local.clear(); history.clear(); transport = epoch }
        val next = if (present && host.currentProfile(profile)) host.channels().distinctBy { it.key }.take(MAX_FEEDS) else emptyList()
        if (next != candidates) { stop(); candidates = next }
        if (host.blocked() || lease.mediaBusy || !visible) stop()
        val rows = candidates.map { channel ->
            val key = SportsProbeHistory.key(profile, channel)
            val now = host.nowMs()
            GuideFeedCheck(channel, local[key]?.takeIf { it.checkedAtMs == 0L || now - it.checkedAtMs in 0 until SportsProbeHistory.RETENTION_MS }
                ?: history.find(key, now))
        }
        val active = job?.isCompleted == false
        val held = !visible || host.blocked() || lease.mediaBusy
        mutable.value = GuideStationCheckState(rows, active, held,
            present && !closing && !held && candidates.size >= 2 && !active && rows.any { retryable(it.result) })
    }

    fun checkAlternatives(): Boolean {
        refresh()
        if (!mutable.value.canCheck) return false
        val selected = candidates.toList()
        val next = LiveChannelProbeOwner.Guide(station, ++revision, profile)
        owner = next
        val pending = selected.filter { retryable(mutable.value.rows.firstOrNull { row -> row.channel.key == it.key }?.result) }
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                for (channel in pending) {
                    if (!permitted(next, channel)) break
                    val key = SportsProbeHistory.key(profile, channel)
                    local[key] = SportsProbeResult(SportsProbeStatus.CHECKING)
                    refresh()
                    val result = lease.check(next, { permitted(next, channel) }) {
                        try { host.probe(channel) { permitted(next, channel) } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { SportsProbeResult(SportsProbeStatus.UNVERIFIED) }
                    }
                        ?: SportsProbeResult(SportsProbeStatus.DEFERRED)
                    currentCoroutineContext().ensureActive()
                    if (permitted(next, channel)) local[key] = history.remember(key, result, host.nowMs())
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* A failed optional check never changes playback. */ }
            finally {
                local.entries.removeAll { it.value.status == SportsProbeStatus.CHECKING }
                if (job === currentCoroutineContext()[Job]) { owner = null; job = null }
                refresh()
            }
        }
        job = task
        task.start()
        refresh()
        return true
    }

    /** Result taps accept only a fresh proved-working current feed. Normal guide Play remains
     * available separately; unsupported/unverified checks are never treated as a good backup. */
    suspend fun select(key: String): LiveChannel? {
        refresh()
        if (!present || !visible || closing || host.blocked() || !host.currentProfile(profile)) return null
        val selected = mutable.value.rows.firstOrNull { it.channel.key == key && it.result?.status == SportsProbeStatus.WORKING }?.channel ?: return null
        val selectedTransport = transport
        closing = true
        val active = job
        stop()
        return try {
            lease.withMediaReader {
                active?.cancelAndJoin()
                currentCoroutineContext().ensureActive()
                val current = host.channels().firstOrNull { it.key == selected.key && sameGuideFeed(it, selected) }
                current.takeIf { present && visible && selectedTransport == host.transportEpoch() && host.currentProfile(profile) && !host.blocked() && lease.mediaReaders.value == 1 }
            }
        } finally { if (present) { closing = false; refresh() } }
    }

    fun transportChanged() { stop(); local.clear(); history.clear(); refresh() }
    fun close() { present = false; visible = false; stop(); mutable.value = GuideStationCheckState() }
    private fun stop() { revision++; owner?.let(lease::cancel); job?.cancel(); owner = null }
    private fun permitted(expected: LiveChannelProbeOwner.Guide, channel: LiveChannel): Boolean =
        present && visible && !closing && owner == expected && transport == host.transportEpoch() && host.currentProfile(profile) && !host.blocked() && !lease.mediaBusy &&
            host.channels().let { current -> current.size >= 2 && current.any { it.key == channel.key && sameGuideFeed(it, channel) } }
    private fun retryable(result: SportsProbeResult?): Boolean = result?.status != SportsProbeStatus.WORKING && result?.status != SportsProbeStatus.PROTECTED

    companion object { const val MAX_FEEDS = 8 }
}

internal fun sameGuideFeed(a: LiveChannel, b: LiveChannel): Boolean = a.key == b.key && a.sourceId == b.sourceId &&
    a.url == b.url && a.headers == b.headers && a.drm == b.drm && a.stalker == b.stalker

/** Current profile/visibility checks do not rely on a delayed derived-list emission. */
internal class CurrentGuideStationProbeHost(private val anchor: String) : GuideStationProbeHost {
    private var indexed: LiveTvListState? = null
    private var ranked = emptyList<LiveChannel>()
    override fun channels(): List<LiveChannel> {
        val settings = LiveTvPreferences.currentSettings()
        if (!settings.showInSidebar || !settings.groupDuplicateChannels || !sportsProbeSupported) return emptyList()
        val state = LiveTvViewState.list.value
        if (!state.hasStationSources(LiveTvRepository.displayChannels.value, LiveTvRepository.channels.value)) return emptyList()
        if (indexed !== state) { ranked = state.stationAlternatives(anchor); indexed = state }
        val user = LiveTvPreferences.currentUserState()
        val providers = LiveTvPreferences.currentPlaylists().filter { it.liveEnabled }.mapTo(HashSet()) { it.id }
        return ranked.filter { it.sourceId in providers && !user.hidesPlaylistOf(it) && it.key !in user.hiddenChannels && it.groupId !in user.hiddenGroups &&
            !ParentalControls.isLocked(it.groupId, "${it.group} ${it.name}", settings, user.lockedGroups) }
            .takeIf { feeds -> feeds.any { it.key == anchor } }.orEmpty().take(GuideStationChecks.MAX_FEEDS)
    }
    override fun currentProfile(profile: Int): Boolean = profile == LiveTvPreferences.activeProfile.value && profile == ProfileRepository.activeProfileId &&
        profile == (ProfileRepository.state.value.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId)
    override fun blocked(): Boolean = !RecordingOptimizationPlatform.foreground.value || VideoPlaying.open.value > 0 ||
        LiveTvRecorder.anyRecording() || LiveTvRecorder.writerCount.value > 0 || SportsChannelChecks.previewActive
    override fun nowMs(): Long = LiveTvClock.nowMs()
    override fun transportEpoch(): String = guideProbeTransportEpoch()
    override suspend fun probe(channel: LiveChannel, current: () -> Boolean): SportsProbeResult = checkGuideFeed(channel, current)
}

private suspend fun checkGuideFeed(channel: LiveChannel, current: () -> Boolean): SportsProbeResult {
    if (!current()) return SportsProbeResult(SportsProbeStatus.DEFERRED)
    if (channel.drm != null) return SportsProbeResult(SportsProbeStatus.PROTECTED)
    // Addon link resolution still uses the upstream blocking addon HTTP helper. Until that
    // resolver has a cancellable owned boundary, do not open it from an optional guide check.
    if (AddonChannels.isRef(channel.url)) return SportsProbeResult(SportsProbeStatus.UNVERIFIED)
    val began = TimeSource.Monotonic.markNow()
    val request = withTimeoutOrNull(SPORTS_PROBE_TIMEOUT_MS) { LiveTvPlayback.requestFor(channel, probeMimeType = false) }
        ?: return SportsProbeResult(SportsProbeStatus.DEFERRED)
    currentCoroutineContext().ensureActive()
    if (!current()) return SportsProbeResult(SportsProbeStatus.DEFERRED)
    if ((!request.url.startsWith("http://", true) && !request.url.startsWith("https://", true)) || request.streamType == "dash")
        return SportsProbeResult(SportsProbeStatus.UNVERIFIED)
    val left = SPORTS_PROBE_TIMEOUT_MS - began.elapsedNow().inWholeMilliseconds
    if (left <= 0) return SportsProbeResult(SportsProbeStatus.DEFERRED)
    val first = probeSportsSource(SportsProbeSource(request.url, request.headers, request.streamType, request.mediaPolicy, left))
    if (first.detail != SPORTS_PROBE_UNKNOWN_FORMAT || request.streamType != null || !current()) return first
    val remaining = SPORTS_PROBE_TIMEOUT_MS - began.elapsedNow().inWholeMilliseconds
    if (remaining < 1_500) return first
    val fallback = probeSportsSource(SportsProbeSource(request.url, request.headers, "hls", request.mediaPolicy, remaining))
    return if (fallback.detail == SPORTS_PROBE_UNKNOWN_FORMAT) first else fallback
}
