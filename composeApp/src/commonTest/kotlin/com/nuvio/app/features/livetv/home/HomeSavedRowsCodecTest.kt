package com.nuvio.app.features.livetv.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeSavedRowsCodecTest {
    @Test fun savedKindsKeepTheirIdentityPositionAndNamesAcrossThePortableRowCodec() {
        val rows = listOf(HomeLiveRow.downloads().copy(id = "saved-downloads", title = "Offline", after = "continue"),
            HomeLiveRow.recordings().copy(id = "saved-recordings", title = "Saved TV", after = "livetv_saved-downloads"))
        val restored = HomeLiveRow.decode(HomeLiveRow.encode(rows))
        assertEquals(rows, restored)
        assertTrue(restored.all { it.isKnown && it.isSavedRow })
    }

    @Test fun editingAKnownRowDoesNotDropANewerDevicesUnknownKind() {
        val unknown = HomeLiveRow("future", "future-tv-kind", "future:source", title = "Other device row", after = "continue", shape = "future-shape")
        val known = HomeLiveRow.channels("favorites").copy(id = "known")
        val original = HomeLiveRow.encode(listOf(unknown, known))
        val edited = HomeLiveRow.decode(original).map { if (it.id == known.id) it.copy(title = "Edited") else it }
        val restored = HomeLiveRow.decode(HomeLiveRow.encode(edited))
        assertEquals(unknown, restored.first())
        assertFalse(restored.first().isKnown); assertFalse(restored.first().isSavedRow)
        assertEquals("Edited", restored.last().title)
    }
}
