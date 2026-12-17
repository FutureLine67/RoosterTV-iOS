package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.LiveTvAlarms
import com.nuvio.app.features.livetv.LiveTvDeepLinks
import com.nuvio.app.features.livetv.record.acceptedAlarmScheduleTimeAfterAttempt
import com.nuvio.app.features.notifications.IosNotificationAuthorization
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSDate
import platform.Foundation.NSUserDefaults
import platform.Foundation.timeIntervalSince1970
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.coroutines.resume

@OptIn(ExperimentalForeignApi::class)
internal object IosRecordingNotifications {
    private const val scheduledAlarmAtPrefix = "nuvio.alarm.scheduled_at."
    private const val alarmMarkerRetentionMs = 14L * 24 * 60 * 60 * 1_000
    private val alarmScheduleLock = SynchronizedObject()
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()
    private var nextAlarmMutation = 0L
    private val latestAlarmMutation = mutableMapOf<String, Pair<Long, Long?>>()

    suspend fun scheduleAlarm(id: String, atMs: Long, current: () -> Boolean = { true }): Boolean {
        val defaults = NSUserDefaults.standardUserDefaults
        val nowMs = (NSDate().timeIntervalSince1970 * 1_000.0).toLong()
        pruneOldAlarmMarkers(defaults, nowMs)
        val token = synchronized(alarmScheduleLock) {
            nextAlarmMutation += 1L
            latestAlarmMutation[id] = nextAlarmMutation to atMs
            nextAlarmMutation
        }
        if (!current() || !notificationsAuthorized()) return false
        if (synchronized(alarmScheduleLock) { latestAlarmMutation[id]?.first != token } || !current()) return false

        val scheduleKey = scheduledAlarmAtKey(id)
        val previousAtMs = defaults.stringForKey(scheduleKey)?.toLongOrNull()
        if (shouldSuppressAlreadyDueAlarmRearm(previousAtMs, atMs, nowMs)) return true

        val identifier = alarmRequestId(id)
        val (title, body, openUrl) = scheduledNotice(id)
        val important = id.startsWith(LiveTvAlarms.REMINDER) ||
            id.startsWith(LiveTvAlarms.SPORTS) ||
            id.startsWith(LiveTvAlarms.LIVE)
        val content = content(title, body, openUrl, important)
        val seconds = ((atMs / 1000.0) - NSDate().timeIntervalSince1970).coerceAtLeast(1.0)
        val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(timeInterval = seconds, repeats = false)
        val request = UNNotificationRequest.requestWithIdentifier(identifier = identifier, content = content, trigger = trigger)
        val accepted = addRequest(request)

        return synchronized(alarmScheduleLock) {
            val latest = latestAlarmMutation[id]
            if (latest?.first != token) {
                if (latest?.second == null) center.removePendingNotificationRequestsWithIdentifiers(listOf(identifier))
                return@synchronized false
            }
            if (!current()) {
                if (latestAlarmMutation[id]?.first == token) {
                    center.removePendingNotificationRequestsWithIdentifiers(listOf(identifier))
                    defaults.removeObjectForKey(scheduleKey)
                }
                return@synchronized false
            }
            if (!accepted) {
                // A rejected replacement must not leave an older trigger behind under the same id.
                if (previousAtMs != atMs) center.removePendingNotificationRequestsWithIdentifiers(listOf(identifier))
                acceptedAlarmScheduleTimeAfterAttempt(previousAtMs, atMs, accepted = false)?.let { previous ->
                    defaults.setObject(previous.toString(), forKey = scheduleKey)
                } ?: defaults.removeObjectForKey(scheduleKey)
                return@synchronized false
            }

            val acceptedAt = acceptedAlarmScheduleTimeAfterAttempt(previousAtMs, atMs, accepted = true)
            if (acceptedAt != null) defaults.setObject(acceptedAt.toString(), forKey = scheduleKey)
            true
        }
    }

    fun cancelAlarm(id: String) {
        synchronized(alarmScheduleLock) {
            val identifier = alarmRequestId(id)
            nextAlarmMutation += 1L
            latestAlarmMutation[id] = nextAlarmMutation to null
            center.removePendingNotificationRequestsWithIdentifiers(listOf(identifier))
            center.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
            NSUserDefaults.standardUserDefaults.removeObjectForKey(scheduledAlarmAtKey(id))
        }
    }

    suspend fun reconcileAlarmRequests(scope: LocalAlarmScope, desiredIds: Set<String>) {
        val requests = pendingRequests()
        val staleIdentifiers = requests.mapNotNull { request ->
            val identifier = request.identifier
            if (!identifier.startsWith("nuvio.alarm.")) return@mapNotNull null
            val id = identifier.removePrefix("nuvio.alarm.")
            if (belongsToScope(id, scope) && id !in desiredIds) identifier else null
        }
        if (staleIdentifiers.isEmpty()) return
        synchronized(alarmScheduleLock) {
            staleIdentifiers.forEach { identifier ->
                val id = identifier.removePrefix("nuvio.alarm.")
                nextAlarmMutation += 1L
                latestAlarmMutation[id] = nextAlarmMutation to null
                NSUserDefaults.standardUserDefaults.removeObjectForKey(scheduledAlarmAtKey(id))
            }
            center.removePendingNotificationRequestsWithIdentifiers(staleIdentifiers)
        }
    }

