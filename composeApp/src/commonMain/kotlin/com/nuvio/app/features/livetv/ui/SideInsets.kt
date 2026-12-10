package com.nuvio.app.features.livetv.ui

import com.nuvio.app.isIos
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.LocalSystemVerticalBarPadding

/**
 * Keeps a screen's content out from under side safe areas, without repeating the edge already
 * reserved by the iOS vertical bar.
 */
@Composable
internal fun Modifier.liveTvSideInsets(): Modifier {
    // iOS embeds Compose inside a SwiftUI navigation/tab container that already
    // applies the horizontal safe area. Reading safeDrawing again here can
    // inset Live TV and Sports a second time on Duo and foldable layouts.
    if (isIos) return this

    val policy = liveTvSideInsetPolicy(LocalSystemVerticalBarPadding.current, LocalLayoutDirection.current)
    val sides = when {
        policy.includeStart && policy.includeEnd -> WindowInsetsSides.Horizontal
        policy.includeStart -> WindowInsetsSides.Start
        policy.includeEnd -> WindowInsetsSides.End
        else -> return this
    }
    return windowInsetsPadding(WindowInsets.safeDrawing.only(sides))
}

internal data class LiveTvSideInsetPolicy(
    val includeStart: Boolean,
    val includeEnd: Boolean,
)

internal fun liveTvSideInsetPolicy(
    verticalBarPadding: PaddingValues,
    layoutDirection: LayoutDirection,
): LiveTvSideInsetPolicy = LiveTvSideInsetPolicy(
    includeStart = verticalBarPadding.calculateStartPadding(layoutDirection) <= 0.dp,
    includeEnd = verticalBarPadding.calculateEndPadding(layoutDirection) <= 0.dp,
)
