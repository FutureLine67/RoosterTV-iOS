package com.nuvio.app.features.livetv

import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.livetv.ondemand.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OnDemandArtworkPolicyTest {
    private fun item(year: Int? = 2024) = VodItem("provider", VodKind.MOVIE, "one", "Example Movie", null, "films", "mp4", "123", year, null, 0L)
    private fun meta(id: String, title: String = "Example Movie", year: String? = "2024", type: String = "movie", poster: String = "https://images.example.invalid/$id.jpg") =
        MetaPreview(id, type, title, poster = poster, releaseInfo = year)

    @Test fun explicitKnownIdentityCanSelectTranslatedArtworkWithoutChangingPlaybackIdentity() {
        val identity = OnDemandArtworkIdentity(VodMatch("", "Example Movie", "123", 1), "tt12345")
        val chosen = meta("tt12345", "Translated title")
        assertEquals(chosen, OnDemandArtworkPolicy.choose(item(), identity, listOf(meta("tt99999"), chosen)))
        assertEquals("123", OnDemandArtworkPolicy.overlay(item(), identity, chosen, 2).tmdbId)
    }

    @Test fun conflictingKnownIdsAreRejectedEvenWhenTheNameAndYearAreIdentical() {
        val identity = OnDemandArtworkIdentity(VodMatch("", "Example Movie", "123", 1), "tt12345")
        assertNull(OnDemandArtworkPolicy.choose(item(), identity, listOf(meta("tt99999"), meta("tmdb:999"))))
    }

    @Test fun remakesUseTheKnownYearRatherThanTheFirstCatalogResult() {
        val original = meta("original", year = "1984")
        val remake = meta("remake", year = "2024")
        assertEquals(remake, OnDemandArtworkPolicy.choose(item(), OnDemandArtworkIdentity(null), listOf(original, remake)))
    }

    @Test fun ambiguousSameNamedTitlesWithoutYearEvidenceDoNotPickArbitrarily() {
        assertNull(OnDemandArtworkPolicy.choose(item(null), OnDemandArtworkIdentity(null), listOf(meta("first", year = null), meta("second", year = null))))
    }

    @Test fun aKnownYearNeedsYearEvidenceUnlessAnAuthoritativeIdMatches() {
        assertNull(OnDemandArtworkPolicy.choose(item(), OnDemandArtworkIdentity(null), listOf(meta("unknown-year",year=null))))
        assertEquals("tmdb:123",OnDemandArtworkPolicy.choose(item(),OnDemandArtworkIdentity(null),listOf(meta("tmdb:123",year=null)))?.id)
    }

    @Test fun wrongKindUnsafeArtworkAndExplicitWrongTmdbDoNotBecomePosters() {
        assertNull(OnDemandArtworkPolicy.choose(item(), OnDemandArtworkIdentity(null), listOf(
            meta("series", type = "series"), meta("file", poster = "file:///private/image"), meta("tmdb:999"))))
    }

    @Test fun missingOrFutureSourceValuesKeepTheExistingTmdbDefault() {
        assertEquals(OnDemandArtworkSource.TMDB, OnDemandArtworkSource.of(null))
        assertEquals(OnDemandArtworkSource.TMDB, OnDemandArtworkSource.of("future"))
        assertEquals(OnDemandArtworkSource.ADDONS, OnDemandArtworkSource.of("ADDONS"))
        assertEquals(OnDemandArtworkSource.PROVIDER, OnDemandArtworkSource.of("PROVIDER"))
    }
}
