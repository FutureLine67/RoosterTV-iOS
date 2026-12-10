package com.nuvio.app.features.livetv.calendar

import com.nuvio.app.features.livetv.data.EpgStore
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.record.LiveTvRecordingScheduler
import com.nuvio.app.features.livetv.reminders.LiveTvReminders
import com.nuvio.app.features.livetv.model.Reminder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.nuvio.app.features.livetv.sports.SportsDates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** A channel in your Live TV guide showing a Calendar episode. */
internal data class CalendarGuideHit(
    val channelKey: String,
    val channelName: String,
    val channelLogo: String?,
    val program: EpgProgram,
    val guideStartMs: Long? = null,
    val playlist: String? = null,
    val catchup: Boolean = false,
    val favorite: Boolean = false,
    val group: String? = null,
    /** The guide's own episode number says it's this very episode (not a rerun). */
    val confirmed: Boolean = false,
    /** The channel you told the Calendar to use for this show. */
    val mine: Boolean = false,
    val later: Boolean = false,
    val ownerProfile: Int? = null,
) {
    val startMs get() = program.startMs
    val stopMs get() = program.stopMs
}

/**
 * Finds which of your Live TV channels are showing each upcoming Calendar episode, by searching
 * the guide around the time the episode airs. Best match first.
 */
internal object CalendarGuide {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    private const val DAY = 24 * HOUR

    private val _hits = MutableStateFlow<Map<String, List<CalendarGuideHit>>>(emptyMap())
    /** Entry key -> channels showing it. */
    val hits: StateFlow<Map<String, List<CalendarGuideHit>>> = _hits.asStateFlow()
    internal fun clear() { _hits.value = emptyMap() }
    internal fun publish(hits: Map<String, List<CalendarGuideHit>>) { _hits.value = hits }

    private val hd = Regex("(?i)\\b(fhd|hd|1080|4k|uhd)\\b")
    private val trailingYear = Regex("\\s*\\([^)]*\\)\\s*$")

    fun hitsOf(e: CalendarEntry): List<CalendarGuideHit> = _hits.value[e.key].orEmpty()

    /** The channel to use without asking: first match not already over. */
    fun bestOf(e: CalendarEntry): CalendarGuideHit? = hitsOf(e).firstOrNull()

