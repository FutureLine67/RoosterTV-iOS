package com.nuvio.app.features.notifications

import com.nuvio.app.core.storage.ProfileScopedKey
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import platform.UserNotifications.UNNotificationAttachment
import platform.UserNotifications.UNCalendarNotificationTrigger
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import kotlin.coroutines.resume

@OptIn(ExperimentalForeignApi::class)
internal actual object EpisodeReleaseNotificationPlatform {
    private const val scheduledIdsKey = "episode_release_notification_scheduled_ids"
    private const val attachmentDirectoryName = "episode_release_notification_attachments"
    private val httpClient = HttpClient(Darwin) {
        install(HttpTimeout) {
            requestTimeoutMillis = 15_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 15_000
        }
    }

    actual suspend fun notificationsAuthorized(): Boolean = suspendCancellableCoroutine { continuation ->
        IosNotificationAuthorization.check(continuation::resume)
    }

    actual suspend fun requestAuthorization(): Boolean = suspendCancellableCoroutine { continuation ->
        IosNotificationAuthorization.request(continuation::resume)
    }

    actual suspend fun scheduleEpisodeReleaseNotifications(
        requests: List<EpisodeReleaseNotificationRequest>,
    ): EpisodeReleaseNotificationScheduleResult {
        if (!notificationsAuthorized()) {
            reconcilePendingReleaseRequests(emptySet())
            return EpisodeReleaseNotificationScheduleResult(scheduledCount = 0, failedCount = requests.size)
        }

        val calendar = gregorianCalendar()
        val validRequests = mutableListOf<Pair<EpisodeReleaseNotificationRequest, NSDateComponents>>()
        var failedCount = 0
        requests.forEach { request ->
            val components = buildDateComponents(request.releaseDateIso, calendar)
            if (components == null) {
                failedCount += 1
                return@forEach
            }
            val scheduledDate = calendar.dateFromComponents(components)
            if (scheduledDate == null) {
                failedCount += 1
                return@forEach
            }
            if (scheduledDate.timeIntervalSince1970 <= NSDate().timeIntervalSince1970) return@forEach
            validRequests += request to components
        }
        val desiredIds = validRequests.mapTo(HashSet()) { it.first.requestId }
        reconcilePendingReleaseRequests(desiredIds)

        val scheduledIds = mutableListOf<String>()

        validRequests.forEach { (request, dateComponents) ->
            val content = buildNotificationContent(request)
            val trigger = UNCalendarNotificationTrigger.triggerWithDateMatchingComponents(
                dateComponents = dateComponents,
                repeats = false,
            )
            val notificationRequest = UNNotificationRequest.requestWithIdentifier(
                identifier = request.requestId,
                content = content,
                trigger = trigger,
            )
            if (addRequest(notificationRequest)) scheduledIds += request.requestId else failedCount += 1
        }

        NSUserDefaults.standardUserDefaults.setObject(
            scheduledIds.joinToString(separator = "|"),
            forKey = ProfileScopedKey.of(scheduledIdsKey),
        )
        return EpisodeReleaseNotificationScheduleResult(
            scheduledCount = scheduledIds.size,
            failedCount = failedCount,
        )
    }

    actual suspend fun clearScheduledEpisodeReleaseNotifications() {
        val identifiers = (trackedScheduledIds() + pendingRequests()
            .map { it.identifier }
            .filter { it.startsWith("episode-release-") }).distinct()
        if (identifiers.isNotEmpty()) {
            val center = UNUserNotificationCenter.currentNotificationCenter()
            center.removePendingNotificationRequestsWithIdentifiers(identifiers)
            center.removeDeliveredNotificationsWithIdentifiers(identifiers)
        }
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(scheduledIdsKey))
    }

    actual suspend fun showTestNotification(request: EpisodeReleaseNotificationRequest) {
        val content = buildNotificationContent(request)
        val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(
            timeInterval = 1.0,
            repeats = false,
        )
        val notificationRequest = UNNotificationRequest.requestWithIdentifier(
            identifier = request.requestId,
            content = content,
            trigger = trigger,
        )
        check(addRequest(notificationRequest)) { "The notification service rejected the test notification" }
    }


    private fun trackedScheduledIds(): List<String> =
        NSUserDefaults.standardUserDefaults
            .stringForKey(ProfileScopedKey.of(scheduledIdsKey))
            ?.split('|')
            ?.filter { value -> value.isNotBlank() }
            .orEmpty()

    private suspend fun buildNotificationContent(request: EpisodeReleaseNotificationRequest): UNMutableNotificationContent =
        UNMutableNotificationContent().apply {
            setTitle(request.notificationTitle)
            setBody(request.notificationBody)
            setUserInfo(mapOf("deeplink" to request.deepLinkUrl))
            attachmentFor(request)?.let { attachment ->
                setAttachments(listOf(attachment))
            }
        }

    private suspend fun attachmentFor(request: EpisodeReleaseNotificationRequest): UNNotificationAttachment? {
        val imageUrl = request.backdropUrl?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val localUrl = downloadBackdropToTemporaryFile(
            requestId = request.requestId,
            imageUrl = imageUrl,
        ) ?: return null

        return UNNotificationAttachment.attachmentWithIdentifier(
            request.requestId,
            localUrl,
            null as Map<Any?, *>?,
            null,
        )
    }

    private suspend fun downloadBackdropToTemporaryFile(
        requestId: String,
        imageUrl: String,
    ): NSURL? {
        val bytes: ByteArray = runCatching {
            httpClient.get(imageUrl).body<ByteArray>()
        }.getOrNull() ?: return null

        val directoryPath = NSTemporaryDirectory().trimEnd('/') + "/" + attachmentDirectoryName
        NSFileManager.defaultManager.createDirectoryAtPath(
            path = directoryPath,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )

        val fileExtension = imageUrl.substringAfterLast('.', "jpg")
            .substringBefore('?')
            .takeIf { extension -> extension.length in 2..5 }
            ?: "jpg"
        val filePath = "$directoryPath/$requestId.$fileExtension"
        val fileUrl = NSURL.fileURLWithPath(filePath)
        val wrote = bytes.writeToFile(filePath)
        if (!wrote) return null
        return fileUrl
    }

    private fun ByteArray.writeToFile(path: String): Boolean =
        usePinned { pinned ->
            val file = fopen(path, "wb") ?: return false
            try {
                val written = fwrite(
                    pinned.addressOf(0),
                    1.convert(),
                    size.convert(),
                    file,
                )
                written.toLong() == size.toLong()
            } finally {
                fclose(file)
            }
        }

    private fun gregorianCalendar(): NSCalendar {
        val timeZone = NSCalendar.currentCalendar.timeZone
        val calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
            ?: error("Could not create the Gregorian notification calendar")
        return calendar.apply {
            setTimeZone(timeZone)
        }
    }

    private fun buildDateComponents(releaseDateIso: String, calendar: NSCalendar): NSDateComponents? {
        val date = episodeReleaseLocalDateTime(releaseDateIso) ?: return null
        return NSDateComponents().apply {
            this.year = date.year.toLong()
            this.month = date.month.toLong()
            this.day = date.day.toLong()
            this.hour = date.hour.toLong()
            this.minute = date.minute.toLong()
            this.second = 0
            this.calendar = calendar
            setTimeZone(calendar.timeZone)
        }
    }

    private suspend fun addRequest(request: UNNotificationRequest): Boolean = suspendCancellableCoroutine { continuation ->
        UNUserNotificationCenter.currentNotificationCenter().addNotificationRequest(request) { error ->
            if (continuation.isActive) continuation.resume(error == null)
        }
    }

    private suspend fun pendingRequests(): List<UNNotificationRequest> = suspendCancellableCoroutine { continuation ->
        UNUserNotificationCenter.currentNotificationCenter().getPendingNotificationRequestsWithCompletionHandler { requests ->
            if (continuation.isActive) continuation.resume(requests?.filterIsInstance<UNNotificationRequest>().orEmpty())
        }
    }

    private suspend fun reconcilePendingReleaseRequests(desiredIds: Set<String>) {
        val staleIds = pendingRequests().mapNotNull { request ->
            request.identifier.takeIf { it.startsWith("episode-release-") && it !in desiredIds }
        }
        if (staleIds.isNotEmpty()) {
            UNUserNotificationCenter.currentNotificationCenter()
                .removePendingNotificationRequestsWithIdentifiers(staleIds)
        }
    }
}
