package com.nuvio.app.features.livetv.calendar

import com.nuvio.app.features.livetv.data.EpgStore
import com.nuvio.app.features.livetv.data.LiveTvDirs
import com.nuvio.app.features.livetv.data.LiveTvFiles
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.model.Reminder
import com.nuvio.app.features.livetv.record.LiveTvRecordingScheduler
import com.nuvio.app.features.livetv.record.RecordingPlatform
import com.nuvio.app.features.livetv.reminders.LiveTvReminders
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** No startup hook, provider open, metadata refresh, timer sweep or restored-job path. */
@OptIn(ExperimentalUuidApi::class)
internal object CalendarPhonePlans {
    private const val FILE = "calendar_phone_plans_v1.json"
    val available: Boolean get() = RecordingPlatform.available

    fun owner(): CalendarPhonePlanOwner? {
        val state = ProfileRepository.state.value
        val p = state.activeProfile ?: return null
        if (!state.isLoaded || p.profileIndex != ProfileRepository.activeProfileId ||
            p.profileIndex != LiveTvPreferences.activeProfile.value) return null
        return CalendarPhonePlanOwner.of(p.userId, p.id, p.profileIndex)
    }

    private val effects = object : CalendarPhonePlanEffects {
        override suspend fun ensure(owner: CalendarPhonePlanOwner, plan: CalendarPhonePlan,
            entry: CalendarEntry, hit: CalendarGuideHit, current: () -> Boolean): CalendarPlanCommitResult {
            if (!current()) return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.STALE)
            val channel = CalendarGuideSessions.currentChannel(hit.channelKey)
                ?: return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.UNAVAILABLE)
            val rawStart = hit.guideStartMs ?: return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.UNAVAILABLE)
            // Re-read the exact cached row, rather than authorizing a synthetic saved-channel match.
            val raw = EpgStore.program(channel.key, rawStart)
                ?: return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.STALE)
            val shift = LiveTvPreferences.currentSettings().epgOffsetMinutes * 60_000L
            if (raw.startMs + shift != hit.startMs || raw.stopMs + shift != hit.stopMs || raw.title != hit.program.title ||
                !CalendarGuide.admitsPhonePlan(entry, raw) || !current())
                return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.STALE)
            return if (plan.kind == CalendarPhonePlanKind.REMIND) {
                if (!RecordingPlatform.notificationsAllowed() || !RecordingPlatform.canScheduleExact())
                    CalendarPlanCommitResult.Rejected(CalendarPlanRejection.PERMISSION)
                else {
                    val reminder = Reminder(channel.key, channel.name, hit.program.title.ifBlank { entry.title }, hit.startMs)
                    val saved = LiveTvPreferences.ensureCalendarReminder(owner.index, reminder, current)
                    if (saved is CalendarPlanCommitResult.Rejected) saved else {
                        val armed = LiveTvReminders.armCalendarPlan(reminder, current)
                        if (armed is CalendarPlanCommitResult.Rejected) armed else saved
                    }
                }
            } else LiveTvRecordingScheduler.ensureCalendarPlan(owner.index, plan.token,
                "${plan.token}|${plan.episodeKey(entry)}", channel, hit.program, rawStart, current)
        }
        override suspend fun cancelRecordings(token: String, current: () -> Boolean): Boolean =
            LiveTvRecordingScheduler.cancelCalendarPlan(token, current)
    }

    internal val ledger = CalendarPhonePlanLedger(
        read = { LiveTvFiles.readSmallAtomic(LiveTvDirs.STATE, FILE, CalendarPhonePlanCodec.MAX_BYTES) },
        exists = { listOf(FILE, "$FILE.bak", "$FILE.new").any { LiveTvFiles.exists(LiveTvDirs.STATE, it) } },
        write = { text, current -> LiveTvFiles.writeSmallAtomic(LiveTvDirs.STATE, FILE, text, current) },
        effects = effects, newToken = { Uuid.random().toString() })
    val state get() = ledger.state

    suspend fun add(expected: CalendarPhonePlanOwner, entry: CalendarEntry, kind: CalendarPhonePlanKind,
        current: () -> Boolean): Boolean = withContext(Dispatchers.Default) {
        ledger.add(expected, entry, kind, LiveTvClock.nowMs()) { available && owner() == expected && current() }
    }
    suspend fun remove(expected: CalendarPhonePlanOwner, id: String, current: () -> Boolean): Boolean = withContext(Dispatchers.Default) {
        ledger.remove(expected, id) { available && owner() == expected && current() }
    }

    /** Called only by an existing visible Calendar/Home consumer; cancellation revokes admission. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun runVisible() = withContext(Dispatchers.Default) {
        // The visible owner launches on Compose Main. Guide reads, acknowledged preference
        // commits and private ledger fsyncs belong to this cancellable worker instead.
        if (!available) return@withContext
        val context = currentCoroutineContext()
        merge(ProfileRepository.state.map { Unit }, LiveTvPreferences.activeProfile.map { Unit },
            CalendarRepository.guideSources.map { Unit }, CalendarGuide.hits.map { Unit },
            LiveTvRepository.guideGeneration.map { Unit },
            LiveTvPreferences.settings.map { Triple(it.epgOffsetMinutes, it.parentalPin, it.lockAdultContent) }.distinctUntilChanged().map { Unit },
            LiveTvPreferences.userState.map { listOf(it.favorites, it.hiddenChannels, it.hiddenGroups, it.hiddenPlaylists, it.lockedGroups) }.distinctUntilChanged().map { Unit },
            LiveTvPreferences.playlists.map { Unit }, ParentalControls.unlocked.map { Unit },
            VideoPlaying.open.map { Unit }, ledger.state.map { it.owner to it.plans }.distinctUntilChanged().map { Unit })
            .collectLatest {
                val expected = owner() ?: return@collectLatest
                val sources = CalendarRepository.guideSources.value
                val hits = CalendarGuide.hits.value
                val generation = LiveTvRepository.guideGeneration.value
                val access = CalendarGuideSessions.access()
                val pass = currentCoroutineContext()
                fun current() = context.isActive && pass.isActive && available && owner() == expected &&
                    VideoPlaying.open.value == 0 && sources.profile == expected.index &&
                    CalendarRepository.guideSources.value === sources && CalendarGuide.hits.value === hits &&
                    LiveTvRepository.guideGeneration.value == generation && CalendarGuideSessions.access() == access
                ledger.show(expected) { owner() == expected && pass.isActive }
                if (current()) ledger.process(expected, (sources.entries.asSequence() + sources.airing.asSequence())
                    .filter { it.key in hits }.distinctBy { it.key }.take(400).toList(),
                    hits, LiveTvClock.nowMs(), ::current)
            }
    }
}
