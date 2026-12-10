package com.nuvio.app.features.livetv.record.documents

internal data class RecordingDocumentSpan(val part: Int, val offset: Long, val count: Long)
internal data class RecordingDocumentRange(val start: Long, val count: Long)

/** One logical byte stream; no container/audio rewrite and no whole-recording materialization. */
internal object RecordingDocumentRanges {
    fun writeSpans(position: Long, count: Int, partBytes: Long = RecordingDocumentMedia.PART_BYTES,
        maxParts: Int = RecordingDocumentMedia.MAX_PARTS): List<RecordingDocumentSpan> {
        require(position >= 0 && count >= 0 && partBytes in 1..RecordingDocumentMedia.PART_BYTES && maxParts in 1..RecordingDocumentMedia.MAX_PARTS)
        require(position <= partBytes * maxParts && count.toLong() <= partBytes * maxParts - position)
        var at = position
        var remaining = count.toLong()
        return buildList {
            while (remaining > 0) {
                val part = (at / partBytes).toInt()
                val offset = at % partBytes
                val take = minOf(remaining, partBytes - offset)
                add(RecordingDocumentSpan(part, offset, take))
                at += take; remaining -= take
            }
        }
    }

    fun readSpans(lengths: List<Long>, position: Long, count: Long): List<RecordingDocumentSpan> {
        require(lengths.size <= RecordingDocumentMedia.MAX_PARTS && lengths.all { it in 0..RecordingDocumentMedia.PART_BYTES })
        val total = lengths.sum()
        require(position >= 0 && count >= 0 && position <= total && count <= total - position)
        var skip = position
        var remaining = count
        return buildList {
            for ((index, length) in lengths.withIndex()) {
                if (remaining == 0L) break
                if (skip >= length) { skip -= length; continue }
                val take = minOf(remaining, length - skip)
                add(RecordingDocumentSpan(index, skip, take))
                remaining -= take; skip = 0
            }
            check(remaining == 0L)
        }
    }

    /** Null rejects malformed/multiple/unsatisfiable ranges; missing header is the complete stream. */
    fun http(header: String?, length: Long): RecordingDocumentRange? {
        if (length < 0) return null
        if (header == null) return RecordingDocumentRange(0, length)
        if (header.length > 128 || !header.startsWith("bytes=") || ',' in header || length == 0L) return null
        val pair = header.removePrefix("bytes=").split('-')
        if (pair.size != 2 || pair.any { piece -> piece.any { it !in '0'..'9' } }) return null
        if (pair[0].isEmpty()) {
            val suffix = pair[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val count = minOf(suffix, length)
            return RecordingDocumentRange(length - count, count)
        }
        val start = pair[0].toLongOrNull()?.takeIf { it < length } ?: return null
        val end = if (pair[1].isEmpty()) length - 1 else pair[1].toLongOrNull()?.coerceAtMost(length - 1) ?: return null
        return if (end >= start) RecordingDocumentRange(start, end - start + 1) else null
    }
}
