package com.nuvio.app.features.livetv.model

import com.nuvio.app.features.livetv.sports.SportsAddonSource

/** One heading in the Backups list (a playlist, an add-on or a quality) and its channels. */
data class BackupSection(
    val key: String,
    /** The heading; blank for [BackupOrder.NONE] (one list, no headings). */
    val title: String,
    val addon: Boolean,
    val channels: List<LiveChannel>,
)

/** A preferred group within one playlist. */
data class PreferredGroup(val sourceId: String, val name: String)

/**
 * How the player's Backups list is split under headings ([LiveTvSettings.backupGroupBy]) and in
 * what order ([LiveTvSettings.backupSourceOrder], [LiveTvSettings.backupQualityOrder],
 * [LiveTvSettings.backupGroupOrder]). Sports also uses these preferences to rank game channels.
 * Settings › Live TV › Watching › Channel Order; shared with the TVs.
 */
object BackupOrder {
    const val SOURCE = "SOURCE"
    const val QUALITY = "QUALITY"
    const val NONE = "NONE"

    /** No quality in the channel's name. */
    const val UNKNOWN = "?"
    val QUALITIES = listOf("4K", "FHD", "HD", "SD", UNKNOWN)

    private const val ADDON = "addon|"

    fun groupBy(s: LiveTvSettings): String = s.backupGroupBy.takeIf { it == QUALITY || it == NONE } ?: SOURCE

    fun isAddon(ch: LiveChannel): Boolean = ch.sourceId == SportsAddonSource.SOURCE_ID

    /** What a channel is ordered by in the playlist / add-on list: the playlist's id, or the add-on's name. */
    fun sourceKey(ch: LiveChannel): String = if (isAddon(ch)) addonKey(ch.sourceName) else ch.sourceId

    fun addonKey(name: String): String = ADDON + name

    fun isAddonKey(key: String): Boolean = key.startsWith(ADDON)

    fun addonName(key: String): String = key.removePrefix(ADDON)

    fun quality(ch: LiveChannel): String = qualityOf(ch.name) ?: UNKNOWN

    /** The picture quality a channel's name gives ("4K", "FHD", "HD", "SD"), if any. */
    fun qualityOf(name: String): String? {
        val n = name.lowercase()
        fun has(re: Regex) = re.containsMatchIn(n)
        return when {
            has(Q4K) -> "4K"
            has(QFHD) -> "FHD"
            has(QHD) || n.contains("ᴴᴰ") -> "HD"
            has(QSD) -> "SD"
            else -> null
        }
    }

    private val Q4K = Regex("""\b(4k|uhd|2160p?)\b""")
    private val QFHD = Regex("""\b(fhd|1080[pi]?)\b""")
    private val QHD = Regex("""\b(hd|720p?)\b""")
    private val QSD = Regex("""\bsd\b""")

    /** The quality order, best first unless changed; a missing one goes back where it belongs. */
    fun qualities(s: LiveTvSettings): List<String> {
        val saved = s.backupQualityOrder.split(',').map { it.trim() }.filter { it in QUALITIES }.distinct()
        return saved + QUALITIES.filter { it !in saved }
    }

    fun withQualities(s: LiveTvSettings, order: List<String>): LiveTvSettings = s.copy(backupQualityOrder = order.joinToString(","))

    /**
     * Playlists and add-ons in the order shown: the saved order first, then playlists in the app's
     * order, then add-ons (new ones go to the bottom). [playlists]: ids in the app's order;
     * [addons]: add-on names.
     */
    fun sources(s: LiveTvSettings, playlists: List<String>, addons: List<String>): List<String> {
        val known = playlists.toSet() + addons.map { addonKey(it) }
        val saved = s.backupSourceOrder.split('\n').filter { it.isNotBlank() && it in known }.distinct()
        return saved + playlists.filter { it !in saved } + addons.map { addonKey(it) }.filter { it !in saved }
    }

    fun withSources(s: LiveTvSettings, order: List<String>): LiveTvSettings = s.copy(backupSourceOrder = order.joinToString("\n"))

    /** A game uses its existing channel order until the viewer chooses a source order. */
    fun gameSources(s: LiveTvSettings, playlists: List<String>, addons: List<String>): List<String> =
        if (groupBy(s) == SOURCE && s.backupSourceOrder.isNotBlank()) sources(s, playlists, addons) else emptyList()

    fun withGameSources(s: LiveTvSettings, order: List<String>): LiveTvSettings =
        withSources(s.copy(backupGroupBy = SOURCE), order)

    fun reset(s: LiveTvSettings): LiveTvSettings = s.copy(backupSourceOrder = "", backupQualityOrder = "", backupGroupOrder = "")

    fun groups(s: LiveTvSettings): List<PreferredGroup> = s.backupGroupOrder.lineSequence().mapNotNull { line ->
        val tab = line.indexOf('\t')
        if (tab <= 0) return@mapNotNull null
        val name = line.substring(tab + 1).trim()
        if (name.isEmpty()) null else PreferredGroup(line.substring(0, tab), name)
    }.distinctBy { groupKey(it.sourceId, it.name) }.toList()

    fun withGroups(s: LiveTvSettings, groups: List<PreferredGroup>): LiveTvSettings = s.copy(
        backupGroupOrder = groups.distinctBy { groupKey(it.sourceId, it.name) }
            .joinToString("\n") { it.sourceId + "\t" + it.name.trim().replace(SPACES, " ") }
    )