    fun notify(id: String, title: String, text: String) {
        post("nuvio.recording.$id", content(title, text, null, important = false))
    }

    fun notifyReminder(id: String, title: String, text: String, openUrl: String?, important: Boolean) {
        post("nuvio.reminder.$id", content(title, text, openUrl, important))
    }

    fun cancelNotification(id: String) {
        listOf("nuvio.recording.$id", "nuvio.reminder.$id").forEach { identifier ->
            center.removePendingNotificationRequestsWithIdentifiers(listOf(identifier))
            center.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
        }
    }

    private fun post(identifier: String, content: UNMutableNotificationContent) {
        center.removePendingNotificationRequestsWithIdentifiers(listOf(identifier))
        center.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
        center.addNotificationRequest(
            UNNotificationRequest.requestWithIdentifier(identifier = identifier, content = content, trigger = null),
        ) { _ -> }
    }

    private suspend fun notificationsAuthorized(): Boolean = suspendCancellableCoroutine { continuation ->
        IosNotificationAuthorization.check { allowed ->
            if (continuation.isActive) continuation.resume(allowed)
        }
    }

    private suspend fun addRequest(request: UNNotificationRequest): Boolean = suspendCancellableCoroutine { continuation ->
        center.addNotificationRequest(request) { error ->
            if (continuation.isActive) continuation.resume(error == null)
        }
    }

    private suspend fun pendingRequests(): List<UNNotificationRequest> = suspendCancellableCoroutine { continuation ->
        center.getPendingNotificationRequestsWithCompletionHandler { requests ->
            if (continuation.isActive) {
                continuation.resume(requests?.filterIsInstance<UNNotificationRequest>().orEmpty())
            }
        }
    }

    private fun belongsToScope(id: String, scope: LocalAlarmScope): Boolean = when (scope) {
        LocalAlarmScope.RECORDING -> !id.startsWith(LiveTvAlarms.REMINDER) &&
            !id.startsWith(LiveTvAlarms.SPORTS) && !id.startsWith(LiveTvAlarms.LIVE)
        LocalAlarmScope.PROGRAMME_REMINDER -> id.startsWith(LiveTvAlarms.REMINDER)
        LocalAlarmScope.SPORTS_REMINDER -> id.startsWith(LiveTvAlarms.SPORTS)
        LocalAlarmScope.TEAM_KICKOFF -> id.startsWith(LiveTvAlarms.LIVE)
    }

    private fun content(
        title: String,
        text: String,
        openUrl: String?,
        important: Boolean,
    ): UNMutableNotificationContent = UNMutableNotificationContent().apply {
        setTitle(title)
        setBody(text)
        if (openUrl != null) setUserInfo(mapOf("deeplink" to openUrl))
        if (important) setSound(UNNotificationSound.defaultSound())
    }

    private fun scheduledNotice(id: String): Triple<String, String, String?> = when {
        id.startsWith(LiveTvAlarms.REMINDER) -> {
            val payload = id.removePrefix(LiveTvAlarms.REMINDER)
            val delimiter = payload.lastIndexOf('|')
            val url = payload.takeIf { delimiter > 0 }
                ?.substring(0, delimiter)
                ?.let(LiveTvDeepLinks::channelUrl)
            Triple("Live TV reminder", "A programme you asked about is starting soon.", url)
        }
        id.startsWith(LiveTvAlarms.SPORTS) -> {
            val eventId = id.removePrefix(LiveTvAlarms.SPORTS)
            Triple("Game reminder", "A game you follow is starting soon.", LiveTvDeepLinks.sportsGameUrl(eventId))
        }
        id.startsWith(LiveTvAlarms.LIVE) -> {
            val eventId = id.removePrefix(LiveTvAlarms.LIVE)
            Triple("Game starting", "A game from your teams is starting. Open Nuvio for scores.", LiveTvDeepLinks.sportsGameUrl(eventId))
        }
        else -> Triple(
            "Recording due",
            "Open Nuvio to start this scheduled recording. iOS cannot start recordings in the background.",
            null,
        )
    }

    private fun alarmRequestId(id: String) = "nuvio.alarm.$id"

    private fun scheduledAlarmAtKey(id: String) = "$scheduledAlarmAtPrefix$id"

    private fun pruneOldAlarmMarkers(defaults: NSUserDefaults, nowMs: Long) {
        val oldestRetainedAt = nowMs - alarmMarkerRetentionMs
        defaults.dictionaryRepresentation().keys.forEach { rawKey ->
            val key = rawKey as? String ?: return@forEach
            if (!key.startsWith(scheduledAlarmAtPrefix)) return@forEach
            val scheduledAtMs = defaults.stringForKey(key)?.toLongOrNull()
            if (scheduledAtMs == null || scheduledAtMs < oldestRetainedAt) {
                defaults.removeObjectForKey(key)
            }
        }
    }
}
