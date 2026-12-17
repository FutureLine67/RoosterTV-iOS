package com.roostertv.local

internal data class Station(
    val call: String, val number: String, val network: String, val city: String,
    val distance: String, val sub: Boolean = false,
)
internal data class Market(val zip: String, val area: String, val stations: List<Station>)
internal data class Feed<T>(val channel: T, val name: String, val logo: String?, val aliases: String) {
    val words = normalize("$name $aliases")
}

private val separators = Regex("[^A-Z0-9]+")
private val suffix = Regex("[- ]?(TV|DT|LP|LD|CD)$")
private fun normalize(text: String) = " " + text.uppercase().replace(separators, " ")
    .trim().replace("SAINT ", "ST ") + " "

// Only match a market by a station identifier or by geography plus network.
// A nationwide FOX feed is not evidence that it carries a specific FOX affiliate.
internal fun <T> rank(station: Station, feeds: List<Feed<T>>): List<Feed<T>> {
    val call = station.call.uppercase().replace(suffix, "").trim()
    val network = normalize(station.network).trim().removePrefix("THE ")
    val city = normalize(station.city.substringBefore(',')).trim()
    val number = station.number.substringBefore('.')
    val minor = station.number.substringAfter('.', "")
    val callPattern = if (call.length >= 3) Regex(" " + Regex.escape(call) + "(?: ?(?:DT|TV|HD|LD|LP|CD))?(?: ?([0-9]{1,2}))? ") else null
    val generic = network in setOf("", "INDEPENDENT", "LOCAL STATION", "RELIGIOUS", "UNKNOWN")
    val networkPattern = if (generic) null else Regex(" " + Regex.escape(network) + "(?:[0-9]{1,2})? ")
    val cityToken = " $city "
    val callToken = " $call"
    return feeds.mapNotNull { feed ->
        val text = feed.words
        val hasCity = city.length >= 3 && cityToken in text
        if (!hasCity && (callPattern == null || callToken !in text)) return@mapNotNull null
        val match = callPattern?.find(text)
        val hasNetwork = networkPattern?.containsMatchIn(text) == true
        val hasNumber = number.isNotEmpty() && (" $number " in text || " $network$number " in text)
        val exactSub = minor.isNotBlank() && (" $number $minor " in text ||
            " ${call}DT$minor " in text || " $call DT$minor " in text)
        val suffixNumber = match?.groupValues?.get(1).orEmpty()
        val score = when {
            station.sub && !exactSub && !hasNetwork -> 0
            !station.sub && !hasNetwork && suffixNumber.isNotEmpty() && suffixNumber != "1" && suffixNumber != number -> 0
            match != null && exactSub -> 150
            match != null && (hasNetwork || !station.sub) -> 110
            hasCity && hasNetwork -> 70
            else -> 0
        }
        if (score == 0) null else feed to (score + (if (hasNetwork) 10 else 0) +
            (if (hasNumber) 6 else 0) + (if (hasCity) 4 else 0))
    }.sortedByDescending { it.second }.map { it.first }
}
