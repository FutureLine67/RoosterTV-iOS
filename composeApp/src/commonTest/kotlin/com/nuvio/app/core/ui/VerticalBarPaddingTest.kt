package com.nuvio.app.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.livetv.ui.LiveTvSideInsetPolicy
import com.nuvio.app.features.livetv.ui.liveTvSideInsetPolicy
import kotlin.test.Test
import kotlin.test.assertEquals

class VerticalBarPaddingTest {
    @Test
    fun parentPaddedRouteKeepsTheRawInsetForSideInsetPolicy() {
        val verticalBar = PaddingValues(end = 24.dp)
        val route = verticalBarPaddingForRoute(verticalBar, drawsUnderVerticalBar = false)

        assertEquals(0.dp, route.routeLocalPadding.calculateEndPadding(LayoutDirection.Ltr))
        assertEquals(24.dp, route.parentPadding.calculateEndPadding(LayoutDirection.Ltr))
        assertEquals(24.dp, route.systemInsetPadding.calculateEndPadding(LayoutDirection.Ltr))
        assertEquals(
            LiveTvSideInsetPolicy(includeStart = true, includeEnd = false),
            liveTvSideInsetPolicy(route.systemInsetPadding, LayoutDirection.Ltr),
        )
    }

    @Test
    fun drawUnderRouteKeepsItsExistingRoutePadding() {
        val verticalBar = PaddingValues(start = 24.dp)
        val route = verticalBarPaddingForRoute(verticalBar, drawsUnderVerticalBar = true)

        assertEquals(24.dp, route.routeLocalPadding.calculateStartPadding(LayoutDirection.Ltr))
        assertEquals(0.dp, route.parentPadding.calculateStartPadding(LayoutDirection.Ltr))
        assertEquals(24.dp, route.systemInsetPadding.calculateStartPadding(LayoutDirection.Ltr))
    }
}
