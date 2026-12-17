package com.nuvio.app.features.livetv.reminders

import com.nuvio.app.features.livetv.LiveTvAlarms
import com.nuvio.app.features.livetv.LiveTvDeepLinks
import com.nuvio.app.features.livetv.record.LocalAlarmScope
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository

import com.nuvio.app.features.livetv.model.ChannelPlacement
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.model.Reminder
import com.nuvio.app.features.livetv.record.RecordingPlatform
import com.nuvio.app.features.livetv.record.RecordingRules
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.livetv.calendar.CalendarPlanCommitResult
import com.nuvio.app.features.livetv.calendar.CalendarPlanRejection
import com.nuvio.app.features.livetv.sports.clockText
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_notifications_permission_disabled
import org.jetbrains.compose.resources.getString

/**
 * "Remind me" on a show in the guide. The reminders themselves live in Live TV's preferences
 * under the TV's "reminders" key (so they sync and round-trip through the Drive backup); this
 * sets an alarm for each one, a little before the show (Settings → Live TV → Reminders → lead),
 * and posts a notification whose Open plays the channel. The TV app shows a pop-up instead.
 */
@OptIn(FlowPreview::class)
internal object LiveTvReminders {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs = LiveTvPreferences
    @Volatile private var started = false

    /** Reminder id -> when its alarm is set for. */
    private val armed = HashMap<String, Long>()
    private val lock = kotlinx.atomicfu.locks.SynchronizedObject()

    /** The id an alarm and a notification use for a reminder. */
    fun idOf(r: Reminder): String = r.channelKey + "|" + r.startMs

    fun parseId(id: String): Pair<String, Long>? {
        val i = id.lastIndexOf('|')
        if (i <= 0) return null
        return id.substring(0, i) to (id.substring(i + 1).toLongOrNull() ?: return null)
    }

    /** When a reminder rings: [leadMs] before the show, or straight away when that's already passed. */
    fun fireTime(startMs: Long, leadMs: Long, now: Long): Long = maxOf(startMs - leadMs, now + 1_000L)

    /** A reminder is still worth ringing until a little after the show has started. */
    fun isDue(startMs: Long, now: Long, graceMs: Long = 10 * MINUTE): Boolean = startMs + graceMs > now

