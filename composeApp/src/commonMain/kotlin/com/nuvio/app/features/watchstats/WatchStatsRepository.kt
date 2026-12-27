package com.nuvio.app.features.watchstats

import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

internal interface WatchStatsStore {
    fun keys(): Set<String>
    fun load(key: String): String?
    fun save(key: String, value: String)
    fun remove(key: String)
}

internal expect object WatchStatsStorage : WatchStatsStore {
    override fun keys(): Set<String>
    override fun load(key: String): String?
    override fun save(key: String, value: String)
    override fun remove(key: String)
}

internal object WatchStatsRepository : WatchStatsRecorder(WatchStatsStorage) {
    fun clearAccountData() = runBlocking { clearAll() }
}

/** Serialize reads, interval writes, and profile deletion in the same queue. */
internal open class WatchStatsRecorder(
    private val store: WatchStatsStore,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val now: () -> Long = EpisodeReleaseDatePlatform::nowEpochMs,
    private val dayAt: (Long) -> WatchStatsDay = ::watchStatsLocalDay,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val commands = Channel<() -> Unit>(Channel.UNLIMITED)
    private val cached = LinkedHashMap<String, WatchStatsBucket>()
    private val _trackingEnabled = MutableStateFlow(store.load(ENABLED_KEY) == "true")
    val trackingEnabled = _trackingEnabled.asStateFlow()
    private val _revisions = MutableStateFlow(0L)
    val revisions = _revisions.asStateFlow()
    private val invalidations = MutableStateFlow(emptyMap<Int, Long>())
    private val accountGeneration = MutableStateFlow(0L)

    init {
        // The queue suspends when idle, including when tracking is disabled.
        scope.launch { for (command in commands) command() }
    }

    suspend fun setTrackingEnabled(enabled: Boolean) = submit {
        store.save(ENABLED_KEY, enabled.toString())
        _trackingEnabled.value = enabled
    }

    fun generation(profileId: Int): Long = invalidations.value[profileId] ?: accountGeneration.value

    fun record(activity: WatchActivity, startedAtMs: Long, durationMs: Long, plays: Int, generation: Long) {
        if (!trackingEnabled.value || activity.profileId <= 0 || startedAtMs <= 0L ||
            durationMs !in 0L..MAX_SEGMENT_MS || startedAtMs > Long.MAX_VALUE - MAX_SEGMENT_MS ||
            plays !in 0..1 || (durationMs == 0L && plays == 0)
        ) return
        val input = if (activity.kind == WatchActivityKind.LIVE) activity.copy(
            key = activity.key.trim().take(256), label = activity.label.trim().take(160), genres = emptyList(),
        ) else activity.copy(key = "", label = "", genres = activity.genres.asSequence()
            .map { it.trim().take(160) }.filter(String::isNotEmpty).distinctBy(String::lowercase).take(16).toList())
        if (input.kind == WatchActivityKind.LIVE && (input.key.isEmpty() || input.label.isEmpty())) return
        commands.trySend {
            if (trackingEnabled.value && generation == this.generation(input.profileId)) {
                runCatching { add(input, startedAtMs, durationMs, plays) }
            }
        }
    }

    suspend fun summary(profileId: Int, range: WatchStatsRange): WatchStatsSummary = submit {
        val prefix = profilePrefix(profileId)
        if (range == WatchStatsRange.ALL_TIME) return@submit bucket(prefix + LIFETIME).summary()
        val today = dayAt(now())
        val combined = WatchStatsBucket()
        var day = today
        for (index in 0 until (if (range == WatchStatsRange.TODAY) 1 else today.weekday)) {
            combined.merge(bucket(prefix + DAY_PREFIX + day.key))
            day = dayAt(day.startMs - 1)
        }
        combined.summary()
    }

    suspend fun clear(profileId: Int) = submit {
        val next = _revisions.value + 1
        invalidations.value = invalidations.value + (profileId to next)
        val prefix = profilePrefix(profileId)
        store.keys().filter { it.startsWith(prefix) }.forEach(store::remove)
        cached.keys.removeAll { it.startsWith(prefix) }
        _revisions.value = next
    }

    suspend fun clearAll() = submit {
        val next = _revisions.value + 1
        accountGeneration.value = next
        invalidations.value = emptyMap()
        _trackingEnabled.value = false
        store.keys().forEach(store::remove)
        cached.clear()
        _revisions.value = next
    }

    private fun add(activity: WatchActivity, startedAtMs: Long, durationMs: Long, plays: Int) {
        val prefix = profilePrefix(activity.profileId)
        fun saveBucket(key: String, time: Long, count: Int) {
            val stats = bucket(key)
            stats.record(activity, time, count)
            store.save(key, json.encodeToString(stats.forStorage()))
        }
        saveBucket(prefix + LIFETIME, durationMs, plays)
        val dayPrefix = prefix + DAY_PREFIX
        for (slice in watchStatsDaySlices(startedAtMs, durationMs, plays, dayAt)) {
            val key = dayPrefix + slice.key
            saveBucket(key, slice.durationMs, slice.plays)
        }
        store.keys().filter { it.startsWith(dayPrefix) }.sortedDescending().drop(RECENT_DAYS).forEach { expired ->
            store.remove(expired)
            cached.remove(expired)
        }
        _revisions.value += 1
    }

    private fun bucket(key: String): WatchStatsBucket {
        val existing = cached.remove(key)
        val value = existing ?: store.load(key)?.let { runCatching { json.decodeFromString<WatchStatsBucket>(it) }.getOrNull() }
            ?: WatchStatsBucket()
        cached[key] = value
        while (cached.size > MAX_CACHED_BUCKETS) cached.remove(cached.keys.first())
        return value
    }

    private suspend fun <T> submit(action: () -> T): T {
        val result = CompletableDeferred<T>()
        commands.send { result.completeWith(runCatching(action)) }
        return result.await()
    }

    private companion object {
        const val ENABLED_KEY = "enabled"
        const val LIFETIME = "all"
        const val DAY_PREFIX = "day_"
        const val RECENT_DAYS = 9
        const val MAX_CACHED_BUCKETS = 16
        const val MAX_SEGMENT_MS = 24L * 60 * 60_000
        fun profilePrefix(profileId: Int) = "profile_${profileId}_"
    }
}
