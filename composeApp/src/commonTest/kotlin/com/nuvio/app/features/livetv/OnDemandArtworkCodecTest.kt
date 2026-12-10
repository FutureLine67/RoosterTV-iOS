package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.ondemand.*
import kotlin.test.*

class OnDemandArtworkCodecTest {
    private val key = "a".repeat(64)

    @Test fun artworkAndAuthoritativeIdentityRoundTripWithoutAnAddonId() {
        val value = OnDemandArtworkSaved(1_000, VodMatch("https://example.invalid/poster.jpg", "Film", "42", 1_000))
        assertEquals(value, OnDemandArtworkCodec.decode(key, OnDemandArtworkCodec.encode(key, value)))
    }

    @Test fun definitiveMissRoundTripsAsAMissRatherThanAFabricatedIdentity() {
        val value = OnDemandArtworkSaved(1_000, null)
        assertEquals(value, OnDemandArtworkCodec.decode(key, OnDemandArtworkCodec.encode(key, value)))
    }

    @Test fun copiedWrongSourceUnsafeImageAndCorruptCacheAreIgnored() {
        val value = OnDemandArtworkSaved(1_000, VodMatch("file:///private/image", "Film", "42", 1_000))
        assertNull(OnDemandArtworkCodec.decode(key, OnDemandArtworkCodec.encode(key, value)))
        assertNull(OnDemandArtworkCodec.decode("b".repeat(64), OnDemandArtworkCodec.encode(key, OnDemandArtworkSaved(1_000, null))))
        assertNull(OnDemandArtworkCodec.decode(key, "not json"))
    }

    @Test fun oversizePayloadIsRejectedBeforeParsing() {
        assertNull(OnDemandArtworkCodec.decode(key, " ".repeat(OnDemandArtworkCodec.MAX_TEXT + 1)))
    }
}
