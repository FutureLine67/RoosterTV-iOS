package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.stalker.StalkerConfig
import com.nuvio.stalker.StalkerContentKind
import com.nuvio.stalker.StalkerStreamRef
import kotlin.test.*

class OnDemandArtworkFingerprintTest {
    private val visibility = OnDemandArtworkVisibility(true, OnDemandArtworkSource.ADDONS, "", false,
        emptySet(), emptySet(), emptySet(), emptySet())

    @Test fun sameVersionAndIdsCannotReuseArtworkAcrossChangedPortalMacOrStreamIdentity() {
        val first = PlaylistSource("same", "Provider", "", providerKind = "stalker",
            stalker = StalkerConfig("https://example.invalid/c/", "00:1A:79:00:00:01"))
        val second = first.copy(stalker = StalkerConfig("https://example.invalid/c/", "00:1A:79:00:00:02"))
        fun item(source: PlaylistSource) = VodItem("same", VodKind.MOVIE, "1", "Film", null, "group", "mp4", "42", 2024, null, 0,
            stalker = StalkerStreamRef(StalkerContentKind.VOD, "1", "private command", sourceIdentity = StalkerGateway.sourceIdentity(source)))
        assertEquals(first.toString(), second.toString(), "The diagnostic config representation intentionally hides identity")
        val a = OnDemandArtworkFingerprint.key(1, 1, first, item(first), emptyList(), visibility)
        val b = OnDemandArtworkFingerprint.key(1, 1, second, item(second), emptyList(), visibility)
        assertNotEquals(a, b)
        val changedCommand=item(first).copy(stalker=StalkerStreamRef(StalkerContentKind.VOD,"1","different private command",sourceIdentity=StalkerGateway.sourceIdentity(first)))
        assertNotEquals(a,OnDemandArtworkFingerprint.key(1,1,first,changedCommand,emptyList(),visibility))
        assertTrue(Regex("[0-9a-f]{64}").matches(a)); assertTrue(Regex("[0-9a-f]{64}").matches(b))
    }

    @Test fun profileVersionAndEndpointAreIndependentEvenWithTheSameProviderId() {
        val provider = PlaylistSource("provider", "Provider", "https://example.invalid/list")
        val item = VodItem("provider", VodKind.MOVIE, "one", "Film", null, "group", "mp4", "42", 2024, null, 0)
        val first = OnDemandArtworkFingerprint.key(1, 1, provider, item, emptyList(), visibility)
        assertNotEquals(first, OnDemandArtworkFingerprint.key(2, 1, provider, item, emptyList(), visibility))
        assertNotEquals(first, OnDemandArtworkFingerprint.key(1, 2, provider, item, emptyList(), visibility))
        assertNotEquals(first, OnDemandArtworkFingerprint.key(1, 1, provider.copy(url = "https://new.invalid/list"), item, emptyList(), visibility))
    }
}
