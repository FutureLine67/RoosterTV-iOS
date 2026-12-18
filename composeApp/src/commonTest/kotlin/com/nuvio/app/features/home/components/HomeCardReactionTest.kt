package com.nuvio.app.features.home.components

import com.nuvio.app.core.ui.RoosterReaction
import kotlin.test.Test
import kotlin.test.assertEquals

class HomeCardReactionTest {
    @Test
    fun setupActionIsNotAnError() {
        assertEquals(RoosterReaction.Missing, homeCardReaction(false, true, RoosterReaction.Missing))
    }

    @Test
    fun refreshableEmptyLibraryDiffersFromNoFilterMatches() {
        assertEquals(RoosterReaction.EmptyLibrary, homeCardReaction(false, true, emptyCloudLibraryReaction(false)))
        assertEquals(RoosterReaction.Missing, homeCardReaction(false, false, emptyCloudLibraryReaction(true)))
    }

    @Test
    fun defaultLibraryAndRetryStatesAreUnchanged() {
        assertEquals(RoosterReaction.Unexpected, homeCardReaction(false, true, null))
        assertEquals(RoosterReaction.Missing, homeCardReaction(false, false, null))
        assertEquals(RoosterReaction.EmptyLibrary, homeCardReaction(true, true, null))
    }
}
