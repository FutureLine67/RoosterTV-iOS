package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.data.CivilTime
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.isGuidePlaceholder
import com.nuvio.app.features.livetv.sports.ChannelMatch
import com.nuvio.app.features.livetv.sports.EventSource
import com.nuvio.app.features.livetv.sports.GameState
import com.nuvio.app.features.livetv.sports.Sport
import com.nuvio.app.features.livetv.sports.SportsAddonSource
import com.nuvio.app.features.livetv.sports.SportsCatalog
import com.nuvio.app.features.livetv.sports.SportsDates
import com.nuvio.app.features.livetv.sports.SportsEvent
import kotlin.math.abs

/** The guide projection only. Provider EPG and Sports matching never read these entries. */
internal object EventGuidePrograms {
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val FRESH_SLOT = 12 * HOUR
    private val namedSlot = Regex(
        """^\s*(?:(?:\|[A-Z]{2,3}\||[A-Z]{2,3}[:|]?)\s*)?\((?:ESPN\+|PEACOCK|PARAMOUNT\+?|NETFLIX|[A-Z]+ PPV)\s+\d{1,4}\)\s*\|\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val leagueSlot = Regex(
        """^\s*(?:NFL|NHL|NBA|WNBA|MLB|NCAAF|NCAAB|PPV)\s+\d{1,4}\s*[-:|]\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val datedPpvSlot = Regex(
        """^\s*(?:LIVE|NEXT)\s*\|\s*([^|]+?)\s*\|\s*(Mon|Tue|Wed|Thu|Fri|Sat|Sun)\s+(\d{1,2})\s+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s+(\d{1,2}):(\d{2})\s+(EST|EDT)\s+\(US\)\s*\|\s*8K EXCLUSIVE\s*\|\s*US:\s*ESPN\+\s+PPV\s+\d{1,4}\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val nonEvent = Regex(
        """\b(?:no event|event ended|ended|tba|tbd|to be announced|schedule unavailable|off air|replay|highlights?|encore)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    // The Unix epoch began on a Thursday.
    private val weekdaysFromEpoch = listOf("thu", "fri", "sat", "sun", "mon", "tue", "wed")
    private val zonedStart = Regex(
        """\b(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s+(\d{1,2})(?:,?\s+(\d{4}))?\s+(\d{1,2}):(\d{2})\s*(AM|PM)?\s*(ET|EST|EDT|UTC|GMT|CET|CEST)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** The date supplied alongside the readable listing. Its clock can differ for adjacent slots. */
    private val dateStamp = Regex("""\((\d{4})-(\d{2})-(\d{2})[ T]\d{2}:\d{2}(?::\d{2})?\)""")
    private val matchup = Regex("""\s+(?:vs\.?|v\.?|at|@|x)\s+""", RegexOption.IGNORE_CASE)

    fun forGuide(
        channels: List<LiveChannel>,
        events: List<SportsEvent>,
        matches: Map<String, List<ChannelMatch>>,
        manualAssignments: Set<String>,
        now: Long,
        playlistUpdated: Map<String, Long> = emptyMap(),
    ): Map<String, EpgProgram> {
        val slots = channels.mapNotNull { channel ->
            if (channel.key in manualAssignments) return@mapNotNull null
            val slot = readSlot(channel, now) ?: return@mapNotNull null
            if (nonEvent.containsMatchIn(slot.title)) return@mapNotNull null
            channel.key to slot
        }.toMap()
        if (slots.isEmpty()) return emptyMap()
        val scheduled = mutableMapOf<String, MutableList<SportsEvent>>()
        for (event in events) {
            if (event.source == EventSource.GUIDE || !event.hasTime || event.state == GameState.OFF ||
                event.state == GameState.POST || event.startMs !in (now - 6 * HOUR)..(now + 48 * HOUR)
            ) continue
            for (match in matches[event.id].orEmpty()) {
                if (match.how != "Channel name" || match.score < 95 || match.program != null) continue
                val slot = slots[match.channel.key] ?: continue
                if (slot.channel.name != match.channel.name || slot.channel.sourceId != match.channel.sourceId) continue
                if (slot.start != null && abs(slot.start - event.startMs) > 15 * MINUTE) continue
                if (slot.start == null) {
                    val updated = playlistUpdated[slot.channel.sourceId] ?: continue
                    if (updated !in (now - FRESH_SLOT)..now || abs(event.startMs - updated) > FRESH_SLOT ||
                        event.sides.size != 2 || !matchup.containsMatchIn(slot.title) ||
                        dateStamp.containsMatchIn(slot.title) || zonedStart.containsMatchIn(slot.title)
                    ) continue
                }
                scheduled.getOrPut(slot.channel.key) { mutableListOf() }.add(event)
            }
        }
        return slots.mapNotNull { (key, slot) ->
            val candidates = scheduled[key].orEmpty().distinctBy { it.id }
            val event = candidates.singleOrNull()
            val start = slot.start ?: event?.startMs ?: return@mapNotNull null
            val title = event?.title ?: slot.title
                .substring(0, zonedStart.find(slot.title)?.range?.first ?: slot.title.length)
                .trim(' ', '|', '-', ',')
            if (title.count(Char::isLetter) < 3) return@mapNotNull null
            val knownEnd = event?.endMs?.takeIf { it > start && it <= start + 12 * HOUR }
            val stop = knownEnd ?: start + estimatedDuration(event)
            if (stop <= now) return@mapNotNull null
            key to EpgProgram(start, stop, title, eventScheduleEstimatedEnd = knownEnd == null)
        }.toMap()
    }

    fun merge(channel: LiveChannel, programs: List<EpgProgram>, event: EpgProgram?): List<EpgProgram> {
        if (event == null) return programs
        fun overlaps(program: EpgProgram): Boolean = program.startMs < event.stopMs && program.stopMs > event.startMs
        if (programs.any { overlaps(it) && !isGuidePlaceholder(it, channel) }) return programs
        return (programs.filterNot(::overlaps) + event).sortedBy { it.startMs }
    }

    private data class Slot(val channel: LiveChannel, val title: String, val start: Long?)

    private fun readSlot(channel: LiveChannel, now: Long): Slot? {
        datedPpvSlot.matchEntire(channel.name)?.let { slot ->
            val (title, weekday, day, month, hour, minute, zone) = slot.destructured
            val start = readPpvStart(now, weekday, month, day.toInt(), hour.toInt(), minute.toInt(), zone)
                ?: return null
            return Slot(channel, title, start)
        }
        val title = (namedSlot.matchEntire(channel.name) ?: leagueSlot.matchEntire(channel.name))?.groupValues?.get(1)
            ?: return null
        return Slot(channel, title, readStart(title, now))
    }

    private fun readPpvStart(
        now: Long,
        weekday: String,
        monthWord: String,
        day: Int,
        hour: Int,
        minute: Int,
        zone: String,
    ): Long? {
        val month = months.indexOf(monthWord.lowercase()) + 1
        if (month == 0 || day !in 1..31 || hour !in 0..23 || minute !in 0..59) return null
        // The weekday and the nearby time window constrain the year. Compare the decoded
        // instant with Eastern wall time to reject an inapplicable EST/EDT label.
        val yearNow = CivilTime.at(now, SportsDates.EASTERN).year
        return (yearNow - 1..yearNow + 1).mapNotNull { year ->
            val days = CivilTime.daysFromCivil(year, month, day)
            if (!weekdaysFromEpoch[days.mod(7L).toInt()].equals(weekday, ignoreCase = true)) return@mapNotNull null
            SportsAddonSource.zonedToUtc(year, month - 1, day, hour, minute, zone)
                ?.takeIf { it in (now - 6 * HOUR)..(now + 48 * HOUR) }
                ?.takeIf { CivilTime.at(it, SportsDates.EASTERN) == CivilTime(year, month, day, hour, minute, 0) }
        }.singleOrNull()
    }

    private fun readStart(title: String, now: Long): Long? {
        val date = zonedStart.find(title) ?: return null
        val (monthWord, dayText, yearText, hourText, minuteText, meridiem, zoneWord) = date.destructured
        val month = months.indexOf(monthWord.lowercase()) + 1
        val day = dayText.toInt()
        val hour = hourText.toInt()
        val minute = minuteText.toInt()
        if (month == 0 || day !in 1..31 || minute !in 0..59 ||
            (if (meridiem.isEmpty()) hour !in 0..23 else hour !in 1..12)
        ) return null
        val zone = if (zoneWord.equals("ET", true)) SportsDates.EASTERN else zoneWord.uppercase()
        val yearFromStamp = dateStamp.find(title)?.let { stamp ->
            if (stamp.groupValues[2].toInt() != month || stamp.groupValues[3].toInt() != day) return null
            stamp.groupValues[1].toInt()
        }
        val explicitYear = yearText.toIntOrNull()
        if (explicitYear != null && yearFromStamp != null && explicitYear != yearFromStamp) return null
        val possibleYears = (explicitYear ?: yearFromStamp)?.let { listOf(it) }
            ?: CivilTime.at(now, SportsDates.EASTERN).year.let { listOf(it - 1, it, it + 1) }
        val hour24 = if (meridiem.isEmpty()) hour else hour % 12 + if (meridiem.equals("PM", true)) 12 else 0
        return possibleYears.mapNotNull { year ->
            val dayStart = CivilTime.toEpochMs(year, month, day, 12, 0, 0, "UTC")
            if (CivilTime.at(dayStart, "UTC").month != month) return@mapNotNull null
            SportsAddonSource.zonedToUtc(year, month - 1, day, hour24, minute, zone)
                ?.takeIf { it in (now - 6 * HOUR)..(now + 48 * HOUR) }
        }.singleOrNull()
    }

    private fun estimatedDuration(event: SportsEvent?): Long = when (event?.let { SportsCatalog.league(it.leagueId)?.sport }) {
        Sport.AMERICAN_FOOTBALL, Sport.BASEBALL, Sport.HOCKEY -> 3 * HOUR
        Sport.FIGHTING, Sport.RACING -> 3 * HOUR
        else -> 2 * HOUR
    }
}
