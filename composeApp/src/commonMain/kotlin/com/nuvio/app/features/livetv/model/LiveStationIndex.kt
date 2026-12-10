package com.nuvio.app.features.livetv.model

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Same-station membership shared by the Live TV guide and its player's Backups. */
internal class LiveStationIndex private constructor(
    private val stations: Map<String, List<String>>,
    private val stationByFeed: Map<String, String>,
) {
    val isEmpty: Boolean get() = stationByFeed.isEmpty()

    fun stationFor(key: String): String? = stationByFeed[key]

    fun copiesFor(key: String): List<String> = stations[stationByFeed[key]].orEmpty()

    companion object {
        private val lock = SynchronizedObject()
        private var cached: Pair<List<LiveChannel>, LiveStationIndex>? = null

        fun forChannels(channels: List<LiveChannel>): LiveStationIndex = synchronized(lock) {
            cached?.takeIf { it.first === channels }?.second
                ?: build(channels).also { cached = channels to it }
        }

        internal fun build(channels: List<LiveChannel>): LiveStationIndex {
            val byName = LinkedHashMap<StationName, MutableList<Pair<LiveChannel, String?>>>()
            for (channel in channels) {
                val (name, country) = identify(channel) ?: continue
                byName.getOrPut(name) { ArrayList() }.add(channel to country)
            }
            val stations = HashMap<String, List<String>>()
            val stationByFeed = HashMap<String, String>()
            for (sameName in byName.values) {
                if (sameName.size < 2) continue
                val multiCountry = sameName.mapNotNull { it.second }.distinct().size > 1
                for (feeds in sameName.groupBy { if (multiCountry) it.second else null }.values) {
                    val keys = feeds.map { it.first.key }.distinct()
                    if (keys.size < 2) continue
                    val station = keys.first()
                    stations[station] = keys
                    keys.forEach { stationByFeed[it] = station }
                }
            }
            return LiveStationIndex(stations, stationByFeed)
        }
    }
}

private data class StationName(
    val name: String,
    val note: List<String>,
    val timeFeed: Set<String>,
    val delay: String?,
    val localId: String?,
)

private val wrappedCountry = Regex("""^\s*(?:\|\s*([a-z]{2,3})\s*\||\[([a-z]{2,3})\]|\(([a-z]{2,3})\)|([a-z]{2,3})\s*(?::|\||\s-\s))\s*""")
private val guideCountry = Regex("""\.([a-z]{2,3})$""")
private val usGroup = Regex("""\b(?:usa|united states)\b""")
private val att = Regex("""^at\s*&\s*t\s*:\s*""")
private val attGroup = Regex("""^at\s*&\s*t(?:\s|$)""")
private val sp = Regex("""^sp\s*-\s*""")
private val usaSportsGroup = Regex("""^(?:\|\s*na\s*\|\s*)?usa sports\b""")
private val sling = Regex("""\bsling\s+sports\b""")
private val slingNote = Regex("""\s*\(s\)\s*$""")
private val bracket = Regex("""[\[(]([^\])]+)[\])]""")
private val sound = Regex("""\b[257]\.[01]\b""")
private val presentation = Regex(
    """\b(?:fhd|uhd|hdtv|hd|sd|[48]k|hevc|avc|h\.?26[45]|(?:2160|1080|720|576|480)[pi](?:\s*\d{2})?|\d{2}\s*fps|backup|bkp|bk|raw)\b""",
)
private val timeWord = Regex("""\b(?:east|west|pacific|mountain|central)\b""")
private val timeId = Regex("""(?:east|west)(?=$|[._-])""")
private val delayTag = Regex("""(?:^|\s)\+\s*(\d{1,2})\b""")
private val eventSlot = Regex(
    """(?:\b(?:espn\+|peacock|paramount\+?|netflix|ppv)\s+(?:ppv\s+)?\d{1,4}\b|^(?:nfl|nhl|nba|wnba|mlb|ncaaf|ncaab)\s+\d+\s*[-:|])""",
)
private val explicitUsName = setOf("espn usa", "fox sports 1 us", "fox sports 1 usa", "fox sports 2 us", "fox sports 2 usa")
private val nonStationChars = Regex("""[^\p{L}\p{N}+]+""")
private val genericLocal = setOf("abc", "cbs", "nbc", "fox", "pbs", "cw", "the cw", "my network tv", "univision", "telemundo")

