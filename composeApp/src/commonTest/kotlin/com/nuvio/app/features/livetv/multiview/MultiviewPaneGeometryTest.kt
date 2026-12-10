package com.nuvio.app.features.livetv.multiview

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MultiviewPaneGeometryTest {
    @Test fun phoneDefaultsAndPaneCountSelectionRemainTheOriginalLayouts() {
        assertEquals(listOf(MultiviewLayout.DUAL, MultiviewLayout.TRIPLE, MultiviewLayout.QUAD), tabletMultiviewChoices(false))
        assertEquals(7, tabletMultiviewChoices(true).size)
        assertEquals(listOf(MultiviewLayout.SINGLE, MultiviewLayout.DUAL, MultiviewLayout.TRIPLE, MultiviewLayout.QUAD),
            (1..4).map { count -> MultiviewLayout.entries.first { it.paneCount == count } })
        assertEquals(listOf(MultiviewPaneBounds(0, 0f, 0f, .5f, 1f), MultiviewPaneBounds(1, .5f, 0f, 1f, 1f)),
            MultiviewLayout.DUAL.paneBounds(false, false))
    }

    @Test fun everyArrangementTilesTheVideoAreaWithoutOverlapMissingOrDuplicatePanes() {
        for (layout in MultiviewLayout.entries) for (tall in listOf(false, true)) for (expanded in listOf(false, true)) {
            val panes = layout.paneBounds(tall, expanded)
            assertEquals((0 until layout.paneCount).toList(), panes.map { it.pane })
            var area = 0f
            panes.forEach { pane ->
                assertTrue(pane.left >= 0f && pane.top >= 0f && pane.right <= 1f && pane.bottom <= 1f)
                assertTrue(pane.right > pane.left && pane.bottom > pane.top)
                area += (pane.right - pane.left) * (pane.bottom - pane.top)
            }
            assertTrue(abs(area - 1f) < .00001f)
            panes.forEachIndexed { index, a -> panes.drop(index + 1).forEach { b ->
                val overlap = max(0f, min(a.right, b.right) - max(a.left, b.left)) * max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
                assertEquals(0f, overlap)
            } }
        }
    }

    @Test fun largePaneChoicesFallBackOnRotationWithoutChangingTheSavedSessionChoice() {
        for (layout in listOf(MultiviewLayout.TRIPLE_WIDE_TOP, MultiviewLayout.TRIPLE_BIG_LEFT, MultiviewLayout.QUAD_WIDE_TOP)) {
            val chosen = MultiviewSelection(layout = layout)
            val expanded = chosen.layout.paneBounds(false, true)
            val main = expanded.first()
            val mainArea = (main.right - main.left) * (main.bottom - main.top)
            assertEquals(.6f, mainArea)
            assertEquals(MultiviewLayout.entries.first { it.paneCount == layout.paneCount }.paneBounds(true, false),
                chosen.layout.paneBounds(true, true))
            assertEquals(layout, chosen.layout)
        }
    }
}
