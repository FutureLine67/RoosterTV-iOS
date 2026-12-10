package com.nuvio.app.features.livetv.model

import com.nuvio.app.features.player.languageLabelResForCode
import com.nuvio.app.features.player.normalizeLanguageCode

private val explicitLanguageLabel = Regex(
    """(?:^|[^\p{L}\p{N}])(?:audio|language)\s*[:=]\s*([\p{L}-]+)""",
    RegexOption.IGNORE_CASE,
)
private val languageQualifier = Regex("""[\[(]([^\])]+)[\])]""")
private val languageSuffix = Regex("""\s*[:|]\s*([\p{L}-]+)\s*$""")
private val providerTimestamp = Regex("""\s*\(\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}(?::\d{2})?(?:Z|[+-]\d{2}:\d{2})?\)\s*$""")
private val spanishFeedLabel = Regex("""(?<![\p{L}])en espa[nñ]ol(?![\p{L}])""", RegexOption.IGNORE_CASE)
private val languageNames = mapOf(
    "english" to "en", "spanish" to "es", "español" to "es", "espanol" to "es",
    "french" to "fr", "français" to "fr", "francais" to "fr", "german" to "de", "deutsch" to "de",
    "portuguese" to "pt", "português" to "pt", "portugues" to "pt",
    "italian" to "it", "italiano" to "it", "dutch" to "nl", "nederlands" to "nl",
    "arabic" to "ar", "العربية" to "ar", "hindi" to "hi", "हिन्दी" to "hi",
    "polish" to "pl", "polski" to "pl", "russian" to "ru", "русский" to "ru",
    "turkish" to "tr", "türkçe" to "tr", "greek" to "el", "ελληνικά" to "el",
    "chinese" to "zh", "mandarin" to "zh", "japanese" to "ja", "korean" to "ko",
    "vietnamese" to "vi", "swedish" to "sv", "norwegian" to "no", "danish" to "da",
    "romanian" to "ro", "ukrainian" to "uk", "czech" to "cs", "finnish" to "fi",
)
private val languageCode = Regex("""[a-z]{2,3}(?:-[a-z0-9]{2,8})*""")

private fun declaredGuideLanguages(value: String?): Set<String> =
    value.orEmpty().take(256).split(',', ';', '/', '|').mapNotNullTo(mutableSetOf()) { token ->
        val raw = token.trim().lowercase().replace('_', '-')
        languageNames[raw] ?: normalizeLanguageCode(raw.takeIf(languageCode::matches))
            ?.substringBefore('-')?.takeIf { languageLabelResForCode(it) != null || it in languageNames.values }
    }

/**
 * A declared channel language is preferred to a provider label. Country codes, TV guide IDs,
 * and words within event names (such as "English Football League") carry no audio information.
 */
internal fun guideChannelLanguages(channel: LiveChannel): Set<String> {
    val declared = declaredGuideLanguages(channel.guideLanguage)
    if (declared.isNotEmpty()) return declared

    val name = channel.name.take(512).replace(providerTimestamp, "")
    val named = mutableSetOf<String>()
    if (spanishFeedLabel.containsMatchIn(name)) named += "es"
    explicitLanguageLabel.findAll(name).forEach { named += declaredGuideLanguages(it.groupValues[1]) }
    languageQualifier.findAll(name).forEach { match ->
        languageNames[match.groupValues[1].trim().lowercase()]?.let(named::add)
    }
    languageSuffix.find(name)?.groupValues?.get(1)?.lowercase()?.let(languageNames::get)?.let(named::add)
    if (named.isNotEmpty()) return named

    // A language as a whole category label or delimited segment is stronger than a term inside a
    // category name ("English Football", for example, may be a competition instead of an audio lane).
    return channel.group.take(256).split('|', ':').mapNotNullTo(mutableSetOf()) { token ->
        languageNames[token.trim().trim('[', ']', '(', ')').lowercase()]
    }
}

internal enum class GuideCoverage { LISTINGS, MISSING, PLACEHOLDER }

internal enum class GuideCoverageFilter(val coverage: GuideCoverage?) {
    ALL(null), HAS_LISTINGS(GuideCoverage.LISTINGS), NO_LISTINGS(GuideCoverage.MISSING), PLACEHOLDER_ONLY(GuideCoverage.PLACEHOLDER)
}

private val genericGuideTitles = setOf(
    "programming", "regular programming", "no programming", "scheduled programming",
    "no information", "no info", "no epg", "no guide data", "no program information",
    "no programme information", "no program available", "no programme available",
    "program information unavailable", "programme information unavailable", "no listings",
    "schedule unavailable", "schedule not available", "no schedule", "no event", "no event scheduled",
    "no event streaming", "event not available", "channel off air", "off air", "tba", "to be announced",
)
private val notTitleChar = Regex("""[^\p{L}\p{N}]+""")
private fun guideTitleKey(value: String): String = value.take(512).lowercase().replace(notTitleChar, " ").trim()

/** Only replace an exact channel label on the timeline when it is a long, detail-free block. */
internal fun isGuidePlaceholder(program: EpgProgram, channel: LiveChannel): Boolean =
    isPlaceholder(program, channel, minimumChannelLabelDurationMs = 6 * 60 * 60 * 1000L)

private fun isPlaceholder(program: EpgProgram, channel: LiveChannel, minimumChannelLabelDurationMs: Long): Boolean {
    val title = guideTitleKey(program.title)
    if (title.isEmpty() || title in genericGuideTitles) return true

    if (program.stopMs - program.startMs < minimumChannelLabelDurationMs ||
        !program.description.isNullOrBlank() || !program.category.isNullOrBlank() || !program.episode.isNullOrBlank() ||
        program.year != null || program.people.isNotEmpty()
    ) return false
    return title == guideTitleKey(channel.name) || channel.tvgName?.let(::guideTitleKey) == title
}

/** Classifies only provider listings overlapping the guide filter's window. */
internal fun guideCoverage(
    channel: LiveChannel,
    programs: List<EpgProgram>,
    fromMs: Long,
    toMs: Long,
): GuideCoverage {
    var hasPlaceholder = false
    for (program in programs) {
        if (program.startMs >= toMs || program.stopMs <= fromMs || program.stopMs <= program.startMs) continue
        if (!isPlaceholder(program, channel, minimumChannelLabelDurationMs = 0L)) return GuideCoverage.LISTINGS
        hasPlaceholder = true
    }
    return if (hasPlaceholder) GuideCoverage.PLACEHOLDER else GuideCoverage.MISSING
}
