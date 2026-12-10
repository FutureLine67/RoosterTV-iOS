package com.nuvio.app.features.livetv.calendar

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal enum class CalendarPhonePlanKind { RECORD, REMIND, SERIES }

/** This identity is never obtained from a backup or a Calendar bell. */
internal data class CalendarPhonePlanOwner(val user: String, val profile: String, val index: Int) {
    val key: String get() = "$user|$profile|$index"
    companion object {
        fun of(user: String, profile: String, index: Int): CalendarPhonePlanOwner? {
            val safe = Regex("[A-Za-z0-9_-]{1,96}")
            return if (index in 1..6 && safe.matches(user) && safe.matches(profile))
                CalendarPhonePlanOwner(user, profile, index) else null
        }
    }
}

internal data class CalendarPhonePlan(
    val id: String, val owner: String, val token: String, val kind: CalendarPhonePlanKind,
    val content: String, val title: String, val season: Int?, val episode: Int?, val createdAt: Long,
    val done: List<String> = emptyList(), val cancelling: Boolean = false,
) {
    fun matches(entry: CalendarEntry): Boolean = entry.kind == CalendarKind.EPISODE && !entry.streaming &&
        entry.contentId == content && entry.season != null && entry.episode != null &&
        entry.lastEpisode.let { it == null || it == entry.episode } &&
        if (kind == CalendarPhonePlanKind.SERIES) !entry.watched && (entry.airMs ?: 0) > createdAt
        else entry.season == season && entry.episode == episode

    fun episodeKey(entry: CalendarEntry): String = "${entry.season}|${entry.episode}"
    companion object {
        fun id(entry: CalendarEntry, kind: CalendarPhonePlanKind) =
            if (kind == CalendarPhonePlanKind.SERIES) "SERIES|${entry.contentId}"
            else "${kind.name}|${entry.contentId}|${entry.season}|${entry.episode}"
        fun eligible(entry: CalendarEntry) = entry.kind == CalendarKind.EPISODE && !entry.streaming &&
            entry.contentId.isNotBlank() && entry.contentId.length <= 192 && entry.title.isNotBlank() &&
            entry.title.length <= 512 && (entry.season ?: -1) >= 0 && (entry.episode ?: 0) > 0 &&
            (entry.lastEpisode == null || entry.lastEpisode == entry.episode)
    }
}

/** Strict, bounded local schema. Unknown/corrupt files are never rewritten as empty state. */
internal object CalendarPhonePlanCodec {
    const val MAX_PLANS = 384
    const val MAX_PER_OWNER = 64
    const val MAX_BYTES = 1024 * 1024

    fun encode(plans: List<CalendarPhonePlan>): String = buildJsonObject {
        put("version", 1)
        put("plans", buildJsonArray { plans.forEach { p -> add(buildJsonObject {
            put("id", p.id); put("owner", p.owner); put("token", p.token); put("kind", p.kind.name)
            put("content", p.content); put("title", p.title); put("createdAt", p.createdAt)
            p.season?.let { put("season", it) }; p.episode?.let { put("episode", it) }
            put("done", buildJsonArray { p.done.takeLast(100).forEach { add(JsonPrimitive(it)) } })
            put("cancelling", p.cancelling)
        }) } })
    }.toString()