private fun cleanStationText(text: String): String =
    nonStationChars.replace(presentation.replace(sound.replace(text, " "), " "), " ").trim()

private fun territory(code: String): String? = when (code) {
    "us", "usa" -> "us"
    "uk", "gb", "gbr" -> "uk"
    // These tags describe a provider package or a region larger than one country.
    "na", "eu", "sp", "tv", "vip", "raw" -> null
    else -> code.takeIf { it.length == 2 }
}

private fun countryMatch(text: String): Pair<MatchResult, String>? {
    val match = wrappedCountry.find(text) ?: return null
    val code = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: return null
    return match to (territory(code) ?: return null)
}

private fun identify(channel: LiveChannel): Pair<StationName, String?>? {
    val raw = stationCompatibilityText(channel.name).lowercase().trim()
    val group = stationCompatibilityText(channel.group).lowercase().trim()
    val id = channel.tvgId.orEmpty().trim().lowercase()

    val namePrefix = countryMatch(raw)
    val groupPrefix = countryMatch(group)
    val guideTerritory = guideCountry.find(id)?.groupValues?.get(1)?.let(::territory)
    val groupTerritory = groupPrefix?.second ?: "us".takeIf { usGroup.containsMatchIn(group) }
    val countries = listOfNotNull(namePrefix?.second, guideTerritory, groupTerritory).distinct()
    if (countries.size > 1) return null
    var country = countries.singleOrNull()

    var name = namePrefix?.let { raw.substring(it.first.range.last + 1) } ?: raw
    val groupLabel = groupPrefix?.let { group.substring(it.first.range.last + 1) } ?: group
    val usaSports = usaSportsGroup.containsMatchIn(groupLabel)
    if (attGroup.containsMatchIn(groupLabel)) name = att.replace(name, "")
    if (country == "us" && usaSports) name = sp.replace(name, "")
    if (sling.containsMatchIn(groupLabel)) name = slingNote.replace(name, "")
    if (eventSlot.containsMatchIn(name)) return null

    // Retain alternate-feed wording and notes such as call signs, language or region.
    val notes = bracket.findAll(name).map { cleanStationText(it.groupValues[1]) }.filter(String::isNotEmpty).toList()
    val delay = delayTag.find(name)?.groupValues?.get(1)
    val timeFeed = (timeWord.findAll(name).map { it.value } + timeId.findAll(id).map { it.value }).toSet()
    val unwrapped = bracket.replace(name, " ")
    var label = cleanStationText(unwrapped)
    if (label in explicitUsName) {
        if (country != null && country != "us") return null
        country = "us"
    }
    // Keep exact spelling equivalents separate from regional aliases.
    label = when (label) {
        "espn2", "espn 2" -> "espn2"
        "espnu", "espn u" -> "espnu"
        "espnews", "espnnews", "espn news" -> "espnews"
        "espn plus" -> "espn+"
        else -> label
    }
    if (country == "us") label = when (label) {
        "espn 1", "espn1", "espn usa" -> "espn"
        "fox news channel" -> "fox news"
        "fs1", "fox sports 1 us", "fox sports 1 usa" -> "fox sports 1"
        "fs2", "fox sports 2 us", "fox sports 2 usa" -> "fox sports 2"
        "nbc golf", "nbc golf channel" -> "golf channel"
        "cbs sports" -> if (usaSports && id in setOf("us-cbs sports network usa", "cbssportsnetwork.us")) {
            "cbs sports network"
        } else label
        else -> label
    }
    if (label.length < 2) return null
    val localId = if (label in genericLocal) id.ifBlank { channel.key } else null
    return StationName(label, notes, timeFeed, delay, localId) to country
}

internal expect fun stationCompatibilityText(text: String): String
