package com.nuvio.app.features.player

import com.nuvio.app.features.livetv.model.LiveSubtitleAppearance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class LiveSubtitleAppearanceTest {
    private val global = SubtitleStyleState(fontSizeSp = 30, bottomOffset = 30, bold = true)

    @Test
    fun defaultLiveAppearanceUsesTheExistingPlayerStyle() {
        assertSame(global, global.withLiveAppearance(null))
        assertSame(global, global.withLiveAppearance(LiveSubtitleAppearance()))
    }

    @Test
    fun liveAppearanceLayersSizeAndPositionOverTheCurrentPlayerStyle() {
        val live = LiveSubtitleAppearance(sizePercent = 70, verticalOffsetPercent = 15)

        assertEquals(global.copy(fontSizeSp = 21, liveVerticalOffsetPercent = 15), global.withLiveAppearance(live))
        assertEquals(30, global.fontSizeSp)
        assertEquals(0, global.liveVerticalOffsetPercent)
        assertEquals(14, global.copy(fontSizeSp = 20).withLiveAppearance(live).fontSizeSp)
    }

    @Test
    fun restoredValuesStayInsideTheSupportedCaptionRanges() {
        val small = global.withLiveAppearance(LiveSubtitleAppearance(sizePercent = -90, verticalOffsetPercent = -50))
        val large = global.withLiveAppearance(LiveSubtitleAppearance(sizePercent = 800, verticalOffsetPercent = 100))

        assertEquals(15, small.fontSizeSp)
        assertEquals(-10, small.liveVerticalOffsetPercent)
        assertEquals(45.coerceIn(subtitleFontSizeRangeSp), large.fontSizeSp)
        assertEquals(40, large.liveVerticalOffsetPercent)
    }
}
