package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.model.BackupOrder
import com.nuvio.app.features.livetv.sports.probe.SportsProbeResult
import com.nuvio.app.features.livetv.sports.probe.SportsProbeStatus
import kotlin.math.roundToInt

internal enum class SportsQualitySource { PLAYBACK, PROVIDER, SAVED }

internal data class SportsChannelQuality(
    val height: Int,
    val frameRate: Float,
    val label: String,
    val source: SportsQualitySource,
    val reportedRateLabel: String? = null,
)

/** Device-local channel quality also contains plain FHD/HD/etc. from older versions. */
private val measuredFormat = Regex("""(\d{1,5})×(\d{1,5})(?: · ([\d.]+) fps)?""")

internal fun measuredSportsQuality(width: Int?, height: Int?, frameRate: Float?): SportsChannelQuality? {
    if (width == null || width !in 1..16384 || height == null || height !in 1..16384) return null
    val rate = frameRate?.takeIf { it in 1f..240f }?.let { (it * 1000).roundToInt() / 1000f } ?: 0f
    val label = buildString {
        append("${width}×${height}")
        if (rate != 0f) {
            append(" · ")
            append(if (rate == rate.toInt().toFloat()) rate.toInt().toString() else rate.toString())
            append(" fps")
        }
    }
    return SportsChannelQuality(height, rate, label, SportsQualitySource.PLAYBACK)
}

private fun readMeasuredQuality(value: String?): SportsChannelQuality? {
    if (value == null || '×' !in value) return null
    val result = measuredFormat.matchEntire(value) ?: return null
    return measuredSportsQuality(result.groupValues[1].toIntOrNull(), result.groupValues[2].toIntOrNull(),
        result.groupValues[3].toFloatOrNull())
}

/** A retune can expose the same dimensions before its frame rate is known. */
internal fun retainMeasuredSportsFrameRate(cached: String?, observed: String): String {
    if (cached == null || !cached.startsWith("$observed · ")) return observed
    val previous = readMeasuredQuality(cached) ?: return observed
    return if (previous.frameRate > 0f) previous.label else observed
}

/** Keep the matcher's existing coarse grades for selecting possible channels and the Watch button. */
internal fun matchQualityTier(cached: String): String {
    val height = readMeasuredQuality(cached)?.height ?: return cached
    return sportsQualityTier(height)
}

internal fun sportsQualityTier(height: Int): String = when {
    height >= 1800 -> "4K"
    height >= 1000 -> "FHD"
    height >= 700 -> "HD"
    height > 0 -> "SD"
    else -> BackupOrder.UNKNOWN
}

internal data class SportsChannelRowInfo(
    val match: ChannelMatch, val copies: Int, val hasCatchup: Boolean, val quality: SportsChannelQuality?,
    val usedBackup: Boolean = false,
)

/** Keep recently failed feeds separate so every copy remains available to retry. */
internal fun sportsFailedChannelRows(failed: List<ChannelMatch>, channelQuality: Map<String, String>): List<SportsChannelRowInfo> =
    sportsGameChannelRows(failed, channelQuality, bestFirst = true).map { it.copy(usedBackup = true) }

internal fun sportsChannelQuality(name: String, cached: String?, providerHint: String? = null): SportsChannelQuality? {
    val measured = readMeasuredQuality(cached)
    val reported = reportedSportsQuality(name)
    if (measured != null) {
        return if (measured.frameRate == 0f && reported != null && reported.height == measured.height && reported.frameRate > 0f) {
            measured.copy(frameRate = reported.frameRate, reportedRateLabel = reported.label)
        } else measured
    }
    val saved = cached?.let(::reportedSportsQuality)
    val label = when {
        saved != null && (reported == null || sportsQualityTier(reported.height) != saved.label) -> saved
        reported != null -> reported
        else -> providerHint?.let(::reportedSportsQuality)
    } ?: return null
    val source = if (label == saved && label != reported) SportsQualitySource.SAVED else SportsQualitySource.PROVIDER
    return SportsChannelQuality(label.height, label.frameRate, label.label, source)
}

