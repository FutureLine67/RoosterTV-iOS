package com.nuvio.app.features.livetv.home

import com.nuvio.app.features.livetv.ondemand.VodItem
import com.nuvio.app.features.livetv.ondemand.VodKind
import kotlin.test.Test
import kotlin.test.assertEquals

class HomeOnDemandRemovalTest {
    @Test
    fun removedTitlesLeaveOtherHomeRowsButContinueWatchingKeepsItsOwnList() {
        val item = VodItem(
            playlistId = "playlist",
            kind = VodKind.MOVIE,
            id = "movie",
            name = "A movie",
            icon = null,
            categoryId = "recent",
            ext = null,
            tmdbId = null,
            year = null,
            rating = null,
            addedSec = 1,
        )
        val removed = setOf(item.uid)
        val recent = HomeLiveRow("recent", HomeLiveRow.KIND_VOD, HomeLiveRow.VOD_RECENT_MOVIES)
        val continuing = recent.copy(source = HomeLiveRow.VOD_CONTINUE)

        assertEquals(emptyList(), HomeLiveRowsData.withoutRemovedFromHome(recent, removed, listOf(item)))
        assertEquals(listOf(item), HomeLiveRowsData.withoutRemovedFromHome(continuing, removed, listOf(item)))
    }
}