    fun decode(raw: String): List<CalendarPhonePlan>? = runCatching {
        if (raw.length > MAX_BYTES || raw.encodeToByteArray().size > MAX_BYTES) return@runCatching null
        val root = Json.parseToJsonElement(raw).jsonObject
        if (root["version"]?.jsonPrimitive?.intOrNull != 1 || root.keys != setOf("version", "plans")) return@runCatching null
        val array = root.getValue("plans").jsonArray
        if (array.size > MAX_PLANS) return@runCatching null
        val allowed = setOf("id", "owner", "token", "kind", "content", "title", "createdAt", "season", "episode", "done", "cancelling")
        val plans = array.map { element ->
            val o = element.jsonObject
            if (!allowed.containsAll(o.keys)) return@runCatching null
            fun text(key: String, limit: Int): String = o.getValue(key).jsonPrimitive.let {
                check(it.isString); it.content.also { s -> check(s.isNotBlank() && s.length <= limit) }
            }
            val done = o.getValue("done").jsonArray
            check(done.size <= 100)
            CalendarPhonePlan(text("id", 256), text("owner", 256), text("token", 96),
                CalendarPhonePlanKind.valueOf(text("kind", 16)), text("content", 192), text("title", 512),
                o["season"]?.jsonPrimitive?.int?.also { check(it >= 0) },
                o["episode"]?.jsonPrimitive?.int?.also { check(it > 0) },
                o.getValue("createdAt").jsonPrimitive.long.also { check(it > 0) },
                done.map { it.jsonPrimitive.let { p -> check(p.isString); p.content.also { s -> check(s.length in 1..64) } } }.distinct(),
                o.getValue("cancelling").jsonPrimitive.boolean)
        }
        check(plans.map { it.owner to it.id }.distinct().size == plans.size)
        check(plans.map { it.token }.distinct().size == plans.size)
        check(plans.groupingBy { it.owner }.eachCount().values.all { it <= MAX_PER_OWNER })
        check(plans.all { it.kind == CalendarPhonePlanKind.SERIES || it.season != null && it.episode != null })
        plans
    }.getOrNull()
}

internal data class CalendarPhonePlanState(val owner: CalendarPhonePlanOwner? = null,
    val plans: List<CalendarPhonePlan> = emptyList(), val problem: Boolean = false,
    val deferred: Map<String, CalendarPlanRejection> = emptyMap())

internal interface CalendarPhonePlanEffects {
    suspend fun ensure(owner: CalendarPhonePlanOwner, plan: CalendarPhonePlan, entry: CalendarEntry,
        hit: CalendarGuideHit, current: () -> Boolean): CalendarPlanCommitResult
    suspend fun cancelRecordings(token: String, current: () -> Boolean): Boolean
}

