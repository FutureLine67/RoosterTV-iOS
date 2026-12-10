package com.nuvio.app.features.livetv.multiview

/** Fractions of the available video area; slot IDs never replace their stable native owners. */
internal data class MultiviewPaneBounds(val pane: Int, val left: Float, val top: Float, val right: Float, val bottom: Float)

internal fun tabletMultiviewChoices(expandedLandscape: Boolean): List<MultiviewLayout> =
    MultiviewLayout.entries.filter { it.paneCount > 1 && (expandedLandscape || it.ordinal <= MultiviewLayout.QUAD.ordinal) }

internal fun effectiveMultiviewLayout(layout: MultiviewLayout, expandedLandscape: Boolean, tall: Boolean): MultiviewLayout =
    if (expandedLandscape && !tall) layout else MultiviewLayout.entries.first { it.paneCount == layout.paneCount }

internal fun MultiviewLayout.paneBounds(tall: Boolean, expandedLandscape: Boolean): List<MultiviewPaneBounds> {
    val layout = effectiveMultiviewLayout(this, expandedLandscape, tall)
    return when (layout) {
        MultiviewLayout.DUAL_STACKED -> listOf(MultiviewPaneBounds(0, 0f, 0f, 1f, .5f), MultiviewPaneBounds(1, 0f, .5f, 1f, 1f))
        MultiviewLayout.TRIPLE_WIDE_TOP -> listOf(MultiviewPaneBounds(0, 0f, 0f, 1f, .6f),
            MultiviewPaneBounds(1, 0f, .6f, .5f, 1f), MultiviewPaneBounds(2, .5f, .6f, 1f, 1f))
        MultiviewLayout.TRIPLE_BIG_LEFT -> listOf(MultiviewPaneBounds(0, 0f, 0f, .6f, 1f),
            MultiviewPaneBounds(1, .6f, 0f, 1f, .5f), MultiviewPaneBounds(2, .6f, .5f, 1f, 1f))
        MultiviewLayout.QUAD_WIDE_TOP -> listOf(MultiviewPaneBounds(0, 0f, 0f, 1f, .6f),
            MultiviewPaneBounds(1, 0f, .6f, 1f / 3f, 1f), MultiviewPaneBounds(2, 1f / 3f, .6f, 2f / 3f, 1f),
            MultiviewPaneBounds(3, 2f / 3f, .6f, 1f, 1f))
        else -> {
            val rows = layout.rowsFor(tall)
            rows.flatMapIndexed { rowIndex, panes -> panes.mapIndexed { column, pane ->
                MultiviewPaneBounds(pane, column.toFloat() / panes.size, rowIndex.toFloat() / rows.size,
                    (column + 1f) / panes.size, (rowIndex + 1f) / rows.size)
            } }
        }
    }
}
