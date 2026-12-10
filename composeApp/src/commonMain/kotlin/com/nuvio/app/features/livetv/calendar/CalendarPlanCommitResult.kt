package com.nuvio.app.features.livetv.calendar

/** A display message or a changed in-memory flow is never a durable scheduling acknowledgment. */
internal sealed interface CalendarPlanCommitResult {
    data class Created(val id: String) : CalendarPlanCommitResult
    data class AlreadyPresent(val id: String) : CalendarPlanCommitResult
    data class Rejected(val reason: CalendarPlanRejection) : CalendarPlanCommitResult
}

internal enum class CalendarPlanRejection { STALE, PAST, PERMISSION, UNAVAILABLE, WRITE_FAILED, LIMIT }