internal fun sportsGameChannelRows(
    matches: List<ChannelMatch>,
    channelQuality: Map<String, String>,
    bestFirst: Boolean,
    ranking: BackupOrder.Ranking? = null,
    checks: Map<String, SportsProbeResult>? = null,
): List<SportsChannelRowInfo> {
    fun row(match: ChannelMatch, copies: Int, hasCatchup: Boolean) = SportsChannelRowInfo(
        match, copies, hasCatchup, sportsChannelQuality(match.channel.name, channelQuality[match.channel.key], match.quality)
    )
    if (checks == null && !bestFirst && ranking == null) return SportsMatcher.groupCopies(matches).map { group ->
        row(group.first(), group.size, group.any { it.catchup })
    }
    val rows = matches.distinctBy { it.channel.key }.map { row(it, 1, it.catchup) }
    val sorted = if (bestFirst) rows.sortedWith(
        compareByDescending<SportsChannelRowInfo> { it.quality?.height ?: 0 }.thenByDescending { it.quality?.frameRate ?: 0f }
    ) else rows
    if (ranking == null && checks == null) return sorted
    // Manual picks stay first. Then Channel Order; inside each of its places the channel checks
    // decide (working first, failed last), so a working backup playlist never jumps your main one.
    val (pinned, automatic) = sorted.partition { it.match.score >= 150 }
    val checked = if (checks == null) automatic else automatic.sortedBy {
        when (checks[it.match.channel.key]?.status) {
            SportsProbeStatus.WORKING -> 0
            SportsProbeStatus.UNAVAILABLE -> 2
            else -> 1
        }
    }
    val ordered = ranking?.sorted(checked, channel = { it.match.channel }) { sportsQualityTier(it.quality?.height ?: 0) } ?: checked
    return pinned + ordered
}

internal fun orderSportsMatches(
    matches: List<ChannelMatch>,
    ranking: BackupOrder.Ranking?,
    heightOf: (ChannelMatch) -> Int = { sportsChannelQuality(it.channel.name, it.quality)?.height ?: 0 },
): List<ChannelMatch> {
    if (ranking == null || matches.size < 2) return matches
    val (pinned, automatic) = matches.partition { it.score >= 150 }
    return pinned + ranking.sorted(automatic, channel = { it.channel }) { sportsQualityTier(heightOf(it)) }
}

/** The short badge for the picture size: 4K, FHD, HD or SD; null when the size is unknown. */
internal val SportsChannelQuality.tier: String?
    get() = when {
        height >= 1800 -> "4K"
        height >= 900 -> "FHD"
        height >= 650 -> "HD"
        height > 0 -> "SD"
        else -> null
    }

/** The frame rate badge ("25fps", "50fps"…) whenever the rate is known. */
internal val SportsChannelQuality.rateBadge: String?
    get() = frameRate.takeIf { it in 10f..240f }?.let { "${it.roundToInt()}fps" }

/** The quality came from checking the stream itself (not the name or a saved guess). */
internal val SportsChannelQuality.measured: Boolean get() = source == SportsQualitySource.PLAYBACK

/** How it ranks for the BEST tag: bigger picture first, then smoother motion. */
internal val SportsChannelQuality.rank: Int get() = height * 1000 + frameRate.roundToInt()

/**
 * The row to tag BEST: of the ones not found broken, the biggest picture, then the smoothest.
 * Null when there's only one, nothing says its quality, or the top ones are all the same (a BEST
 * that doesn't pick anything out would only add noise).
 */
internal fun bestChannelKey(rows: List<SportsChannelRowInfo>, checks: Map<String, SportsProbeResult>): String? {
    if (rows.size < 2) return null
    val ranked = rows.mapNotNull { r ->
        if (checks[r.match.channel.key]?.status == SportsProbeStatus.UNAVAILABLE) return@mapNotNull null
        r.quality?.rank?.takeIf { it > 0 }?.let { r.match.channel.key to it }
    }
    val top = ranked.maxOfOrNull { it.second } ?: return null
    if (ranked.size == rows.size && ranked.all { it.second == top }) return null
    return ranked.first { it.second == top }.first
}

/** The channel list's check, in numbers: (working, broken, not checked, busy, newest check time). */
internal data class SportsCheckCounts(val total: Int, val working: Int, val broken: Int, val notChecked: Int, val busy: Boolean, val newestMs: Long)

/** Null before anything has been checked. Only a channel found broken counts against the list. */
internal fun sportsCheckCounts(results: List<SportsProbeResult?>): SportsCheckCounts? {
    val done = results.filterNotNull()
    if (done.isEmpty()) return null
    val busy = done.any { it.status == SportsProbeStatus.QUEUED || it.status == SportsProbeStatus.CHECKING }
    val working = done.count { it.status == SportsProbeStatus.WORKING }
    val broken = done.count { it.status == SportsProbeStatus.UNAVAILABLE }
    val running = done.count { it.status == SportsProbeStatus.QUEUED || it.status == SportsProbeStatus.CHECKING }
    return SportsCheckCounts(results.size, working, broken, results.size - working - broken - running, busy, done.maxOf { it.checkedAtMs })
}