/** Acknowledged intent first, acknowledged scheduler second, acknowledged consumption last. */
internal class CalendarPhonePlanLedger(
    private val read: () -> String?, private val exists: () -> Boolean,
    private val write: (String, () -> Boolean) -> Boolean,
    private val effects: CalendarPhonePlanEffects, private val newToken: () -> String,
) {
    private val mutex = Mutex()
    private var loaded = false
    private var valid = false
    private var plans = emptyList<CalendarPhonePlan>()
    private val deferred = mutableMapOf<Pair<String, String>, CalendarPlanRejection>()
    private val _state = MutableStateFlow(CalendarPhonePlanState())
    val state = _state.asStateFlow()

    private fun load(): Boolean {
        if (!loaded) {
            val raw = read()
            val decoded = raw?.let(CalendarPhonePlanCodec::decode) ?: emptyList<CalendarPhonePlan>().takeUnless { exists() }
            valid = decoded != null
            if (decoded != null) plans = decoded
            loaded = true
        }
        return valid
    }
    private fun publish(owner: CalendarPhonePlanOwner, problem: Boolean = false) {
        deferred.keys.retainAll(plans.map { it.owner to it.id }.toSet())
        _state.value = CalendarPhonePlanState(owner, plans.filter { it.owner == owner.key }, problem,
            deferred.filterKeys { it.first == owner.key }.mapKeys { it.key.second })
    }
    private fun defer(owner: CalendarPhonePlanOwner, plan: CalendarPhonePlan, reason: CalendarPlanRejection?) {
        val key = owner.key to plan.id
        if (reason == null) deferred.remove(key) else deferred[key] = reason
        publish(owner)
    }
    private fun persist(next: List<CalendarPhonePlan>, owner: CalendarPhonePlanOwner, current: () -> Boolean): Boolean {
        val encoded = CalendarPhonePlanCodec.encode(next)
        if (encoded.length > CalendarPhonePlanCodec.MAX_BYTES || encoded.encodeToByteArray().size > CalendarPhonePlanCodec.MAX_BYTES ||
            !current() || !write(encoded, current)) { publish(owner, true); return false }
        plans = next
        publish(owner)
        return true
    }

    suspend fun show(owner: CalendarPhonePlanOwner, current: () -> Boolean) = mutex.withLock {
        if (current()) { load(); publish(owner, !valid) }
    }

    suspend fun add(owner: CalendarPhonePlanOwner, entry: CalendarEntry, kind: CalendarPhonePlanKind,
        now: Long, current: () -> Boolean): Boolean = mutex.withLock {
        if (!current() || !load() || !CalendarPhonePlan.eligible(entry) || now <= 0) return@withLock false
        val id = CalendarPhonePlan.id(entry, kind)
        if (plans.any { it.owner == owner.key && it.id == id }) return@withLock true
        if (plans.size >= CalendarPhonePlanCodec.MAX_PLANS || plans.count { it.owner == owner.key } >= CalendarPhonePlanCodec.MAX_PER_OWNER) return@withLock false
        val token = newToken().takeIf { it.length in 1..96 && plans.none { p -> p.token == it } } ?: return@withLock false
        persist(plans + CalendarPhonePlan(id, owner.key, token, kind, entry.contentId, entry.title,
            entry.season, entry.episode, now), owner, current)
    }

    suspend fun remove(owner: CalendarPhonePlanOwner, id: String, current: () -> Boolean): Boolean = mutex.withLock {
        if (!current() || !load()) return@withLock false
        val plan = plans.firstOrNull { it.owner == owner.key && it.id == id } ?: return@withLock true
        // Persist cancellation intent before touching jobs. A failed cancel remains visible/retryable.
        val cancelling = plan.copy(cancelling = true)
        if (!persist(plans.map { if (it === plan) cancelling else it }, owner, current)) return@withLock false
        finishRemoval(owner, cancelling, current)
    }

    private suspend fun finishRemoval(owner: CalendarPhonePlanOwner, plan: CalendarPhonePlan, current: () -> Boolean): Boolean {
        if (plan.kind != CalendarPhonePlanKind.REMIND && !effects.cancelRecordings(plan.token, current)) return false
        return persist(plans.filterNot { it.owner == owner.key && it.id == plan.id }, owner, current)
    }

    suspend fun process(owner: CalendarPhonePlanOwner, entries: List<CalendarEntry>,
        hits: Map<String, List<CalendarGuideHit>>, now: Long, current: () -> Boolean) = mutex.withLock {
        if (!current() || !load()) return@withLock
        publish(owner)
        for (plan in plans.filter { it.owner == owner.key }) {
            currentCoroutineContext().ensureActive()
            if (!current()) return@withLock
            if (plan.cancelling) { if (!finishRemoval(owner, plan, current)) return@withLock; continue }
            if (plan.kind != CalendarPhonePlanKind.SERIES && plan.done.isNotEmpty()) continue
            val eligible = entries.asSequence().filter { plan.matches(it) && plan.episodeKey(it) !in plan.done }
                .distinctBy(plan::episodeKey).take(400).toList()
            if (eligible.isEmpty()) defer(owner, plan, null)
            for (entry in eligible) {
                val hit = hits[entry.key].orEmpty().firstOrNull { it.ownerProfile == owner.index &&
                    it.guideStartMs != null && it.guideStartMs > 0 && it.startMs > now && it.stopMs > it.startMs }
                if (hit == null) { defer(owner, plan, null); continue }
                val result = try { effects.ensure(owner, plan, entry, hit, current) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { CalendarPlanCommitResult.Rejected(CalendarPlanRejection.UNAVAILABLE) }
                if (result is CalendarPlanCommitResult.Rejected) { defer(owner, plan, result.reason); continue }
                val updated = plans.firstOrNull { it.owner == owner.key && it.id == plan.id } ?: return@withLock
                val consumed = updated.copy(done = (updated.done + updated.episodeKey(entry)).distinct().takeLast(100))
                defer(owner, plan, null)
                if (!persist(plans.map { if (it === updated) consumed else it }, owner, current)) {
                    defer(owner, plan, CalendarPlanRejection.WRITE_FAILED)
                    return@withLock
                }
                if (plan.kind != CalendarPhonePlanKind.SERIES) break
            }
        }
    }
}
