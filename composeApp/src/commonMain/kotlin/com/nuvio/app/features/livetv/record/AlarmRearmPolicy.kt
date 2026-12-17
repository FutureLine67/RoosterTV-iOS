package com.nuvio.app.features.livetv.record

/**
 * iOS can redeliver a local notification when an already-delivered request is added again with
 * the same identifier. A rearm that moves an expired trigger to "now" is a catch-up retry, so
 * suppress it when that identifier already had a trigger time in the past. A genuinely future
 * reschedule remains allowed.
 */
internal fun shouldSuppressAlreadyDueAlarmRearm(
    previousScheduledAtMs: Long?,
    requestedAtMs: Long,
    nowMs: Long,
    immediateWindowMs: Long = 5_000L,
): Boolean = previousScheduledAtMs != null &&
    previousScheduledAtMs <= nowMs &&
    requestedAtMs <= nowMs + immediateWindowMs

/** Failed OS adds must not advance the marker used by [shouldSuppressAlreadyDueAlarmRearm]. */
internal fun acceptedAlarmScheduleTimeAfterAttempt(
    previousAcceptedAtMs: Long?,
    requestedAtMs: Long,
    accepted: Boolean,
): Long? = if (accepted) requestedAtMs else previousAcceptedAtMs