    /** "Starting now", "Starting in a minute", "Starting in 5 minutes". */
    fun heading(startMs: Long, now: Long): String {
        val mins = ((startMs - now) / MINUTE).toInt()
        return when {
            mins <= 0 -> "Starting now"
            mins == 1 -> "Starting in a minute"
            else -> "Starting in $mins minutes"
        }
    }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            combine(
                prefs.userState.map { it.reminders }.distinctUntilChanged(),
                prefs.reminderLeadMinutes,
                LiveTvRepository.guideGeneration,
            ) { reminders, lead, _ -> reminders to lead }
                .debounce(1_000)
                .collect { (reminders, lead) -> runCatching { rearm(reminders, lead * MINUTE) } }
        }
    }

    internal suspend fun rearm(
        reminders: List<Reminder>,
        leadMs: Long,
        now: Long = LiveTvClock.nowMs(),
        force: Boolean = false,
        useGuideSnapshot: Boolean = true,
    ) {
        runCatching { prefs.pruneReminders(now) }
        val reconciledReminders = if (useGuideSnapshot && LiveTvRepository.guideGeneration.value > 0) {
            refreshFromCurrentGuide(reminders, now)
        } else {
            reminders
        }
        val wanted = reconciledReminders.filter { isDue(it.startMs, now) }.associateBy { idOf(it) }
        val (gone, toSet) = kotlinx.atomicfu.locks.synchronized(lock) {
            val g = armed.keys.filter { it !in wanted }
            g.forEach { armed.remove(it) }
            val t = ArrayList<Pair<String, Long>>()
            wanted.forEach { (id, r) ->
                val at = fireTime(r.startMs, leadMs, now)
                if (force || armed[id] != at) t += id to at
            }
            g to t
        }
        gone.forEach { runCatching { RecordingPlatform.cancelAlarm(LiveTvAlarms.REMINDER + it) } }
        toSet.forEach { (id, at) ->
            val reminder = wanted[id] ?: return@forEach
            val accepted = runCatching {
                RecordingPlatform.scheduleAlarm(LiveTvAlarms.REMINDER + id, at) {
                    prefs.reminderLeadMinutes.value * MINUTE == leadMs &&
                        prefs.currentUserState().reminders.any { idOf(it) == id && it.startMs == reminder.startMs } &&
                        isDue(reminder.startMs, LiveTvClock.nowMs())
                }
            }
                .getOrDefault(false)
            if (accepted) kotlinx.atomicfu.locks.synchronized(lock) { armed[id] = at }
        }
        RecordingPlatform.reconcileAlarmRequests(
            LocalAlarmScope.PROGRAMME_REMINDER,
            wanted.keys.mapTo(HashSet()) { LiveTvAlarms.REMINDER + it },
        )
    }

    private suspend fun refreshFromCurrentGuide(reminders: List<Reminder>, now: Long): List<Reminder> {
        if (reminders.isEmpty()) return reminders
        val channels = reminders.mapTo(LinkedHashSet()) { it.channelKey }
        val coverage = runCatching {
            LiveTvRepository.guideCoverageListings(channels, now - 30 * MINUTE, now + 14 * DAY)
        }.getOrNull() ?: return reminders
        val programs = runCatching {
            LiveTvRepository.programsIn(channels, now - 30 * MINUTE, now + 14 * DAY)
        }.getOrNull() ?: return reminders

        return reminders.mapNotNull { reminder ->
            val listings = programs[reminder.channelKey].orEmpty()
                .filterNot { LiveTvRepository.isPlaceholderTitle(it.title) }
            val exact = listings.firstOrNull { it.startMs == reminder.startMs }
            val normalizedTitle = RecordingRules.normalizeTitle(reminder.title)
            val match = exact?.takeIf { RecordingRules.normalizeTitle(it.title) == normalizedTitle }
                ?: listings.asSequence()
                .filter { RecordingRules.normalizeTitle(it.title) == normalizedTitle }
                .filter { kotlin.math.abs(it.startMs - reminder.startMs) <= 24 * HOUR }
                .minByOrNull { kotlin.math.abs(it.startMs - reminder.startMs) }
            if (match == null) {
                val coveringRows = coverage[reminder.channelKey].orEmpty().filter {
                    it.startMs <= reminder.startMs && it.stopMs > reminder.startMs
                }
                if (exact != null || coveringRows.any { LiveTvRepository.isPlaceholderTitle(it.title) }) {
                    prefs.removeReminder(reminder.channelKey, reminder.startMs)
                    null
                } else {
                    reminder
                }
            } else {
                val updated = reminder.copy(title = match.title, startMs = match.startMs)
                if (updated != reminder) prefs.replaceReminder(reminder, updated)
                updated
            }
        }
    }

    fun reconcileNow() {
        start()
        scope.launch {
            rearm(prefs.currentUserState().reminders, prefs.reminderLeadMinutes.value * MINUTE, force = true)
        }
    }

    /** The alarm for reminder [id] went off: a notification, and the reminder is done. */
    fun fire(id: String) {
        val (key, start) = parseId(id) ?: return
        kotlinx.atomicfu.locks.synchronized(lock) { armed.remove(id) }
        val r = prefs.currentUserState().reminders.firstOrNull { it.channelKey == key && it.startMs == start } ?: return
        val now = LiveTvClock.nowMs()
        if (isDue(r.startMs, now)) {
            RecordingPlatform.notifyReminder(
                LiveTvAlarms.REMINDER + id,
                heading(r.startMs, now),
                "${r.title} · ${r.channelName} · ${clockText(r.startMs)}",
                LiveTvDeepLinks.channelUrl(r.channelKey),
                important = true,
            )
        }
        prefs.removeReminder(key, start)
    }

    /** Sets or clears a reminder from the guide. */
    fun toggle(r: Reminder): Boolean {
        val base = ChannelPlacement.baseKeyOf(r.channelKey)
        val has = prefs.currentUserState().reminders.any { it.channelKey == base && it.startMs == r.startMs }
        if (has) {
            prefs.removeReminder(r.channelKey, r.startMs)
        } else {
            prefs.addReminder(r)
            scope.launch {
                val currentlyAllowed = runCatching {
                    EpisodeReleaseNotificationPlatform.notificationsAuthorized()
                }.getOrDefault(false)
                if (!currentlyAllowed) {
                    val allowed = runCatching { EpisodeReleaseNotificationPlatform.requestAuthorization() }.getOrDefault(false)
                    if (allowed) reconcileNow() else {
                        NuvioToastController.show(getString(Res.string.settings_notifications_permission_disabled))
                    }
                }
            }
        }

        return !has
    }

    fun isSet(channelKey: String, startMs: Long): Boolean =
        prefs.currentUserState().reminders.any { it.channelKey == ChannelPlacement.baseKeyOf(channelKey) && it.startMs == startMs }

    /** New phone plans consume intent only after both the definition and its alarm are accepted. */
    internal suspend fun armCalendarPlan(reminder: Reminder, current: () -> Boolean): CalendarPlanCommitResult {
        val id = idOf(reminder)
        fun admitted() = current() && reminder.startMs > LiveTvClock.nowMs() &&
            prefs.currentUserState().reminders.any { idOf(it) == id } && RecordingPlatform.notificationsAllowed()
        if (!current()) return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.STALE)
        if (reminder.startMs <= LiveTvClock.nowMs()) return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.PAST)
        if (!RecordingPlatform.canScheduleExact() || !RecordingPlatform.notificationsAllowed())
            return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.PERMISSION)
        if (!admitted()) return CalendarPlanCommitResult.Rejected(CalendarPlanRejection.STALE)
        val at = fireTime(reminder.startMs, prefs.reminderLeadMinutes.value * MINUTE, LiveTvClock.nowMs())
        val accepted = runCatching {
            RecordingPlatform.scheduleCalendarAlarm(LiveTvAlarms.REMINDER + id, at, ::admitted)
        }.getOrDefault(false)
        if (!accepted) return CalendarPlanCommitResult.Rejected(when {
            !RecordingPlatform.canScheduleExact() || !RecordingPlatform.notificationsAllowed() -> CalendarPlanRejection.PERMISSION
            !current() -> CalendarPlanRejection.STALE
            reminder.startMs <= LiveTvClock.nowMs() -> CalendarPlanRejection.PAST
            else -> CalendarPlanRejection.UNAVAILABLE
        })
        kotlinx.atomicfu.locks.synchronized(lock) { armed[id] = at }
        return CalendarPlanCommitResult.AlreadyPresent(id)
    }

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR
}
