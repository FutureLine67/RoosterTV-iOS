package com.nuvio.app.features.livetv.multiview

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.livetv_mv_expand_pane
import nuvio.composeapp.generated.resources.livetv_mv_show_all_panes
import org.jetbrains.compose.resources.stringResource

/** A temporary display choice follows an owner through compaction; it never changes the layout/audio. */
internal class MultiviewZoomState {
    private var owner by mutableStateOf<Int?>(null)

    fun pane(selection: MultiviewSelection): Int? = (0 until selection.layout.paneCount)
        .firstOrNull { selection.layout.paneCount > 1 && selection.paneIds[it] == owner && selection.channels[it] != null }

    fun toggle(selection: MultiviewSelection, pane: Int) {
        if (selection.layout.paneCount <= 1 || pane !in 0 until selection.layout.paneCount || selection.channels[pane] == null) return
        owner = selection.paneIds[pane].takeUnless { it == owner }
    }

    fun collapse() { owner = null }
    fun retain(selection: MultiviewSelection) { if (pane(selection) == null) collapse() }
}

@Composable
internal fun MultiviewZoomBackHandler(zoom: MultiviewZoomState, selection: MultiviewSelection, enabled: Boolean = true) {
    val pane = zoom.pane(selection)
    LaunchedEffect(selection) { zoom.retain(selection) }
    PlatformBackHandler(enabled = enabled && pane != null, onBack = zoom::collapse)
}

/** Every slot remains composed/measured, including off-screen slots, so native readers stay owned.
 * Only placement changes; the expanded slot is painted above the others inside a clipped viewport. */
@Composable
internal fun MultiviewVideoGrid(
    selection: MultiviewSelection,
    zoomedPane: Int?,
    expandedLandscape: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (pane: Int, modifier: Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val bounds = selection.layout.paneBounds(tall = maxHeight > maxWidth, expandedLandscape = expandedLandscape)
        val visibleZoom = zoomedPane?.takeIf { it in 0 until selection.layout.paneCount && selection.channels[it] != null }
        for (pane in 0 until selection.layout.paneCount) {
            val slot = bounds.first { it.pane == pane }
            val expanded = visibleZoom == pane
            val hidden = visibleZoom != null && !expanded
            val width = if (expanded) maxWidth else maxWidth * (slot.right - slot.left)
            val height = if (expanded) maxHeight else maxHeight * (slot.bottom - slot.top)
            val left = when { expanded -> 0.dp; hidden -> -maxWidth * 2; else -> maxWidth * slot.left }
            val top = if (expanded) 0.dp else maxHeight * slot.top
            key(selection.paneIds[pane]) {
                content(pane, Modifier.offset(left, top).width(width).height(height).zIndex(if (expanded) 1f else 0f)
                    .then(if (hidden) Modifier.clearAndSetSemantics {} else Modifier))
            }
        }
    }
}

@Composable
internal fun MultiviewExpandButton(expanded: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(if (expanded) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
            contentDescription = stringResource(if (expanded) Res.string.livetv_mv_show_all_panes else Res.string.livetv_mv_expand_pane),
            tint = MaterialTheme.nuvio.colors.textSecondary, modifier = Modifier.size(18.dp))
    }
}
