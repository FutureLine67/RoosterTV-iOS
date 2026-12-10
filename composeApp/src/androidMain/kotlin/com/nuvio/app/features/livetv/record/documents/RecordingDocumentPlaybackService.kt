package com.nuvio.app.features.livetv.record.documents

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nuvio.app.R
import com.nuvio.app.core.build.AppFeaturePolicy
import kotlinx.coroutines.*

private const val CHANNEL = "recording_document_playback"
private const val NOTIFICATION = 7357
private const val START = "com.nuvio.app.recording.read.START"
private const val STOP = "com.nuvio.app.recording.read.STOP"
private const val SESSION = "session"
private const val INCARNATION = "incarnation"
private val externalReads = RecordingDocumentServiceSessions()

/** Explicit external-player launch only; a successful intent send is not an acknowledgment. */
internal object RecordingDocumentPlaybackService {
    suspend fun start(context: Context, session: RecordingDocumentReadSession): Boolean {
        if (!AppFeaturePolicy.mediaPlaybackForegroundServiceEnabled) { runCatching(session::close); return false }
        val entry = externalReads.admit(session) ?: return false
        var accepted = false
        try {
            accepted = withContext(Dispatchers.Main.immediate) {
                if (!externalReads.current(entry)) return@withContext false
                val sent = runCatching {
                    ContextCompat.startForegroundService(context.applicationContext,
                        Intent(context, RecordingDocumentReadService::class.java).setAction(START)
                            .putExtra(SESSION, entry.id).putExtra(INCARNATION, entry.incarnation))
                }.isSuccess
                // Retire our request before Android's own foreground-promotion deadline.
                sent && withTimeoutOrNull(4000) { entry.ready.await() } == true && externalReads.current(entry)
            }
            return accepted
        } finally {
            if (!accepted) {
                externalReads.remove(entry.id, entry)
                if (externalReads.count() == 0) runCatching { context.stopService(Intent(context, RecordingDocumentReadService::class.java)) }
            }
        }
    }

    fun stop(context: Context, session: RecordingDocumentReadSession) {
        externalReads.removeSession(session)
        if (externalReads.count() == 0) runCatching { context.stopService(Intent(context, RecordingDocumentReadService::class.java)) }
    }
}

/** Serves no provider itself. It only retains already-prepared, bounded recording read leases. */
class RecordingDocumentReadService : Service() {
    private val owner = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var promoted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { getSystemService(NotificationManager::class.java)?.createNotificationChannel(NotificationChannel(
                CHANNEL, getString(R.string.recording_document_playback_channel), NotificationManager.IMPORTANCE_LOW)) }
        }
        scope.launch {
            while (isActive) {
                delay(500)
                externalReads.retireStale()
                if (externalReads.count() == 0) { stopSelf(); break }
                if (promoted) publish()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(SESSION)
        val incarnation = intent?.getStringExtra(INCARNATION)
        if (intent?.action == STOP && id != null && incarnation != null) {
            externalReads.removeCommand(id, incarnation)
            if (externalReads.count() == 0) stopSelf(startId)
            if (externalReads.count() > 0 && promoted) publish()
            return START_NOT_STICKY
        }
        if (intent?.action != START || id == null || incarnation == null) {
            if (externalReads.count() == 0) stopSelf(startId)
            return START_NOT_STICKY
        }
        val entry = externalReads.claim(id, incarnation, owner)
        if (entry == null) {
            if (externalReads.count() == 0) stopSelf(startId)
            return START_NOT_STICKY
        }
        val notification = notification() ?: run {
            externalReads.remove(id, entry); if (externalReads.count() == 0) stopSelf(startId)
            return START_NOT_STICKY
        }
        val success = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(NOTIFICATION, notification)
        }.isSuccess
        if (success) promoted = true
        if (!success || !externalReads.acknowledge(entry, owner)) externalReads.remove(id, entry)
        if (externalReads.count() == 0) stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun notification(): Notification? {
        val active = externalReads.snapshot(owner)
        val entry = active.lastOrNull() ?: return null
        val current = entry.session
        val title = current.title.filter { !it.isISOControl() }.take(160).ifBlank { getString(R.string.recording_document_playback_recording) }
        val stop = Intent(this, RecordingDocumentReadService::class.java).setAction(STOP)
            .addCategory("com.nuvio.app.recording.read.${entry.id}.${entry.incarnation}")
            .putExtra(SESSION, entry.id).putExtra(INCARNATION, entry.incarnation)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_small)
            .setContentTitle(getString(R.string.recording_document_playback_title))
            .setContentText(title)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.recording_document_playback_stop), PendingIntent.getService(this, 0, stop,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .build()
    }
    private fun publish() {
        runCatching { notification()?.let { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION, it) } }
    }
    override fun onDestroy() {
        scope.cancel()
        externalReads.destroy(owner)
        stopForeground(STOP_FOREGROUND_REMOVE)
        promoted = false
        super.onDestroy()
    }
}
