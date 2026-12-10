package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class SideInsetsTest {
    @Test
    fun noVerticalBarKeepsBothHorizontalSafeDrawingInsets() {
        assertEquals(
            LiveTvSideInsetPolicy(includeStart = true, includeEnd = true),
            liveTvSideInsetPolicy(PaddingValues(), LayoutDirection.Ltr),
        )
    }

    @Test
    fun verticalBarOnStartDoesNotDoubleInsetThatSide() {
        assertEquals(
            LiveTvSideInsetPolicy(includeStart = false, includeEnd = true),
            liveTvSideInsetPolicy(PaddingValues(start = 24.dp), LayoutDirection.Ltr),
        )
    }

    @Test
    fun verticalBarOnEndDoesNotDoubleInsetThatSide() {
        assertEquals(
            LiveTvSideInsetPolicy(includeStart = true, includeEnd = false),
            liveTvSideInsetPolicy(PaddingValues(end = 24.dp), LayoutDirection.Ltr),
        )
    }

    @Test
    fun policyUsesLogicalSidesForRightToLeftLayouts() {
        assertEquals(
            LiveTvSideInsetPolicy(includeStart = false, includeEnd = true),
            liveTvSideInsetPolicy(PaddingValues(start = 24.dp), LayoutDirection.Rtl),
        )
        assertEquals(
            LiveTvSideInsetPolicy(includeStart = true, includeEnd = false),
            liveTvSideInsetPolicy(PaddingValues(end = 24.dp), LayoutDirection.Rtl),
        )
    }
}
