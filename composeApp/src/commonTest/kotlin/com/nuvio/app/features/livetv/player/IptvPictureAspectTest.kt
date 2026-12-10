package com.nuvio.app.features.livetv.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IptvPictureAspectTest {
    @Test fun onlyTheCurrentOwnedChannelOrCatchupRouteQualifies() {
        assertTrue(iptvPictureAspectQualified(true, 1, 1, "channel", "channel"))
        assertFalse(iptvPictureAspectQualified(false, 1, 1, "channel", "channel"), "A debrid route cannot qualify from old URL history")
        assertFalse(iptvPictureAspectQualified(true, 1, 2, "channel", "channel"))
        assertFalse(iptvPictureAspectQualified(true, 0, 0, "channel", "channel"))
        assertFalse(iptvPictureAspectQualified(true, 1, 1, null, null))
        assertFalse(iptvPictureAspectQualified(true, 1, 1, "recording", null))
        assertFalse(iptvPictureAspectQualified(true, 1, 1, "highlight", null))
        assertFalse(iptvPictureAspectQualified(true, 1, 1, "old-channel", "new-channel"))
    }

    @Test fun bogusHdFlagsAreCorrectedOnlyForQualifiedIptv() {
        assertEquals(2.4f, iptvDisplayAspect(1920, 800, .5f, true))
        assertEquals(1.2f, iptvDisplayAspect(1920, 800, .5f, false))
        assertEquals(16f / 9f, iptvDisplayAspect(1280, 720, 2f, true))
        assertEquals(16f / 9f, iptvDisplayAspect(3840, 2160, .75f, true))
    }

    @Test fun genuineSdHdvSquarePixelsAndRotationKeepTheirShapes() {
        assertEquals(4f / 3f, requireNotNull(iptvDisplayAspect(720, 576, 16f / 15f, true)), .00001f)
        assertEquals(16f / 9f, requireNotNull(iptvDisplayAspect(1440, 1080, 4f / 3f, true)), .00001f)
        assertEquals(16f / 9f, iptvDisplayAspect(1920, 1080, 1f, true))
        assertEquals(1f / 2.4f, iptvDisplayAspect(1920, 800, .5f, true, 90))
        assertEquals(1f / 1.2f, iptvDisplayAspect(1920, 800, .5f, false, 270))
    }

    @Test fun unknownSizesAndBrokenFlagsDoNotPublishInvalidGeometry() {
        assertNull(iptvDisplayAspect(0, 1080, 1f, true))
        assertNull(iptvDisplayAspect(1920, 0, 1f, true))
        assertEquals(2.4f, iptvDisplayAspect(1920, 800, Float.NaN, true))
        assertEquals(2.4f, iptvDisplayAspect(1920, 800, -1f, true))
    }
}
