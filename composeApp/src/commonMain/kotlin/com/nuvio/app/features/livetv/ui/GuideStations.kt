package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.model.BackupOrder
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveStationIndex
import com.nuvio.app.features.livetv.model.LiveTvSettings

/**
 * "Group duplicate channels" (Settings › Live TV › Channel Display): the copies of one station
 * (ESPN HD, US: ESPN, ESPN backup… from your playlists) shown as one row, the feed Channel Order
 * prefers. The other feeds stay in the player's Backups. Only names that clearly are the same
 * station join: a call sign or region in brackets, a country, an East/West feed or a local
 * network affiliate's own id keep them apart. Built from the channels' own names, before display
 * renames, as the TV app does.
 */
internal class GuideStations private constructor(
    private val identities: LiveStationIndex,
    private val rankByFeed: Map<String, Int>,
) {
    val isEmpty: Boolean get() = identities.isEmpty

    /** Ranked original feeds only; visibility/lock eligibility is supplied by the current list. */
    fun alternatives(key: String, visible: List<LiveChannel>, eligible: Set<String>): List<LiveChannel> {
        val copies = identities.copiesFor(key).toHashSet()
        if (copies.size < 2) return emptyList()
        return visible.filter { it.key in copies && it.key in eligible }
            .sortedBy { rankByFeed[it.key] ?: Int.MAX_VALUE }.distinctBy { it.key }
    }

    /** [channels] with one row per station, at the place of the station's first row. */
    fun rows(channels: List<LiveChannel>, backupEligible: Set<String>): List<LiveChannel> {
        if (isEmpty || channels.size < 2) return channels
        val positions = HashMap<String, Int>()
        val rows = ArrayList<LiveChannel>(channels.size)
        for (channel in channels) {
            val station = if (channel.key in backupEligible) identities.stationFor(channel.key) else null
            val previous = station?.let { positions[it] }
            if (station != null && previous == null) positions[station] = rows.size
            if (previous == null) rows.add(channel)
            else if ((rankByFeed[channel.key] ?: Int.MAX_VALUE) < (rankByFeed[rows[previous].key] ?: Int.MAX_VALUE)) rows[previous] = channel
        }
        return if (rows.size == channels.size) channels else rows
    }

    companion object {
        fun build(
            channels: List<LiveChannel>,
            raw: List<LiveChannel>,
            settings: LiveTvSettings,
            playlistNames: Map<String, String>,
        ): GuideStations {
            val identities = LiveStationIndex.forChannels(raw)
            if (identities.isEmpty) return GuideStations(identities, emptyMap())
            // Use the same source and quality order as Backups for the visible representative.
            val ordered = BackupOrder.organize(
                channels.filter { identities.stationFor(it.key) != null }, settings, playlistNames,
            ) { it }
            val ranks = HashMap<String, Int>()
            for (section in ordered) for (feed in section.channels) if (feed.key !in ranks) ranks[feed.key] = ranks.size
            return GuideStations(identities, ranks)
        }
    }
}
