package com.nuvio.app.features.livetv.record

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nuvio.app.features.settings.AppIconPlatform
import com.nuvio.app.features.livetv.sports.probe.LiveChannelProbeLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import com.nuvio.app.features.livetv.record.documents.*

internal actual object RecordingPlatform {
    actual fun composeUnicode(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    internal const val CHANNEL_ID = "livetv_recordings"
    internal const val REMINDER_CHANNEL_ID = "livetv_reminders"
    private var appContext: Context? = null

    /** The app's context once [initialize] ran (other Live TV parts on Android use it too). */
    internal fun context(): Context? = appContext

    fun initialize(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        RecordingOptimizationPlatform.initialize(context)
        ensureChannel()
    }

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            // A live stream never ends; only a stall counts as a failure.
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .dns(com.nuvio.app.features.livetv.data.ForkDns.playback)
            .build()
    }

    private fun storage(): ManagedRecordingStorage? = appContext?.let { context ->
        ManagedRecordingStorage { AndroidRecordingStorage.choices(context) }
    }
    private fun root(): File? = runCatching { storage()?.captureRoot(
        com.nuvio.app.features.livetv.data.LiveTvPreferences.currentSettings().recordingStorage) }.getOrNull()

    actual val available: Boolean get() = appContext != null

    actual fun recordingsRoot(): String = root()?.absolutePath.orEmpty()
    actual fun storageChoices(): List<RecordingStorageChoice> = appContext?.let(AndroidRecordingStorage::choices).orEmpty() +
        RecordingDocumentsAndroid.readyChoices()
    actual fun usableSpaceAt(path: String): Long = if (RecordingDocumentFiles.attempt(path)) RecordingDocumentFiles.free(path) else storage()?.free(path) ?: 0
    actual fun sameRecordingStorage(a: String, b: String): Boolean = if (RecordingDocumentFiles.attempt(a) || RecordingDocumentFiles.attempt(b))
        RecordingDocumentFiles.sameRoot(a, b) else storage()?.sameRoot(a, b) == true
    actual suspend fun moveRecording(recording: LiveTvRecording, destinationId: String, current: () -> Boolean,
        progress: (Long, Long) -> Unit, publish: (String) -> Boolean): RecordingMoveResult = withContext(Dispatchers.IO) {
        if (RecordingDocumentFiles.attempt(recording.dir) || RecordingDocumentIds.root(destinationId))
            RecordingDocumentMoves.move(context = checkNotNull(appContext), recording, destinationId, current, progress, publish)
        else ManagedRecordingMove(checkNotNull(storage())).move(recording, destinationId, current, progress, publish)
    }

    actual fun listRecordingDirs(): List<String> = storage()?.directories().orEmpty() +
        if (appContext != null) RecordingDocumentFiles.directories() else emptyList()

    actual fun ownsRecordingDirectory(path: String, id: String): Boolean =
        if (RecordingDocumentFiles.attempt(path)) RecordingDocumentFiles.owns(path, id) else storage()?.owns(path, id) == true

    actual fun readText(path: String): String? = if (RecordingDocumentFiles.attempt(path)) RecordingDocumentFiles.readText(path)
        else File(path).takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }

    actual fun writeText(path: String, text: String) {
        if (RecordingDocumentFiles.attempt(path)) { RecordingDocumentFiles.writeText(path, text); return }
        val f = File(path)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
    }

    actual fun replaceText(path: String, expected: String, text: String) {
        if (RecordingDocumentFiles.attempt(path)) { RecordingDocumentFiles.writeText(path, text, expected); return }
        val file = File(path)
        val temp = File.createTempFile(".info-rename-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temp).use { out -> out.write(text.toByteArray(Charsets.UTF_8)); out.fd.sync() }
            check(file.isFile && file.readText() == expected) { RecordingRename.CHANGED }
            // Same-directory rename replaces atomically on Android. Never truncate the old
            // metadata as a fallback when storage is full, removed, or read-only.
            check(temp.renameTo(file)) { "The recording's title couldn't be saved" }
        } finally { temp.delete() }
    }

    actual fun exists(path: String): Boolean = if (RecordingDocumentFiles.attempt(path)) RecordingDocumentFiles.exists(path) else File(path).exists()

    actual fun deleteDir(path: String) {
        if (RecordingDocumentFiles.attempt(path)) { check(RecordingDocumentFiles.delete(path, false) { true }); return }
        check(storage()?.owns(path, File(path).name) == true) { "Recording directory is not owned by this device" }
        File(path).deleteRecursively()
    }

    actual fun dirSize(path: String): Long = if (RecordingDocumentFiles.attempt(path)) RecordingDocumentFiles.dirSize(path)
        else runCatching { File(path).listFiles()?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)

    actual fun fileSize(path: String): Long = if (RecordingDocumentFiles.attempt(path)) RecordingDocumentFiles.fileSize(path) else File(path).takeIf { it.isFile }?.length() ?: 0L

    actual fun usableSpace(): Long {
        val selected = com.nuvio.app.features.livetv.data.LiveTvPreferences.currentSettings().recordingStorage
        if (RecordingDocumentIds.root(selected)) return RecordingDocumentsAndroid.cachedChoice(selected)?.takeIf { it.ready }?.freeBytes ?: 0
        return runCatching { (root() ?: appContext?.filesDir)?.usableSpace ?: Long.MAX_VALUE }.getOrDefault(Long.MAX_VALUE)
    }

    actual fun playUrl(path: String): String { check(!RecordingDocumentFiles.attempt(path)) { "Prepare this recording before playback" }; return File(path).toURI().toString() }

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    actual suspend fun download(url: String, headers: Map<String, String>, path: String, append: Boolean, shouldStop: () -> Boolean, mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy?, onProgress: (Long) -> Unit) =
        LiveChannelProbeLease.withMediaReader {
        withContext(Dispatchers.IO) {
            val document = RecordingDocumentFiles.attempt(path)
            if (document) RecordingDocumentCapturePlatform.check(path.substringBeforeLast('/'))
            val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) } }.get().build()
            val target = if (document) null else File(path).also { it.parentFile?.mkdirs() }
            val call = (mediaPolicy?.let(com.nuvio.app.features.livetv.stalker.StalkerMediaHttp::calls)
                ?: com.nuvio.vpn.android.VpnHttpClient.wrap(http)).newCall(request)
            // The IO job owns its call through body consumption; cancellation must interrupt read().
            val cancellation = coroutineContext[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                if (it != null) call.cancel()
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw RecordingHttpError(response.code)
                    val body = response.body ?: throw IllegalStateException("Empty response")
                    val source = body.source()
                    // Inspect the response being saved, not another HEAD/GET. Peeking leaves the
                    // binary prefix in the same source for the ordinary stream copy below.
                    source.request(512)
                    val bytes = source.buffer.clone().readByteArray(minOf(source.buffer.size, 512L))
                    val prefix = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
                    val type = body.contentType()?.toString()?.substringBefore(';')?.lowercase().orEmpty()
                    val binary = (bytes.size > 376 && listOf(0, 188, 376).all { bytes[it] == 0x47.toByte() }) ||
                        (bytes.size >= 8 && bytes.copyOfRange(4, 8).toString(Charsets.US_ASCII) in setOf("ftyp", "styp")) ||
                        (bytes.size >= 4 && bytes.take(4) == listOf(0x1a, 0x45, 0xdf, 0xa3).map { it.toByte() })
                    val hlsHint = type in HLS_TYPES ||
                        response.request.url.encodedPath.endsWith(".m3u8", ignoreCase = true)
                    if (!binary && prefix.startsWith("#EXTM3U")) {
                        if (source.request(MAX_PLAYLIST_BYTES + 1)) throw RecordingContentError("The provider's HLS playlist is too large")
                        val text = source.readUtf8().removePrefix("\uFEFF").trimStart()
                        if (!text.startsWith("#EXTM3U")) throw RecordingContentError("The provider returned an invalid HLS playlist")
                        throw RecordingHlsResponse(text, response.request.url.toString())
                    }
                    val text = prefix.none { it == '\uFFFD' || (it.code < 32 && !it.isWhitespace()) }
                    val jsonStart = prefix.drop(1).trimStart().firstOrNull()
                    val json = (prefix.startsWith("{") && jsonStart in listOf('"', '}')) ||
                        (prefix.startsWith("[") && jsonStart in listOf('"', '{', '[', ']'))
                    if (!binary && text && (hlsHint || type == "text/html" || type == "application/json" || type == "text/json" ||
                        prefix.startsWith("<!doctype html", ignoreCase = true) || prefix.startsWith("<html", ignoreCase = true) || json)) {
                        throw RecordingContentError(if (hlsHint) "The provider returned an invalid HLS playlist"
                            else "The provider returned an error page instead of video")
                    }
                    body.byteStream().use { input ->
                        (if (document) RecordingDocumentCapturePlatform.output(path, append)
                            else FileOutputStream(checkNotNull(target), append)).buffered(256 * 1024).use { out ->
                            val buf = ByteArray(64 * 1024)
                            var total = if (append) fileSize(path) else 0L
                            while (!shouldStop()) {
                                val n = input.read(buf)
                                if (n < 0) break
                                if (n == 0) continue
                                out.write(buf, 0, n)
                                total += n
                                onProgress(total)
                            }
                        }
                    }
                }
            } catch (e: RecordingHlsResponse) {
                throw e
            } catch (e: RecordingContentError) {
                throw e
            } catch (e: RecordingHttpError) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                throw IllegalStateException(describe(e), e)
            } finally { cancellation?.dispose() }
        }
        }

    private const val MAX_PLAYLIST_BYTES = 1024L * 1024
    private val HLS_TYPES = setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/mpegurl",
        "application/m3u8", "audio/mpegurl", "audio/x-mpegurl")

    actual suspend fun fetchText(url: String, headers: Map<String, String>, mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy?): String = LiveChannelProbeLease.withMediaReader { withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) } }.get().build()
        try {
            (mediaPolicy?.let(com.nuvio.app.features.livetv.stalker.StalkerMediaHttp::calls) ?: com.nuvio.vpn.android.VpnHttpClient.wrap(http)).newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw RecordingHttpError(response.code)
                response.body?.string() ?: throw IllegalStateException("Empty response")
            }
        } catch (e: RecordingHttpError) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(describe(e), e)
        }
    } }

    actual suspend fun fetchTextAt(url: String, headers: Map<String, String>, mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy?): Pair<String, String> = LiveChannelProbeLease.withMediaReader { withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) } }.get().build()
        try {
            (mediaPolicy?.let(com.nuvio.app.features.livetv.stalker.StalkerMediaHttp::calls) ?: com.nuvio.vpn.android.VpnHttpClient.wrap(http)).newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw RecordingHttpError(response.code)
                val body = response.body ?: throw IllegalStateException("Empty response")
                body.string() to response.request.url.toString()
            }
        } catch (e: RecordingHttpError) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(describe(e), e)
        }
    } }

    private fun describe(e: Exception): String = when (e) {
        is UnknownHostException -> "Couldn't find the provider's server"
        is SocketTimeoutException -> "The provider stopped sending (timeout)"
        is java.net.ConnectException -> "Couldn't connect to the provider's server"
        else -> "The recording connection could not be opened"
    }

    actual fun keepAlive(active: Boolean) {
        val context = appContext ?: return
        if (active) LiveTvRecordingService.start(context) else LiveTvRecordingService.stop(context)
    }

    private fun pending(context: Context, id: String): PendingIntent {
        val intent = Intent(context, RecordingAlarmReceiver::class.java).setAction(RecordingAlarmReceiver.ACTION_FIRE).putExtra(RecordingAlarmReceiver.EXTRA_ID, id)
        return PendingIntent.getBroadcast(context, id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    actual suspend fun scheduleAlarm(id: String, atMs: Long, current: () -> Boolean): Boolean {
        if (!current()) return false
        val context = appContext ?: return false
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        val accepted = runCatching {
            if (canScheduleExact()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending(context, id))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending(context, id))
        }.isSuccess
        if (accepted && !current()) {
            cancelAlarm(id)
            return false
        }
        return accepted
    }

    actual suspend fun scheduleCalendarAlarm(id: String, atMs: Long, current: () -> Boolean): Boolean =
        appContext?.let { CalendarRecordingAlarm.schedule(it, id, atMs, current) } ?: false

    actual suspend fun reconcileAlarmRequests(scope: LocalAlarmScope, desiredIds: Set<String>) = Unit

    actual fun cancelAlarm(id: String) {
        val context = appContext ?: return
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(pending(context, id)) }
    }

    actual fun canScheduleExact(): Boolean {
        val context = appContext ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return am.canScheduleExactAlarms()
    }

    actual fun requestExactAlarms() {
        val context = appContext ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(Uri.parse("package:" + context.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    actual fun notificationsAllowed(): Boolean {
        val context = appContext ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun ensureChannel() {
        val context = appContext ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Live TV recordings", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Recordings starting, finishing or failing"
                    setShowBadge(false)
                }
            )
        }
        if (manager.getNotificationChannel(REMINDER_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(REMINDER_CHANNEL_ID, "Live TV reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Shows and games you asked to be reminded about, and scores for teams you follow"
                    setShowBadge(true)
                }
            )
        }
    }

    private fun notificationId(id: String): Int = 7400 + (id.hashCode() and 0xffff)

    actual fun notifyReminder(id: String, title: String, text: String, openUrl: String?, important: Boolean) {
        val context = appContext ?: return
        if (!notificationsAllowed()) return
        ensureChannel()
        val launchIntent = Intent().apply {
            component = AppIconPlatform.currentLauncherComponent(context)
            action = if (openUrl != null) Intent.ACTION_VIEW else Intent.ACTION_MAIN
            if (openUrl != null) data = Uri.parse(openUrl)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(context, id.hashCode(), launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
            .setSmallIcon(com.nuvio.app.R.drawable.ic_notification_small)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(if (important) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (important) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_EVENT)
            .setDefaults(if (important) NotificationCompat.DEFAULT_ALL else 0)
            .setContentIntent(contentIntent)
            .apply { if (openUrl != null) addAction(0, "Open", contentIntent) }
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(notificationId(id), notification) }
    }

    actual fun cancelNotification(id: String) {
        val context = appContext ?: return
        runCatching { NotificationManagerCompat.from(context).cancel(notificationId(id)) }
    }

    actual fun notify(id: String, title: String, text: String) {
        val context = appContext ?: return
        if (!notificationsAllowed()) return
        ensureChannel()
        val launchIntent = Intent().apply {
            component = AppIconPlatform.currentLauncherComponent(context)
            action = Intent.ACTION_MAIN
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(context, id.hashCode(), launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.nuvio.app.R.drawable.ic_notification_small)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(notificationId(id), notification) }
    }

    actual fun online(): Boolean = runCatching {
        val cm = appContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching true
        val n = cm.activeNetwork ?: return@runCatching false
        cm.getNetworkCapabilities(n)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)
}

/** Prove the direct child's real identity without following a recording/root link. */
internal fun recordingDirectoryOwnedBy(root: File, path: String, id: String): Boolean = runCatching {
    if (id.isBlank() || id == "." || id == ".." || id.any { it == '/' || it == '\\' || it.code < 32 }) return@runCatching false
    val base = root.absoluteFile
    val directory = File(path).absoluteFile
    // Exact lexical identity also rejects traversal before any filesystem resolution. In
    // particular, normalizing "linked-parent/../id" first could change the actual target.
    if (directory != File(base, id)) return@runCatching false
    val androidRuntime = System.getProperty("java.vm.name").orEmpty().equals("Dalvik", ignoreCase = true)
    if (androidRuntime && Build.VERSION.SDK_INT < 26) {
        RecordingDirectoryLegacy.owns(base, directory, id)
    } else RecordingDirectoryNio.owns(base, directory, id)
}.getOrDefault(false)

/** NIO is also used by JVM host checks, where File.canonicalFile may retain a Windows link. */
private object RecordingDirectoryNio {
    @androidx.annotation.RequiresApi(26)
    fun owns(base: File, directory: File, id: String): Boolean {
        val basePath = base.toPath()
        val directoryPath = directory.toPath()
        val noFollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
        val baseAttributes = java.nio.file.Files.readAttributes(basePath, java.nio.file.attribute.BasicFileAttributes::class.java, noFollow)
        val attributes = java.nio.file.Files.readAttributes(directoryPath, java.nio.file.attribute.BasicFileAttributes::class.java, noFollow)
        if (!baseAttributes.isDirectory || baseAttributes.isSymbolicLink || !attributes.isDirectory || attributes.isSymbolicLink ||
            java.nio.file.Files.isSymbolicLink(basePath) || java.nio.file.Files.isSymbolicLink(directoryPath)) return false
        val realBase = basePath.toRealPath()
        val realDirectory = directoryPath.toRealPath()
        return realDirectory.parent == realBase && realDirectory == realBase.resolve(id)
    }
}

/** API 24/25 reject links with lstat before Android's canonical path resolution. */
private object RecordingDirectoryLegacy {
    fun owns(base: File, directory: File, id: String): Boolean {
        val rootMode = android.system.Os.lstat(base.path).st_mode
        val mode = android.system.Os.lstat(directory.path).st_mode
        if (!android.system.OsConstants.S_ISDIR(rootMode) || android.system.OsConstants.S_ISLNK(rootMode) ||
            !android.system.OsConstants.S_ISDIR(mode) || android.system.OsConstants.S_ISLNK(mode)) return false
        val realBase = base.canonicalFile
        val realDirectory = directory.canonicalFile
        return realDirectory.parentFile == realBase && realDirectory == File(realBase, id)
    }
}
