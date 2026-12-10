package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.ondemand.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class OnDemandArtworkCacheTest {
    private val image = VodMatch("https://example.invalid/poster.jpg", "Film", "42", 1_000)
    private class Files : OnDemandArtworkFiles {
        val values = HashMap<String, OnDemandArtworkSaved>()
        var writes = 0
        override suspend fun read(key: String) = values[key]
        override suspend fun write(key: String, value: OnDemandArtworkSaved, current: () -> Boolean) {
            check(current()); values[key] = value; writes++
        }
    }

    @Test fun twoVisibleOwnersShareWorkAndTheLastWaiterClosesIt() = runTest {
        val files = Files()
        val cache = OnDemandArtworkCache(backgroundScope, files) { 1_000 }
        var starts = 0; var stops = 0
        val load: suspend () -> OnDemandArtworkLookup = { starts++; try { awaitCancellation() } finally { stops++ } }
        val first = async { cache.get("same", { true }, load) }
        val second = async { cache.get("same", { true }, load) }
        runCurrent(); assertEquals(1, starts)
        first.cancelAndJoin(); runCurrent(); assertEquals(0, stops)
        second.cancelAndJoin(); runCurrent(); assertEquals(1, stops); assertEquals(0, files.writes)
    }

    @Test fun profileSourceAndAddonFingerprintsDoNotShareAnswers() = runTest {
        val files = Files()
        val cache = OnDemandArtworkCache(backgroundScope, files) { 1_000 }
        var calls = 0
        for (key in listOf("profile1-source1-addon1", "profile2-source1-addon1", "profile1-source2-addon1", "profile1-source1-addon2")) {
            assertEquals(image, cache.get(key, { true }) { calls++; OnDemandArtworkLookup(image, true) })
        }
        assertEquals(4, calls); assertEquals(4, files.values.size)
        assertEquals(image, cache.get("profile1-source1-addon1", { true }) { error("Must use the exact cached identity") })
    }

    @Test fun incompleteOrFailedRequestsNeverBecomeCachedMisses() = runTest {
        val files = Files()
        val cache = OnDemandArtworkCache(backgroundScope, files) { 1_000 }
        assertNull(cache.get("key", { true }) { OnDemandArtworkLookup(null, false) })
        assertNull(cache.get("key", { true }) { error("Network unavailable") })
        assertEquals(0, files.writes)
        assertEquals(image, cache.get("key", { true }) { OnDemandArtworkLookup(image, true) })
    }

    @Test fun aCompleteMissIsShortLivedButAnOldPositiveCanBeUsedOffline() = runTest {
        val files = Files()
        var now = 1_000L
        val cache = OnDemandArtworkCache(backgroundScope, files) { now }
        assertNull(cache.get("miss", { true }) { OnDemandArtworkLookup(null, true) })
        assertNull(cache.get("miss", { true }) { error("A fresh definitive miss needs no network") })
        now += OnDemandArtworkCache.MISS_MS + 1
        assertEquals(image, cache.get("miss", { true }) { OnDemandArtworkLookup(image, true) })
        files.values["offline"] = OnDemandArtworkSaved(now - OnDemandArtworkCache.FOUND_MS - 1, image)
        assertEquals(image, cache.get("offline", { true }) { OnDemandArtworkLookup(null, false) })
    }

    @Test fun sourceRevocationRejectsALateAnswerAndDoesNotPublishIt() = runTest {
        val files = Files()
        val cache = OnDemandArtworkCache(backgroundScope, files) { 1_000 }
        val finish = CompletableDeferred<Unit>()
        var current = true
        val answer = async { cache.get("key", { current }) { finish.await(); OnDemandArtworkLookup(image, true) } }
        runCurrent(); current = false; finish.complete(Unit)
        assertNull(answer.await()); assertEquals(0, files.writes)
    }

    @Test fun excessVisibleRequestsAreBoundedWithoutStartingMoreWork() = runTest {
        val cache = OnDemandArtworkCache(backgroundScope, Files()) { 1_000 }
        var started = 0
        val owners = (1..OnDemandArtworkCache.MAX_FLIGHTS).map { i -> async { cache.get("key$i", { true }) {
            started++; awaitCancellation()
        } } }
        runCurrent(); assertEquals(OnDemandArtworkCache.MAX_FLIGHTS, started)
        assertNull(cache.get("extra", { true }) { error("An extra network owner must not start") })
        owners.forEach { it.cancelAndJoin() }
    }
}
