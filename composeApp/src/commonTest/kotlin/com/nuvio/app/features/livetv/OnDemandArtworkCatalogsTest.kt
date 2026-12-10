package com.nuvio.app.features.livetv

import com.nuvio.app.features.addons.*
import com.nuvio.app.features.livetv.ondemand.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class OnDemandArtworkCatalogsTest {
    private val item = VodItem("provider", VodKind.MOVIE, "1", "Film", null, "group", "mp4", "42", 2024, null, 0)
    private fun addon(count: Int = 1) = ManagedAddon("https://example.invalid/manifest.json", AddonManifest("source", "Source", "", "1",
        resources = emptyList(), types = listOf("movie"), catalogs = (1..count).map {
            AddonCatalog("movie", "$it", "Search", listOf(AddonExtraProperty("search")))
        }, transportUrl = "https://example.invalid/manifest.json"))
    private val json = """{"metas":[{"id":"tmdb:42","type":"movie","name":"Film","poster":"https://example.invalid/poster.jpg","releaseInfo":"2024"}]}"""

    @Test fun allTitlesShareTwoRequestsAndOneEightSecondDeadline() = runTest {
        var active = 0; var peak = 0; var closed = 0
        val loader = OnDemandArtworkCatalogs({ active++; peak = maxOf(peak, active)
            try { awaitCancellation() } finally { active--; closed++ }
        }, Semaphore(2))
        val answer = async { loader.find(item, OnDemandArtworkIdentity(null), listOf(addon(6)), 1_000) { true } }
        runCurrent(); assertEquals(2, active)
        advanceTimeBy(8_001); runCurrent()
        assertEquals(2, peak); assertEquals(2, closed); assertNull(answer.await().match); assertFalse(answer.await().complete)
    }

    @Test fun partialUsefulArtworkSurvivesAnotherCatalogTimeoutWithoutAFalseCompleteMiss() = runTest {
        var calls = 0
        val loader = OnDemandArtworkCatalogs({ if (++calls == 1) json else awaitCancellation() }, Semaphore(2))
        val answer = async { loader.find(item, OnDemandArtworkIdentity(null), listOf(addon(2)), 1_000) { true } }
        advanceTimeBy(8_001); runCurrent()
        val result = answer.await()
        assertEquals("42", result.match?.tmdbId); assertEquals("https://example.invalid/poster.jpg", result.match?.poster)
        assertFalse(result.complete)
    }

    @Test fun disabledAdultWrongKindAndUnsupportedRequiredCatalogsNeverOpenARequest() = runTest {
        var calls = 0
        val good = addon()
        val adult = good.copy(manifestUrl = "https://adult.invalid/manifest.json", manifest = good.manifest!!.copy(behaviorHints = AddonBehaviorHints(adult = true)))
        val wrong = good.copy(manifest = good.manifest!!.copy(catalogs = listOf(AddonCatalog("series", "one", "Wrong", listOf(AddonExtraProperty("search"))))))
        val required = good.copy(manifest = good.manifest!!.copy(catalogs = listOf(AddonCatalog("movie", "one", "Unavailable", listOf(AddonExtraProperty("search"), AddonExtraProperty("genre", true))))))
        val result = OnDemandArtworkCatalogs({ calls++; json }, Semaphore(2)).find(item, OnDemandArtworkIdentity(null),
            listOf(good.copy(enabled = false), adult, wrong, required, good), 1_000) { true }
        assertEquals(1, calls); assertNotNull(result.match); assertTrue(result.complete)
    }

    @Test fun aSourceRevokedWhileFetchingCannotPublishItsAnswer() = runTest {
        var current = true
        val loader = OnDemandArtworkCatalogs({ current = false; json }, Semaphore(2))
        assertFailsWith<CancellationException> { loader.find(item, OnDemandArtworkIdentity(null), listOf(addon()), 1_000) { current } }
    }

    @Test fun cappedCatalogWorkDoesNotRecordAnIncompleteSearchAsADefinitiveMiss() = runTest {
        var calls = 0
        val result = OnDemandArtworkCatalogs({ calls++; """{"metas":[]}""" }, Semaphore(2))
            .find(item, OnDemandArtworkIdentity(null), listOf(addon(30)), 1_000) { true }
        assertEquals(OnDemandArtworkCatalogs.MAX_CATALOGS, calls); assertNull(result.match); assertFalse(result.complete)
    }
}
