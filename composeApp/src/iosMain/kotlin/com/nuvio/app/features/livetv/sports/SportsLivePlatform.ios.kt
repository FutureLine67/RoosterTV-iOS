package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.notifications.IosNotificationAuthorization
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationInterruptionLevel
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.concurrent.Volatile

private const val sportsLiveNotificationId = "sports-live-score"

private data class SportsLiveNotice(
    val title: String,
    val text: String,
    val openUrl: String?,
)

internal actual object SportsLivePlatform {
    private val center = UNUserNotificationCenter.currentNotificationCenter()

    @Volatile private var currentNotice: SportsLiveNotice? = null

    actual val supported: Boolean = true

    actual fun show(title: String, text: String, openUrl: String?): Boolean {
        if (!IosNotificationAuthorization.isAuthorized()) return false

        val notice = SportsLiveNotice(title, text, openUrl)
        if (currentNotice == notice) return true
        currentNotice = notice

        val content = UNMutableNotificationContent().apply {
            setTitle(notice.title)
            setBody(notice.text)
            setUserInfo(notice.openUrl?.let { mapOf("deeplink" to it) } ?: emptyMap<Any?, Any>())
            // This notification is the changing live-score row; goal alerts use their own requests.
            setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelPassive)
        }
        val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(
            timeInterval = 1.0,
            repeats = false,
        )
        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = sportsLiveNotificationId,
            content = content,
            trigger = trigger,
        )

        center.removePendingNotificationRequestsWithIdentifiers(listOf(sportsLiveNotificationId))
        center.removeDeliveredNotificationsWithIdentifiers(listOf(sportsLiveNotificationId))
        center.addNotificationRequest(request) { error ->
            if (error != null && currentNotice == notice) currentNotice = null
        }
        return true
    }

    actual fun stop() {
        currentNotice = null
        center.removePendingNotificationRequestsWithIdentifiers(listOf(sportsLiveNotificationId))
        center.removeDeliveredNotificationsWithIdentifiers(listOf(sportsLiveNotificationId))
    }

    actual fun openNotificationSettings() {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
        UIApplication.sharedApplication.openURL(
            url = url,
            options = emptyMap<Any?, Any>(),
            completionHandler = { _ -> },
        )
    }
}
