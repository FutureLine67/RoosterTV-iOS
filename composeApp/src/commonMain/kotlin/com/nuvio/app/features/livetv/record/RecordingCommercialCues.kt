package com.nuvio.app.features.livetv.record

import kotlin.math.roundToLong

internal data class CommercialCueSegment(val sequence: Long, val durationUs: Long, val commercial: Boolean)
internal data class CommercialCueSnapshot(val segments: List<CommercialCueSegment>, val ended: Boolean)

/** Pure cue parsing. A provider snapshot is not itself a saved recording timeline. */
internal object RecordingCommercialCues {
    const val COMMERCIAL_TAG = "#NUVIO-COMMERCIAL"
    const val MAX_PLAYLIST_BYTES = 1024 * 1024
    const val MAX_SEGMENTS = 16_384
    private const val MAX_LINES = 65_536
    private const val MAX_SEGMENT_US = 86_400_000_000L
    private val elapsed = Regex("""(?:^|,)ElapsedTime=(?:"([^"]*)"|([^,]*))""", RegexOption.IGNORE_CASE)
    private val total = Regex("""(?:^|,)Duration=(?:"([^"]*)"|([^,]*))""", RegexOption.IGNORE_CASE)

    fun snapshot(text: String): CommercialCueSnapshot? = parse(text, provider = true)

    /** Read only confirmed saved tags in a completed media playlist, never discontinuity guesses. */
    fun savedPlaylist(text: String, durationMs: Long): List<CommercialBreak> {
        val saved = parse(text, provider = false)?.takeIf { it.ended } ?: return emptyList()
        val timeline = RecordingCommercialCueTimeline()
        saved.segments.forEach { timeline.append(it) }
        return timeline.finish(durationMs, timingVerified = true)
    }

    private fun parse(text: String, provider: Boolean): CommercialCueSnapshot? {
        if (!commercialTextWithin(text, MAX_PLAYLIST_BYTES)) return null
        val segments = ArrayList<CommercialCueSegment>()
        var sequence = 0L
        var durationUs: Long? = null
        var remainingUs = 0L
        var unboundedStart = -1
        var savedMark = false
        var ended = false
        var lines = 0
        for (raw in text.lineSequence()) {
            if (++lines > MAX_LINES) return null
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-STREAM-INF:") -> return null // Caller selects the saved video rendition.
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    if (segments.isNotEmpty()) return null
                    sequence = line.substringAfter(':').toLongOrNull()?.takeIf { it >= 0 } ?: return null
                }
                line.startsWith("#EXTINF:") -> {
                    val seconds = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                    durationUs = seconds?.takeIf { it.isFinite() && it > 0 && it <= 86_400 }
                        ?.let { (it * 1_000_000).roundToLong() }?.takeIf { it in 1..MAX_SEGMENT_US }
                    if (durationUs == null) return null
                }
                provider && line == "#EXT-X-CUE-IN" -> {
                    if (unboundedStart >= 0) for (index in unboundedStart until segments.size)
                        segments[index] = segments[index].copy(commercial = true)
                    unboundedStart = -1; remainingUs = 0
                }
                provider && (line == "#EXT-X-CUE-OUT" || line.startsWith("#EXT-X-CUE-OUT:")) -> {
                    val seconds = line.substringAfter(':', "").removePrefix("DURATION=").substringBefore(',').toDoubleOrNull()
                    remainingUs = seconds?.takeIf { it.isFinite() && it > 0 && it <= 86_400 }
                        ?.let { (it * 1_000_000).roundToLong() } ?: 0
                    // Only a genuinely bare OUT can wait for IN. An invalid explicit duration
                    // must not retroactively turn ordinary programme segments into a break.
                    unboundedStart = if (line == "#EXT-X-CUE-OUT") segments.size else -1
                }
                provider && line.startsWith("#EXT-X-CUE-OUT-CONT:") -> {
                    val fields = line.substringAfter(':')
                    fun attr(pattern: Regex): Double? = pattern.find(fields)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.toDoubleOrNull()
                    val passed = attr(elapsed) ?: fields.substringBefore('/').toDoubleOrNull()
                    val length = attr(total) ?: fields.substringAfter('/', "").toDoubleOrNull()
                    remainingUs = if (passed != null && length != null && passed.isFinite() && length.isFinite() && passed >= 0 && length in 0.0..86_400.0)
                        ((length - passed).coerceAtLeast(0.0) * 1_000_000).roundToLong() else 0
                    unboundedStart = -1
                }
                !provider && line == COMMERCIAL_TAG -> savedMark = true
                line == "#EXT-X-ENDLIST" -> ended = true
                line.isNotEmpty() && !line.startsWith('#') -> {
                    val duration = durationUs ?: return null
                    if (ended || segments.size == MAX_SEGMENTS || sequence == Long.MAX_VALUE) return null
                    val marked = if (provider) remainingUs > 0 && duration <= remainingUs + 1000 else savedMark
                    segments += CommercialCueSegment(sequence++, duration, marked)
                    remainingUs = (remainingUs - duration).coerceAtLeast(0)
                    durationUs = null; savedMark = false
                }
            }
        }
        return CommercialCueSnapshot(segments, ended)
    }
}

/** Only fully appended segments advance this clock. A partial append makes cue offsets unknown. */
internal class RecordingCommercialCueTimeline {
    private var cursorUs = 0L
    private var lastSequence = -1L
    private var valid = true
    private var accepted = 0
    private val intervals = ArrayList<CommercialBreak>()

    fun invalidate() { valid = false }

    fun append(segment: CommercialCueSegment, fullySaved: Boolean = true, partialBytes: Boolean = false): Boolean {
        if (partialBytes) { invalidate(); return false }
        if (!valid || !fullySaved || segment.sequence <= lastSequence) return false
        if (segment.sequence < 0 || segment.durationUs !in 1..86_400_000_000L || ++accepted > RecordingCommercialCues.MAX_SEGMENTS ||
            cursorUs > Long.MAX_VALUE - segment.durationUs) { invalidate(); return false }
        val end = cursorUs + segment.durationUs
        if (segment.commercial) {
            if (intervals.size == RecordingCommercials.MAX_BREAKS) { invalidate(); return false }
            intervals += CommercialBreak((cursorUs / 1000.0).roundToLong(), (end / 1000.0).roundToLong())
        }
        cursorUs = end; lastSequence = segment.sequence
        return true
    }

    /** Flat TS/MP4 needs an independent media-clock proof; playlist length alone is insufficient. */
    fun finish(durationMs: Long, timingVerified: Boolean = false): List<CommercialBreak> {
        if (!valid || !timingVerified || durationMs <= 0 || (cursorUs / 1000.0).roundToLong() != durationMs) return emptyList()
        return RecordingCommercials.merge(intervals, durationMs)
    }
}
