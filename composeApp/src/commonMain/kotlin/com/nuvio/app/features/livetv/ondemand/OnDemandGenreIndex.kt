package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.data.LiveTvCodec
import com.nuvio.app.features.profiles.ProfilePinCrypto
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

internal data class OnDemandGenreRow(val kind: VodKind, val tmdb: String, val bits: Int)

internal object OnDemandGenreFeed {
    const val BASE = "https://raw.githubusercontent.com/homelessbrian/nuvio-data/main/genres/"
    const val MAX_COMPRESSED = 24L * 1024 * 1024
    const val MAX_DECODED = 256L * 1024 * 1024
    const val MAX_ROWS = 2_000_000
    const val MAX_LINE = 4096
    const val MIN_ROWS = 1000
    const val MAX_TAGS = 512_000
    const val CHECK_MS = 12L * 60 * 60_000
    const val RETRY_MS = 60L * 60_000

    fun made(text: String): Long? = runCatching {
        if (text.length > 32 * 1024) return null
        Json.parseToJsonElement(text).jsonObject["made"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 }
    }.getOrNull()

    /** Ignore names intentionally: authoritative IDs avoid a million-title normalization pass
     * and never attach a remake's genre to a same-named provider title. */
    fun parse(line: String): OnDemandGenreRow? {
        require(line.length <= MAX_LINE) { "Genre line too long" }
        if (line.isBlank() || line.startsWith('#')) return null
        val end = IntArray(4)
        var cursor = -1
        for (i in end.indices) { cursor = line.indexOf('\t', cursor + 1); require(cursor >= 0) { "Incomplete genre row" }; end[i] = cursor }
        val kind = when (line.substring(0, end[0])) { "m" -> VodKind.MOVIE; "s" -> VodKind.SERIES; else -> throw IllegalArgumentException("Unknown genre kind") }
        val id = line.substring(end[0] + 1, end[1])
        require(id.length in 1..12 && id.all { it in '0'..'9' } && (id.toLongOrNull() ?: 0) > 0) { "Invalid genre identity" }
        require(line.substring(end[3] + 1).isNotBlank()) { "Genre title missing" }
        val raw = line.substring(end[2] + 1, end[3])
        require(raw.length <= 256) { "Genre list too long" }
        val genres = if (raw.isBlank()) emptyList() else raw.split(',').map {
            it.trim().toIntOrNull()?.takeIf { id -> id > 0 } ?: throw IllegalArgumentException("Invalid genre number")
        }
        return OnDemandGenreRow(kind, id, OnDemandTidyGenres.fromTmdb(genres))
    }

    fun scopeKey(scope: OnDemandTidyScope): String = ProfilePinCrypto.sha256Hex(buildString {
        fun field(value: String) { append(value.length).append(':').append(value) }
        field("adult:${com.nuvio.app.features.livetv.parental.ParentalControls.ADULT_RULE_VERSION}")
        field(scope.profile.toString()); field(scope.kind.key)
        field(LiveTvCodec.encodePlaylists(scope.providers))
        field(JsonArray(scope.excluded.sorted().map(::JsonPrimitive)).toString())
    })
}

/** Android's real catalog is SQL-backed; the existing iOS store is only an in-memory stand-in. */
internal expect object OnDemandGenreIndexPlatform {
    val available: Boolean
    suspend fun ensure(scope: OnDemandTidyScope, current: () -> Boolean): Boolean
}

internal object OnDemandGenreIndex {
    private val mutable = MutableStateFlow(0L)
    val updates = mutable.asStateFlow()
    suspend fun ensure(scope: OnDemandTidyScope, visible: () -> Boolean, includeGenres: Boolean = true) {
        fun current() = visible() && scope.user.vodTidy && ProfileRepository.activeProfileId == scope.profile &&
            VideoPlaying.open.value == 0 && OnDemandRepository.tidyCatalog.isCurrent(scope)
        currentCoroutineContext().ensureActive()
        if (!OnDemandGenreIndexPlatform.available || scope.providers.isEmpty() || scope.categories.isEmpty() || !current()) return
        // Reclassify cached imports in small cancellable SQL transactions. A large old
        // catalogue resumes from its receipt on the next visible session, never at startup.
        suspend fun refresh(): Int {
            var changed = 0
            withTimeoutOrNull(15_000) {
                while (current()) {
                    currentCoroutineContext().ensureActive()
                    val step = withContext(Dispatchers.Default) {
                        val batchJob = currentCoroutineContext()[Job]
                        OnDemandStore.refreshAdultMarks(scope) { batchJob?.isActive != false && current() }
                    }
                    changed += step.changed
                    if (step.done) break
                    yield()
                }
            }
            return changed
        }
        var marked = refresh()
        if (!current()) return
        if (marked > 0) mutable.value += 1 // Local repairs survive a later offline feed failure.
        if (!includeGenres) return
        val indexed = OnDemandGenreIndexPlatform.ensure(scope, ::current)
        marked = if (current()) refresh() else 0
        if (indexed || marked > 0) {
            currentCoroutineContext().ensureActive()
            if (current()) mutable.value += 1
        }
    }
}
