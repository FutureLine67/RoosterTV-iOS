package com.nuvio.app.features.livetv.record

import kotlin.math.roundToLong

/** Milliseconds on the saved recording's playback clock, never guide time or transport PTS. */
internal data class CommercialBreak(val startMs: Long, val endMs: Long)

/** One jump per interval per viewing. An explicit rewind can then play that interval normally. */
internal class RecordingAutoSkip {
    private val skipped = mutableSetOf<CommercialBreak>()
    fun claim(interval: CommercialBreak): Boolean = interval.startMs >= 0 && interval.endMs > interval.startMs &&
        skipped.size < RecordingCommercials.MAX_BREAKS && skipped.add(interval)
    fun claimed(interval: CommercialBreak): Boolean = interval in skipped

    fun automaticTarget(breaks: List<CommercialBreak>, positionMs: Long, enabled: Boolean = false,
        positionReady: Boolean = false, playing: Boolean = false, scrubbing: Boolean = false): Long? {
        if (!enabled || !positionReady || !playing || scrubbing) return null
        return RecordingCommercials.active(breaks, positionMs)?.takeIf(::claim)?.endMs
    }

    /** The caller supplies a fresh player position; an old displayed button cannot skip a new break. */
    fun manualTarget(breaks: List<CommercialBreak>, shown: CommercialBreak, positionMs: Long): Long? {
        if (RecordingCommercials.active(breaks, positionMs) != shown) return null
        claim(shown)
        return shown.endMs
    }
}

/** Brian's EDL/merge/once-per-view policy, without file IO, settings or detector processes. */
internal object RecordingCommercials {
    const val MAX_EDL_BYTES = 256 * 1024
    const val MAX_BREAKS = 4096
    private const val MAX_EDL_LINES = 16_384
    private val fields = Regex("\\s+")

    /** The list is normalized and sorted once when the recording opens, not on each player tick. */
    fun active(breaks: List<CommercialBreak>, positionMs: Long): CommercialBreak? {
        val index = breaks.binarySearchBy(positionMs) { it.startMs }
        return breaks.getOrNull(if (index >= 0) index else -index - 2)?.takeIf { positionMs < it.endMs }
    }

    /** Comskip seconds, with only cut (0) and commercial (3) actions admitted. */
    fun edl(text: String, durationMs: Long): List<CommercialBreak> {
        if (durationMs <= 0 || !commercialTextWithin(text, MAX_EDL_BYTES)) return emptyList()
        val result = ArrayList<CommercialBreak>()
        var lines = 0
        for (line in text.lineSequence()) {
            if (++lines > MAX_EDL_LINES) return emptyList()
            val columns = line.trim().split(fields, limit = 4)
            if (columns.size < 3 || (columns[2] != "0" && columns[2] != "3")) continue
            val start = columns[0].toDoubleOrNull() ?: continue
            val end = columns[1].toDoubleOrNull() ?: continue
            if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start || start >= durationMs / 1000.0) continue
            val from = (start * 1000).roundToLong()
            val to = (end.coerceAtMost(durationMs / 1000.0) * 1000).roundToLong().coerceAtMost(durationMs)
            if (to <= from) continue
            if (result.size == MAX_BREAKS) return emptyList()
            result += CommercialBreak(from, to)
        }
        return merge(result, durationMs)
    }

    /** Clamp, sort and merge overlap/touching ranges before coverage is measured. */
    fun merge(intervals: List<CommercialBreak>, durationMs: Long): List<CommercialBreak> {
        if (durationMs <= 0 || intervals.size > MAX_BREAKS) return emptyList()
        val sorted = intervals.mapNotNull { interval ->
            val end = minOf(interval.endMs, durationMs)
            interval.takeIf { it.startMs >= 0 && end > it.startMs }?.copy(endMs = end)
        }.sortedBy { it.startMs }
        val result = ArrayList<CommercialBreak>()
        for (interval in sorted) {
            val previous = result.lastOrNull()
            if (previous == null || previous.endMs < interval.startMs) result += interval
            else if (interval.endMs > previous.endMs) result[result.lastIndex] = previous.copy(endMs = interval.endMs)
        }
        return result
    }

    /** Invalid/unknown duration cannot authorize a skip. Double avoids adding untrusted Longs. */
    fun exceedsSkipLimit(breaks: List<CommercialBreak>, durationMs: Long): Boolean = durationMs <= 0 ||
        breaks.size > MAX_BREAKS || merge(breaks, durationMs).sumOf { (it.endMs - it.startMs).toDouble() } > durationMs * 0.65

    /** External EDL wins; otherwise preserve provider boundaries and add only disjoint detection. */
    fun playbackBreaks(provider: List<CommercialBreak>, detectedEdl: String?, durationMs: Long,
        externalEdl: String? = null): List<CommercialBreak> {
        fun admitted(intervals: List<CommercialBreak>): List<CommercialBreak> =
            intervals.takeUnless { exceedsSkipLimit(it, durationMs) }.orEmpty()
        val external = externalEdl?.let { admitted(edl(it, durationMs)) }.orEmpty()
        if (external.isNotEmpty()) return external
        val cues = admitted(merge(provider, durationMs))
        val detected = admitted(edl(detectedEdl.orEmpty(), durationMs))
        if (cues.isEmpty()) return detected
        if (detected.isEmpty()) return cues
        var cueIndex = 0
        val extra = detected.filter { interval ->
            while (cueIndex < cues.size && cues[cueIndex].endMs <= interval.startMs) cueIndex++
            cueIndex == cues.size || interval.endMs <= cues[cueIndex].startMs
        }
        val combined = (cues + extra).sortedBy { it.startMs }
        return if (combined.size > MAX_BREAKS || exceedsSkipLimit(combined, durationMs)) cues else combined
    }
}

/** Check character count before allocating the bounded UTF-8 representation. */
internal fun commercialTextWithin(text: String, maxBytes: Int): Boolean =
    text.length <= maxBytes && text.encodeToByteArray().size <= maxBytes
