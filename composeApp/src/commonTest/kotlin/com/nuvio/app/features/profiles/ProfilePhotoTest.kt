package com.nuvio.app.features.profiles

import kotlin.test.*

class ProfilePhotoTest {
    @Test fun rejectsSpoofedTypesAndOversizedImages() {
        assertNull(profilePhotoType(ByteArray(0)))
        assertNull(profilePhotoType("<svg xmlns='https://test'/>".encodeToByteArray()))
        assertNull(profilePhotoType("RIFFxxxxWAVE".encodeToByteArray()))
        assertNull(profilePhotoType("GIF89a".encodeToByteArray() + ByteArray(MAX_PHOTO_BYTES)))
        assertEquals("gif", profilePhotoType("GIF89axxxxxx".encodeToByteArray()))
        assertEquals("webp", profilePhotoType("RIFFxxxxWEBP".encodeToByteArray()))
        assertEquals("jpeg", profilePhotoType(byteArrayOf(-1, -40, -1) + ByteArray(9)))
        assertEquals("png", profilePhotoType(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + ByteArray(4)))
    }
}