    fun groupKey(sourceId: String, name: String): String = sourceId + "\t" + normalizedGroup(name)

    fun groupNames(channels: List<LiveChannel>, sourceId: String): List<String> = channels.asSequence()
        .filter { it.sourceId == sourceId && it.group.isNotBlank() }
        .map { it.group.trim() }
        .distinctBy(::normalizedGroup)
        .sortedBy(::normalizedGroup)
        .toList()

    private val SPACES = Regex("\\s+")
    private fun normalizedGroup(name: String): String = name.trim().lowercase().replace(SPACES, " ")

    /** The customized rules only. A tie keeps the app's existing match order. */
    fun ranking(s: LiveTvSettings): Ranking? {
        val sourceRanks = s.backupSourceOrder.lineSequence().filter { it.isNotBlank() }.distinct()
            .withIndex().associate { (index, source) -> source to index }
        val qualityRanks = if (s.backupQualityOrder.isBlank()) emptyMap() else
            qualities(s).withIndex().associate { (index, quality) -> quality to index }
        val groupRanks = groups(s).withIndex().associate { (index, group) -> groupKey(group.sourceId, group.name) to index }
        if (sourceRanks.isEmpty() && qualityRanks.isEmpty() && groupRanks.isEmpty()) return null
        return Ranking(groupBy(s) == QUALITY, sourceRanks, qualityRanks, groupRanks)
    }

    data class Ranking(
        val qualityFirst: Boolean,
        val sourceRanks: Map<String, Int>,
        val qualityRanks: Map<String, Int>,
        val groupRanks: Map<String, Int>,
    ) {
        fun groupRank(channel: LiveChannel): Int = groupRanks.rank(groupKey(channel.sourceId, channel.group))

        fun <T> sorted(items: List<T>, channel: (T) -> LiveChannel, quality: (T) -> String): List<T> {
            if (items.size < 2) return items
            val ranks = items.map { item ->
                val stream = channel(item)
                val sourceRank = sourceRanks.rank(sourceKey(stream))
                val qualityRank = if (qualityRanks.isEmpty()) 0 else qualityRanks.rank(quality(item))
                RankedItem(item, if (qualityFirst) qualityRank else sourceRank, if (qualityFirst) sourceRank else qualityRank, groupRank(stream))
            }
            return ranks.sortedWith(compareBy<RankedItem<T>> { it.first }.thenBy { it.second }.thenBy { it.group }).map { it.item }
        }

        private fun Map<String, Int>.rank(key: String): Int = if (isEmpty()) 0 else get(key) ?: Int.MAX_VALUE
    }

    private data class RankedItem<T>(val item: T, val first: Int, val second: Int, val group: Int)

    /**
     * [channels] under their headings. [playlistNames]: playlist id → name, in the app's order.
     * Within a heading the order already given is kept apart from the other choice (quality inside
     * a playlist, playlist inside a quality). [qualityTitle] names a quality heading.
     */
    fun organize(
        channels: List<LiveChannel>,
        s: LiveTvSettings,
        playlistNames: Map<String, String>,
        qualityTitle: (String) -> String,
    ): List<BackupSection> {
        if (channels.isEmpty()) return emptyList()
        val mode = groupBy(s)
        val ranking = ranking(s)
        if (mode == NONE) return listOf(BackupSection("all", "", false, ranking?.sorted(channels, { it }, ::quality) ?: channels))
        val qOrder = qualities(s)
        fun gRank(ch: LiveChannel) = ranking?.groupRank(ch) ?: 0
        fun qRank(ch: LiveChannel) = qOrder.indexOf(quality(ch)).let { if (it < 0) qOrder.size else it }
        val addonNames = channels.filter { isAddon(it) }.map { it.sourceName }.distinct()
        val sOrder = sources(s, playlistNames.keys.toList(), addonNames)
        fun sRank(ch: LiveChannel) = sOrder.indexOf(sourceKey(ch)).let { if (it < 0) sOrder.size else it }
        return if (mode == QUALITY) {
            channels.groupBy { quality(it) }.entries
                .sortedBy { qOrder.indexOf(it.key).let { i -> if (i < 0) qOrder.size else i } }
                .map { (q, list) -> BackupSection("q:$q", qualityTitle(q), false, list.sortedWith(compareBy<LiveChannel> { sRank(it) }.thenBy { gRank(it) })) }
        } else {
            channels.groupBy { sourceKey(it) }.entries
                .sortedBy { sOrder.indexOf(it.key).let { i -> if (i < 0) sOrder.size else i } }
                .map { (k, list) ->
                    val first = list.first()
                    val addon = isAddon(first)
                    val title = if (addon) first.sourceName else playlistNames[first.sourceId] ?: first.sourceName
                    BackupSection("s:$k", title, addon, list.sortedWith(compareBy<LiveChannel> { qRank(it) }.thenBy { gRank(it) }))
                }
        }
    }

    /** "4K · UHD", "FHD · 1080p"…; [unknown] for a channel with no quality in its name. */
    fun qualityHeading(q: String, unknown: String): String = when (q) {
        "4K" -> "4K · UHD"
        "FHD" -> "FHD · 1080p"
        "HD" -> "HD · 720p"
        "SD" -> "SD"
        else -> unknown
    }
}
