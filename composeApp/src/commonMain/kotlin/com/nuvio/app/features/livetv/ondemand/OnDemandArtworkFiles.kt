package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.livetv.data.LiveTvDirs
import com.nuvio.app.features.livetv.data.LiveTvFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal object OnDemandArtworkCodec {
    const val MAX_TEXT = 32 * 1024
    fun encode(key: String, saved: OnDemandArtworkSaved): String = buildJsonObject {
        put("key", key); put("at", saved.at)
        saved.match?.let { match ->
            put("poster", match.poster); match.title?.let { put("title", it) }; match.tmdbId?.let { put("tmdb", it) }
        }
    }.toString()

    fun decode(key: String, text: String): OnDemandArtworkSaved? = runCatching {
        if (text.length > MAX_TEXT) return null
        val obj = Json.parseToJsonElement(text).jsonObject
        if (obj["key"]?.jsonPrimitive?.content != key) return null
        val at = obj["at"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } ?: return null
        val poster = obj["poster"]?.jsonPrimitive?.contentOrNull
        val match = if (poster == null) null else {
            val safePoster = OnDemandArtworkPolicy.image(poster) ?: return null
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.length <= 500 }
            val tmdb = obj["tmdb"]?.jsonPrimitive?.contentOrNull?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true }
            VodMatch(safePoster, title, tmdb, at)
        }
        OnDemandArtworkSaved(at, match)
    }.getOrNull()
}

/** One cache-owned namespace and one lock cover read/publish/trim together. */
internal object OnDemandArtworkDisk : OnDemandArtworkFiles {
    private val lock = Mutex()
    private val keyPattern = Regex("[0-9a-f]{64}")
    private val namePattern = Regex("ondemand_art_[0-9a-f]{64}")
    private fun name(key: String): String { require(keyPattern.matches(key)); return "ondemand_art_$key" }

    override suspend fun read(key: String): OnDemandArtworkSaved? = withContext(Dispatchers.IO) { lock.withLock {
        val file = name(key)
        if (LiveTvFiles.size(LiveTvDirs.STATE, file) > OnDemandArtworkCodec.MAX_TEXT) return@withLock null
        val text = LiveTvFiles.readChunks(LiveTvDirs.STATE, file) { chunks ->
            buildString {
                for (chunk in chunks) {
                    check(length + chunk.length <= OnDemandArtworkCodec.MAX_TEXT) { "Artwork cache is too large" }
                    append(chunk)
                }
            }
        } ?: return@withLock null
        OnDemandArtworkCodec.decode(key, text)
    } }

    override suspend fun write(key: String, value: OnDemandArtworkSaved, current: () -> Boolean) = withContext(Dispatchers.IO) { lock.withLock {
        currentCoroutineContext().ensureActive()
        if (!current()) return@withLock
        val text = OnDemandArtworkCodec.encode(key, value)
        check(text.length <= OnDemandArtworkCodec.MAX_TEXT)
        val job = currentCoroutineContext()[Job]
        LiveTvFiles.writeTextStream(LiveTvDirs.STATE, name(key), publish = { commit ->
            check(job?.isActive != false && current()) { "Artwork source changed" }
            commit()
        }) { emit -> currentCoroutineContext().ensureActive(); emit(text) }
        val owned = LiveTvFiles.list(LiveTvDirs.STATE).filter(namePattern::matches)
            .sortedBy { LiveTvFiles.lastModified(LiveTvDirs.STATE, it) }.toMutableList()
        var bytes = owned.sumOf { LiveTvFiles.size(LiveTvDirs.STATE, it) }
        while (owned.size > OnDemandArtworkCache.MAX_MEMORY || bytes > MAX_DISK_BYTES) {
            val victim = owned.removeAt(0)
            bytes -= LiveTvFiles.size(LiveTvDirs.STATE, victim)
            LiveTvFiles.delete(LiveTvDirs.STATE, victim)
        }
    } }

    private const val MAX_DISK_BYTES = 2L * 1024 * 1024
}
