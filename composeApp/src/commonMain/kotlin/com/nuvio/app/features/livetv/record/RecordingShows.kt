package com.nuvio.app.features.livetv.record

/** What Recorded shows: a recording on its own, or a show's completed episodes together. */
internal sealed interface RecordedEntry {
    val key: String
}

internal data class SingleRecording(val rec: LiveTvRecording) : RecordedEntry {
    override val key: String get() = recordingEntryKey(rec)
}

internal data class RecordedShow(
    override val key: String,
    val title: String,
    /** Watching order: season/episode when supplied by the guide, then the time it aired. */
    val episodes: List<LiveTvRecording>,
) : RecordedEntry

/** Network and local recordings can have the same stored id. Keep their actions and rows distinct. */
internal fun recordingEntryKey(rec: LiveTvRecording): String =
    (if (rec.dir.startsWith(NetworkLibrary.DIR_PREFIX)) "n:" else "d:") + rec.id

internal val RECORDING_EPISODE_NUMBERS = Regex("""(?i)s\s*0*(\d{1,3})\s*[.\- ]?\s*e\s*0*(\d{1,4})""")

internal fun recordingAiredMs(rec: LiveTvRecording): Long =
    rec.programStartMs.takeIf { it > 0 } ?: rec.startedAtMs

private fun episodeNumbers(episode: String?): Pair<Int, Int>? =
    episode?.let { RECORDING_EPISODE_NUMBERS.find(it) }
        ?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

private val EPISODE_ORDER = compareBy<LiveTvRecording>(
    { episodeNumbers(it.episode)?.first ?: Int.MAX_VALUE },
    { episodeNumbers(it.episode)?.second ?: Int.MAX_VALUE },
    { recordingAiredMs(it) },
)

private val TITLE_WHITESPACE = Regex("\\s+")

/** Where a guide title splits into the show and the rest: "South Park - City Endings", "Show: Special". */
private val SHOW_PART_SPLIT = Regex("""\s+[-\u2013\u2014|]\s+|:\s+""")

/** The show's part of a guide title ("South Park" for "South Park - City Endings"), or null if it has none. */
internal fun recordingShowPart(title: String): String? =
    SHOW_PART_SPLIT.find(title)?.let { title.substring(0, it.range.first).trim() }?.takeIf { it.length >= 2 }

/** The rest of a guide title after the show's part ("City Endings"), or null. */
internal fun recordingTitleRest(title: String): String? =
    SHOW_PART_SPLIT.find(title)?.let { title.substring(it.range.last + 1).trim() }?.takeIf { it.isNotEmpty() }

/**
 * Completed recordings of the same show (two or more) become one folder, placed at the newest
 * first member's position in the input. Recording and failed entries stay separate. Grouping
 * is presentation only: it neither moves files nor changes the series rule that made them.
 * The same show: the same title, or a title that is another recording's title plus a part
 * ("South Park - City Endings" with "South Park") when both matched the same show ([posterOf]:
 * the same poster).
 */
internal fun groupRecorded(
    recordings: List<LiveTvRecording>,
    posterOf: (LiveTvRecording) -> String? = { null },
): List<RecordedEntry> {
    fun normalized(title: String) = title.trim().lowercase().replace(TITLE_WHITESPACE, " ")
    fun foldable(rec: LiveTvRecording) = rec.status == RecordingStatus.DONE && rec.title.isNotBlank()

    val foldables = recordings.filter(::foldable)
    val byTitle = foldables.groupBy { normalized(it.title) }
    fun showOf(rec: LiveTvRecording): String {
        val title = normalized(rec.title)
        val base = recordingShowPart(title) ?: return title
        val poster = posterOf(rec) ?: return title
        return if (byTitle[base]?.any { posterOf(it) == poster } == true) base else title
    }
    val keyOf = HashMap<String, String>()
    foldables.forEach { keyOf[recordingEntryKey(it)] = showOf(it) }
    val groups = foldables.groupBy { keyOf.getValue(recordingEntryKey(it)) }.filterValues { it.size >= 2 }
    val placed = HashSet<String>()
    val entries = ArrayList<RecordedEntry>()
    for (rec in recordings) {
        val key = keyOf[recordingEntryKey(rec)]
        val group = key?.let { groups[it] }
        if (group != null) {
            if (placed.add(key)) {
                val name = group.firstOrNull { normalized(it.title) == key }?.title ?: group.first().title
                entries += RecordedShow("show:$key", name, group.sortedWith(EPISODE_ORDER))
            }
        } else entries += SingleRecording(rec)
    }
    return entries
}
