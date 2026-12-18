package com.nuvio.app.features.home

import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watchprogress.WatchProgressEntry

/** One snapshot per resolution pass, shared by the initial and deferred workers. */
internal class HomeNextUpHistory(
    progress: List<WatchProgressEntry>,
    watched: List<WatchedItem>,
    providerOwnsCompletedHistory: Boolean,
) {
    // Resume matching accepts series type aliases and trims IDs. Leave exact
    // type/episode matching to the playback resolver, as before.
    private val progressById = progress.groupBy { it.parentMetaId.trim() }
    private val watchedById = watched.groupBy { it.id.trim() }

    fun progressFor(id: String) = progressById[id.trim()].orEmpty()
    fun watchedFor(id: String) = watchedById[id.trim()].orEmpty()

    // Reconciliation can use the metadata provider's ID rather than the seed ID.
    val watchedKeys = if (providerOwnsCompletedHistory) emptySet() else watched.mapTo(HashSet()) {
        watchedItemKey(it.type, it.id, it.season, it.episode)
    }
    val completedVideoIds = if (providerOwnsCompletedHistory) emptySet() else progress.asSequence()
        .filter { it.isEffectivelyCompleted }
        .mapTo(HashSet()) { it.videoId }
}
