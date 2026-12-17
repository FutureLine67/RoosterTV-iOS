package com.nuvio.app.features.livetv.record

/** The provider answered a recording's request with an HTTP error. */
internal class RecordingHttpError(val code: Int) : Exception("HTTP $code")

/** A response opened as a plain stream was actually HLS. Reuse its playlist and final address. */
internal class RecordingHlsResponse(val text: String, val finalUrl: String) : Exception("The recording source is HLS")

/** A successful HTTP response contained a provider error page instead of media. */
internal class RecordingContentError(message: String) : Exception(message)

/** The owner of an OS alarm namespace when reconciling saved requests. */
internal enum class LocalAlarmScope { RECORDING, PROGRAMME_REMINDER, SPORTS_REMINDER, TEAM_KICKOFF }

/**
 * What recordings need from the device: files in the app's own storage, a stream copied to a
 * file, the app kept running while it records, alarms for scheduled recordings, notifications.
 */
internal expect object RecordingPlatform {
    /** Canonically composed text for case-insensitive guide title matching. */
    fun composeUnicode(text: String): String

    /** The folder recordings live in (each in a folder of its own). Empty when the platform has none. */
    fun recordingsRoot(): String
    /** Mounted app-managed destinations; network capture still uses internal staging. */
    fun storageChoices(): List<RecordingStorageChoice>
    fun usableSpaceAt(path: String): Long
    fun sameRecordingStorage(a: String, b: String): Boolean
    suspend fun moveRecording(recording: LiveTvRecording, destinationId: String, current: () -> Boolean,
        progress: (Long, Long) -> Unit, publish: (String) -> Boolean): RecordingMoveResult

    /** Every recording folder under the root (absolute paths). */
    fun listRecordingDirs(): List<String>

    /** A real owned child of this device's recording root, never an offline/shared/linked folder. */
    fun ownsRecordingDirectory(path: String, id: String): Boolean

    fun readText(path: String): String?
    fun writeText(path: String, text: String)
    /** Replaces existing metadata only if it still matches [expected]; failure keeps the old file. */
    fun replaceText(path: String, expected: String, text: String)
    fun exists(path: String): Boolean
    fun deleteDir(path: String)
    fun dirSize(path: String): Long
    fun fileSize(path: String): Long

    /** Room left where recordings go. */
    fun usableSpace(): Long

    /** A link the app's player opens for a file on the device. */
    fun playUrl(path: String): String

    /** The platform can write files and open streams (false where recordings aren't built yet). */
    val available: Boolean

    /**
     * Copies the stream at [url] into [path] (appended to when [append]) until it ends or
     * [shouldStop] says so, calling [onProgress] with the bytes written so far now and then.
     * Throws [RecordingHttpError] for an HTTP error, or another exception with a plain-English
     * message when the connection fails. A discovered HLS response throws [RecordingHlsResponse]
     * before writing to the video file, so its already-read playlist can be recorded as media.
     */
    suspend fun download(url: String, headers: Map<String, String>, path: String, append: Boolean, shouldStop: () -> Boolean, mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy? = null, onProgress: (Long) -> Unit)

    /** Reads a small text resource (an HLS playlist) over HTTP. */
    suspend fun fetchText(url: String, headers: Map<String, String>, mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy? = null): String

    /** Like [fetchText], also giving the address it ended up at after redirects (what relative links are measured from). */
    suspend fun fetchTextAt(url: String, headers: Map<String, String>, mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy? = null): Pair<String, String>

    /** Keeps the app running (a foreground service with a notice) while anything records. */
    fun keepAlive(active: Boolean)

    /** Requests an OS alarm and reports whether the platform accepted it. */
    suspend fun scheduleAlarm(id: String, atMs: Long, current: () -> Boolean): Boolean
    suspend fun scheduleCalendarAlarm(id: String, atMs: Long, current: () -> Boolean): Boolean

    /** Removes obsolete OS-owned requests in [scope], while retaining [desiredIds]. */
    suspend fun reconcileAlarmRequests(scope: LocalAlarmScope, desiredIds: Set<String>)

    fun cancelAlarm(id: String)

    /** Whether exact alarms are allowed (Android 12+ asks the person first). */
    fun canScheduleExact(): Boolean

    /** Opens the system page where exact alarms are allowed. */
    fun requestExactAlarms()

    /** Whether the app may show notifications. */
    fun notificationsAllowed(): Boolean

    /** A notification about a recording (one per [id]; a new one with the same id replaces it). */
    fun notify(id: String, title: String, text: String)

    /**
     * A reminder notification (a show or game about to start): tapping it opens [openUrl] in the
     * app (a Live TV link, see LiveTvDeepLinks), or the app itself when null. [important] makes
     * it a heads-up one with sound. One per [id].
     */
    fun notifyReminder(id: String, title: String, text: String, openUrl: String?, important: Boolean)

    /** Takes a notification posted with [notifyReminder] or [notify] down again. */
    fun cancelNotification(id: String)

    /** Whether the device is online right now. */
    fun online(): Boolean
}
