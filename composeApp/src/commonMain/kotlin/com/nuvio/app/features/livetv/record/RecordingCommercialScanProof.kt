package com.nuvio.app.features.livetv.record

/** The native completion record is evidence of a complete read, not just a successful exit. */
internal object RecordingCommercialScanProof {
    private val complete = Regex("FILE PROCESSING COMPLETE\\s+(\\d{1,15}) FRAMES AT\\s+(\\d{1,9})")
    const val MAX_SUMMARY_BYTES = 4096

    fun verified(summary: String, edl: String, durationMs: Long): String {
        require(durationMs > 0 && commercialTextWithin(summary, MAX_SUMMARY_BYTES))
        val fields = requireNotNull(complete.matchEntire(summary.trim())) { "Incomplete commercial scan" }
        val frames = fields.groupValues[1].toDouble()
        val rate = fields.groupValues[2].toDouble() / 100.0
        val readMs = frames * 1000.0 / rate
        // Phone scans fail closed on short/truncated reads too. TV's fixed 30-second floor
        // could admit only a small fraction of a short recording. Allow 5%, capped at 30s.
        val tolerance = minOf(30_000.0, durationMs * 0.05).coerceAtLeast(500.0)
        require(rate > 0 && rate <= 1000 && frames > 0 && readMs.isFinite() &&
            readMs >= durationMs - tolerance && readMs <= durationMs + tolerance) { "Scan length differs from saved recording" }
        require(commercialTextWithin(edl, RecordingCommercials.MAX_EDL_BYTES))
        val breaks = RecordingCommercials.edl(edl, durationMs)
        require(!RecordingCommercials.exceedsSkipLimit(breaks, durationMs)) { "Unreliable commercial coverage" }
        return breaks.filter { it.endMs - it.startMs >= 5_000 }.joinToString("\n") {
            "${it.startMs / 1000.0}\t${it.endMs / 1000.0}\t0"
        }
    }

    fun budgetMs(durationMs: Long): Long = (durationMs.coerceIn(0, 2 * 60 * 60 * 1000L) * 3)
        .coerceIn(60_000L, 2 * 60 * 60 * 1000L)
}
