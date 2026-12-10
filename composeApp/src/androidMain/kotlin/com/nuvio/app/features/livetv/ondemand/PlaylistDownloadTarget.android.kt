package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.app.features.livetv.stalker.StalkerMediaHttp
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import com.nuvio.vpn.android.VpnHttpClient
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference

internal actual fun playlistPortalDownloadsSupported(): Boolean = true

/** One ephemeral transfer lease. Its transport cannot be reused after completion or cancellation. */
internal class PlaylistDownloadTarget(
    val url: String,
    val headers: Map<String, String>,
    private val client: OkHttpClient,
    private val permission: () -> Boolean,
) : Closeable {
    private val lock = Any()
    @Volatile private var closed = false
    private val active = ArrayList<Call>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transport = VpnHttpClient.wrap(client)
    val calls = Call.Factory { request ->
        synchronized(lock) {
            checkCurrent()
            transport.newCall(request).also { active += it }
        }
    }

    fun checkCurrent() {
        if (closed || !permission()) throw PlaylistDownloadUnavailableException()
    }

    fun watchPermission(changes: Flow<Unit>) {
        scope.launch { changes.collect { if (!permission()) close() } }
    }

    override fun close() {
        val calls = synchronized(lock) { if (closed) return; closed = true; active.toList().also { active.clear() } }
        scope.cancel()
        calls.forEach { it.cancel() }
        client.connectionPool.evictAll()
    }
}

internal suspend fun resolvePlaylistDownloadTarget(download: DownloadItem): PlaylistDownloadTarget? {
    val request = download.playlistSource ?: return null
    if (download.folder == null) throw PlaylistDownloadUnavailableException()
    val (item, episode) = playlistDownloadItem(request)
    if (episode != null && (episode.season != download.seasonNumber || episode.episode != download.episodeNumber))
        throw PlaylistDownloadUnavailableException()
    val ref = (if (episode == null) item.stalker else episode.stalker) ?: throw PlaylistDownloadUnavailableException()
    // MIME probing would open another provider stream. The single transfer validates its response.
    val prepared = StalkerGateway.resolve(item.playlistId, ref, probeMimeType = false)
    if (!playlistDownloadSourceAllowed(request)) throw PlaylistDownloadUnavailableException()
    val checkedPreferences = AtomicReference(LiveTvPreferences.rawData.value)
    val client = StalkerMediaHttp.client(prepared.mediaPolicy)
    return PlaylistDownloadTarget(prepared.url, prepared.headers, client) {
        val current = LiveTvPreferences.rawData.value
        if (request.profileId != LiveTvPreferences.activeProfile.value ||
            request.profileId != ProfileRepository.activeProfileId) false
        else if (current === checkedPreferences.get()) true
        else playlistDownloadSourceAllowed(request).also { if (it) checkedPreferences.set(current) }
    }.also { target ->
        target.watchPermission(combine(LiveTvPreferences.rawData, LiveTvPreferences.activeProfile, ProfileRepository.state) { _, _, _ -> Unit })
    }
}
