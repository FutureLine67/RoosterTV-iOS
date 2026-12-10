package com.nuvio.app.features.livetv.multiview

import com.nuvio.app.features.livetv.model.LiveChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MultiviewZoomTest {
    private fun channel(id: Int) = LiveChannel("channel-$id", "provider", "Provider", "Channel $id", null, null, null,
        "provider:group", "Group", id, "https://example.invalid/$id.ts")
    private fun selection() = (0 until 4).fold(MultiviewSelection(layout = MultiviewLayout.QUAD)) { state, pane ->
        state.assign(pane, channel(pane))
    }.focus(1)

    @Test fun expandAndReturnNeverChangeTheSessionLayoutChannelsOrAudioOwner() {
        val selection = selection()
        val before = selection.copy()
        val zoom = MultiviewZoomState()
        zoom.toggle(selection, 2)
        assertEquals(2, zoom.pane(selection))
        assertEquals(before, selection)
        zoom.toggle(selection, 2)
        assertNull(zoom.pane(selection))
        assertEquals(before.focusedOwnerId, selection.focusedOwnerId)
    }

    @Test fun expandedOwnerFollowsCompactionAndRetiresWhenItsOwnerIsRemoved() {
        val selection = selection()
        val zoom = MultiviewZoomState()
        zoom.toggle(selection, 3)
        val compacted = selection.remove(0)
        zoom.retain(compacted)
        assertEquals(2, zoom.pane(compacted))
        zoom.retain(compacted.remove(2))
        assertNull(zoom.pane(compacted.remove(2)))
    }

    @Test fun hiddenEmptyAndSinglePaneLayoutsCannotLeaveAReturnModeBehind() {
        val selection = selection()
        val zoom = MultiviewZoomState()
        zoom.toggle(selection, 3)
        zoom.retain(selection.withLayout(MultiviewLayout.DUAL))
        assertNull(zoom.pane(selection))
        zoom.toggle(selection.assign(0, null), 0)
        assertNull(zoom.pane(selection))
        zoom.toggle(selection, 0)
        zoom.retain(selection.withLayout(MultiviewLayout.SINGLE))
        assertNull(zoom.pane(selection))
    }
}