    /** Looks the guide up for every TV episode airing from 3 hours ago to 8 days ahead. */
    internal suspend fun find(request: CalendarGuideRequest): Map<String, List<CalendarGuideHit>> = withContext(Dispatchers.Default) {
        val entries = (request.source.entries + request.source.airing).distinctBy { it.key }
        val channels = request.channels
        if (channels.isEmpty()) return@withContext emptyMap()
        val now = LiveTvClock.nowMs()
        val shift = request.access.offsetMinutes * MIN
        val west = CalendarAirTimes.westShiftHours(now) != null
        val byKey = channels.associateBy { it.key }
        val favorites = request.access.favorites
        val picks = request.picks
        val found = HashMap<String, List<CalendarGuideHit>>()
        val memo = HashMap<List<Any?>, List<CalendarGuideHit>>()
        var searched = 0
        for (e in entries) {
            currentCoroutineContext().ensureActive()
            val air = e.sourceAirMs ?: continue
            if (e.kind != CalendarKind.EPISODE || e.streaming) continue
            if (air < now - 3 * HOUR || air > now + 8 * DAY) continue
            val cacheKey = listOf(e.contentId, e.season, e.episode, e.lastEpisode, air, e.noGuideAirMs, e.network)
            memo[cacheKey]?.let { found[e.key] = it; return@let }
            if (cacheKey in memo) continue
            if (searched++ >= 400) break
            val expectedOff = (e.noGuideAirMs ?: air) - air
            val word = searchWord(e.title).takeIf { it.length >= 3 } ?: continue
            val rows = try {
                EpgStore.findByWords(
                    fromMs = air - 80 * MIN - shift, toMs = air + 205 * MIN - shift,
                    minStopMs = now - shift, words = listOf(word), inDescription = false, limit = 3_000,
                )
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
            val net = e.network?.let { LiveTvRepository.normalize(it) }.orEmpty()
            val lastEp = e.lastEpisode ?: e.episode
            val picked = picks["show|${e.contentId}"] ?: e.network?.let { LiveTvRepository.normalize(it) }?.let { picks[it] }
            var looked = 0
            val options = rows.mapNotNull { (key, p0) ->
                currentCoroutineContext().ensureActive()
                val ch = byKey[key] ?: return@mapNotNull null
                if (!sameShow(p0.title, e.title)) return@mapNotNull null
                val off = p0.startMs + shift - air
                if (off < -75 * MIN || off > 200 * MIN) return@mapNotNull null
                val guideEp = if (looked++ < 60) readGuide { EpgStore.program(key, p0.startMs)?.episode } else null
                val p = p0.copy(startMs = p0.startMs + shift, stopMs = p0.stopMs + shift, episode = guideEp)
                val sameEp = sameEpisode(guideEp, e.season, e.episode, lastEp, e.episodeTitle)
                if (sameEp == false) return@mapNotNull null
                val chName = LiveTvRepository.normalize(ch.name)
                var score = 0
                if (key == picked) score += 1_000
                if (sameEp == true) score += 200
                if (Regex("(?i)\\bnew\\b").containsMatchIn(p0.title)) score += 50
                if (net.isNotEmpty() && (chName == net || chName.startsWith(net) || chName.contains(net))) score += 100
                if (key in favorites) score += 40
                if (hd.containsMatchIn(ch.name)) score += 5
                val later = off - (if (west) expectedOff else 0L) > 75 * MIN
                if (later) score -= 300
                if (west && expectedOff > 0 && off < expectedOff - 75 * MIN) score -= 300
                score -= (kotlin.math.abs(off - if (west) expectedOff else 0L) / MIN).toInt().coerceAtMost(75)
                score to CalendarGuideHit(
                    ch.key, ch.name, ch.logo, p, guideStartMs = p0.startMs,
                    playlist = ch.sourceName, catchup = ch.catchup != null, favorite = key in favorites,
                    group = ch.group.ifBlank { null }, confirmed = sameEp == true, later = later, ownerProfile = request.access.profile,
                )
            }.distinctBy { it.second.channelKey }.sortedByDescending { it.first }.map { it.second }
            // The channel you set for this show yourself: first, even when its guide doesn't list the show.
            val mineCh = picks["show|${e.contentId}"]?.let { byKey[it] }
            val mine = mineCh?.let { ch ->
                val own = options.firstOrNull { it.channelKey == ch.key }
                val expected = air + expectedOff
                val progs = if (own == null) readGuide { EpgStore.channelRange(ch.key, air - 75 * MIN - shift, air + 200 * MIN - shift) }
                    .orEmpty().take(240).map { it.copy(startMs = it.startMs + shift, stopMs = it.stopMs + shift) } else emptyList()
                fun on(t: Long, p: EpgProgram) = p.startMs <= t + 10 * MIN && p.stopMs > t
                val program = progs.firstOrNull { sameShow(it.title, e.title) && (on(air, it) || on(expected, it)) }
                    ?: progs.firstOrNull { on(air, it) }
                own?.copy(mine = true) ?: CalendarGuideHit(
                    ch.key, ch.name, ch.logo, program ?: EpgProgram(expected, expected + (e.runtimeMin ?: 60) * MIN, e.title),
                    guideStartMs = program?.startMs?.minus(shift),
                    playlist = ch.sourceName, catchup = ch.catchup != null, favorite = ch.key in favorites,
                    group = ch.group.ifBlank { null }, mine = true, ownerProfile = request.access.profile,
                )
            }
            val all = listOfNotNull(mine) + options.filter { it.channelKey != mine?.channelKey }
            memo[cacheKey] = all
            if (all.isNotEmpty()) found[e.key] = all
        }
        // Exact saved movie choices do not need metadata discovery or any scheduling operation.
        for (e in entries.asSequence().filter { it.airingFollowId != null }.take(200)) {
            currentCoroutineContext().ensureActive()
            val ch = byKey[e.airingChannelKey] ?: continue
            val start = e.airMs ?: continue
            val stop = e.airingStopMs?.takeIf { it > start } ?: continue
            if (stop <= now || start > now + 8 * DAY) continue
            found[e.key] = listOf(CalendarGuideHit(ch.key, ch.name, ch.logo, EpgProgram(start, stop, e.title),
                guideStartMs = start - shift, playlist = ch.sourceName, catchup = ch.catchup != null,
                favorite = ch.key in favorites, group = ch.group.ifBlank { null }, ownerProfile = request.access.profile))
        }
        found
    }

    private suspend fun <T> readGuide(read: () -> T): T? = try {
        currentCoroutineContext().ensureActive(); read().also { currentCoroutineContext().ensureActive() }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

    /** Pure display projection; source inputs are never overwritten by this result. */
    internal fun project(entries: List<CalendarEntry>, hits: Map<String, List<CalendarGuideHit>>): List<CalendarEntry> = entries.map { e ->
        if (e.kind != CalendarKind.EPISODE || e.streaming) e else {
            val source = e.sourceAirMs
            val plain = e.noGuideAirMs ?: source
            val options = hits[e.key].orEmpty()
            val best = options.firstOrNull { it.mine } ?: options.firstOrNull { !it.later } ?: options.firstOrNull()
            val shown = best?.startMs ?: plain
            if (shown == null) e else e.copy(airMs = shown, listedAirMs = source, plainAirMs = plain, dayMs = SportsDates.dayOf(shown))
        }
    }.sortedWith(compareBy<CalendarEntry> { it.dayMs }.thenBy { it.airMs ?: Long.MAX_VALUE }.thenBy { it.title })

    // ---- recording / reminders (they reuse what the guide screen uses)

    private fun channelOf(hit: CalendarGuideHit): LiveChannel? =
        if (hit.ownerProfile != null && hit.ownerProfile != LiveTvPreferences.activeProfile.value) null
        else CalendarGuideSessions.currentChannel(hit.channelKey)

    fun isRecording(hit: CalendarGuideHit): Boolean {
        val ch = channelOf(hit) ?: return false
        return LiveTvRecordingScheduler.isScheduled(ch.key, hit.program)
    }

    fun isReminder(hit: CalendarGuideHit): Boolean = LiveTvReminders.isSet(hit.channelKey, hit.startMs)

    /** Sets (or cancels) recording this airing. Returns a short message. */
    fun record(e: CalendarEntry, hit: CalendarGuideHit): String {
        val ch = channelOf(hit) ?: return "That channel is no longer in your playlist"
        if (isRecording(hit)) {
            LiveTvRecordingScheduler.cancel(hit.channelKey, hit.startMs)
            return "Recording cancelled"
        }
        // Moving to another channel: the same episode isn't recorded twice.
        hitsOf(e).filter { it.channelKey != hit.channelKey && isRecording(it) }
            .forEach { LiveTvRecordingScheduler.cancel(it.channelKey, it.startMs) }
        return LiveTvRecordingScheduler.add(ch, hit.program, guideStartMs = hit.guideStartMs)
    }

    /** Sets (or cancels) a reminder. Returns a short message. */
    fun remind(e: CalendarEntry, hit: CalendarGuideHit): String {
        if (channelOf(hit) == null) return "That channel is no longer available in this profile"
        val on = LiveTvReminders.toggle(Reminder(hit.channelKey, hit.channelName, e.title, hit.startMs))
        return if (on) "Reminder set" else "Reminder cancelled"
    }

    // ---- matching helpers

    private fun searchWord(title: String): String = title.substringBefore(": ").replace(trailingYear, "").trim()

    private fun clean(t: String): String = LiveTvRepository.normalize(t.replace(trailingYear, "").replace(Regex("(?i)\\b(new|live)\\b"), ""))

    /** Automatic phone plans cannot treat a saved channel's unrelated current row as a match. */
    internal fun admitsPhonePlan(entry: CalendarEntry, program: EpgProgram): Boolean =
        CalendarPhonePlan.eligible(entry) && sameShow(program.title, entry.title) &&
            sameEpisode(program.episode, entry.season, entry.episode, entry.episode, entry.episodeTitle, strict = true) != false

    private fun sameShow(guideTitle: String, showTitle: String): Boolean {
        val g = clean(guideTitle.substringBefore(": "))
        val s = clean(showTitle)
        if (g.isEmpty() || s.isEmpty()) return false
        return g == s || (s.length >= 6 && g.startsWith(s))
    }

    /** true: the guide says it's this episode; false: a different one (a rerun); null: can't tell. */
    private fun sameEpisode(guideEp: String?, season: Int?, episode: Int?, last: Int?, title: String? = null, strict: Boolean = false): Boolean? {
        if (guideEp?.startsWith("x:") == true && !title.isNullOrBlank() && clean(title).length >= 4)
            return clean(guideEp.removePrefix("x:")).contains(clean(title))
        if (guideEp.isNullOrBlank() || season == null || episode == null) return null
        val m = Regex("(?i)s(\\d+)\\s*e(\\d+)").find(guideEp)
            ?: Regex("(?i)(\\d+)x(\\d+)").find(guideEp) ?: return null
        val gs = m.groupValues[1].toIntOrNull()
        val ge = m.groupValues[2].toIntOrNull()
        if (gs == null || ge == null) return null
        return when {
            gs == season -> ge in episode..(last ?: episode)
            gs < season -> false
            else -> if (strict) false else null
        }
    }
}
