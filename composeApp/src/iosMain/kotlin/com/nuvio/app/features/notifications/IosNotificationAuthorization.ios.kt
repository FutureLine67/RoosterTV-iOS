package com.nuvio.app.features.notifications

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.concurrent.Volatile

internal object IosNotificationAuthorization {
    private const val refreshIntervalSeconds = 5.0
    private val center = UNUserNotificationCenter.currentNotificationCenter()

    @Volatile private var authorized = false
    @Volatile private var checkedAtSeconds = 0.0
    @Volatile private var refreshInFlight = false

    fun isAuthorized(): Boolean {
        refreshIfStale()
        return authorized
    }

    fun check(onResult: (Boolean) -> Unit) {
        center.getNotificationSettingsWithCompletionHandler { settings ->
            val allowed = settings?.authorizationStatus.let(::isAllowedStatus)
            cache(allowed)
            onResult(allowed)
        }
    }

    fun request(onResult: (Boolean) -> Unit) {
        center.requestAuthorizationWithOptions(
            options = UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge,
        ) { granted, _ ->
            cache(granted)
            onResult(granted)
        }
    }

    private fun refreshIfStale() {
        val now = NSDate().timeIntervalSince1970
        if (refreshInFlight || now - checkedAtSeconds < refreshIntervalSeconds) return
        refreshInFlight = true
        check { }
    }

    private fun cache(value: Boolean) {
        authorized = value
        checkedAtSeconds = NSDate().timeIntervalSince1970
        refreshInFlight = false
    }

    private fun isAllowedStatus(status: platform.UserNotifications.UNAuthorizationStatus?): Boolean =
        status == UNAuthorizationStatusAuthorized ||
            status == UNAuthorizationStatusProvisional ||
            status == UNAuthorizationStatusEphemeral
}
