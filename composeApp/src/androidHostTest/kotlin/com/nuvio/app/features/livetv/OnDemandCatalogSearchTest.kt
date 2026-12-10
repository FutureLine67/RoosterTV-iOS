package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.livetv.ondemand.fetchScopedAddonCatalogText
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsSnapshot
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.OnDemandCatalogResults
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.onDemandCatalogSearch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerCatalog
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class OnDemandCatalogSearchTest {
    private val profile = MutableStateFlow(1)
    private fun addon(id: String) = ManagedAddon("https://$id.example.invalid/manifest.json", AddonManifest(id, id, "", "1",
        resources = emptyList(), types = listOf("movie"), catalogs = listOf(AddonCatalog("movie", "search", "Movies", listOf(AddonExtraProperty("search")))),
        transportUrl = "https://$id.example.invalid/manifest.json"))
    private val body = """{"metas":[""" + (1..50).joinToString(",") { """{"id":"tt$it","type":"movie","name":"Film $it"}""" } + "]}"

    @Before fun setup() {
        mockkObject(LiveTvPreferences, ProfileRepository, ServerCatalog, HomeCatalogSettingsRepository)
        mockkStatic(::fetchScopedAddonCatalogText)
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { LiveTvPreferences.activeProfile } returns profile
        every { ServerCatalog.searchTargets() } returns emptyList()
        every { HomeCatalogSettingsRepository.snapshot() } returns HomeCatalogSettingsSnapshot(
            heroEnabled = true, showCatalogType = true, hideUnreleasedContent = false, preferences = emptyMap(),
        )
    }

    @After fun cleanup() {
        unmockkStatic(::fetchScopedAddonCatalogText)
        unmockkObject(HomeCatalogSettingsRepository, ServerCatalog, ProfileRepository, LiveTvPreferences)
    }

    @Test fun sourceSearchKeepsConcurrencyAndResultRowsBoundedAndStable() = runBlocking {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        coEvery { fetchScopedAddonCatalogText(any()) } coAnswers {
            val count = active.incrementAndGet()
            maximum.updateAndGet { maxOf(it, count) }
            try { delay(30); body } finally { active.decrementAndGet() }
        }
        val states = withTimeout(3_000) { onDemandCatalogSearch("film", VodKind.MOVIE, (1..8).map { addon("source$it") }, 1, false).toList() }
        assertTrue(maximum.get() in 1..3)
        assertEquals(8, states.last().rows.size)
        assertTrue(states.last().rows.all { it.items.size == 24 })
        assertEquals((1..8).map { "source$it · Movies" }, states.last().rows.map { it.title })
        assertFalse(states.last().loading)
    }

    @Test fun leavingTheSearchCancelsItsRequestAndDoesNotPublishLateRows() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        coEvery { fetchScopedAddonCatalogText(any()) } coAnswers {
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        val observed = mutableListOf<OnDemandCatalogResults>()
        val search = async { onDemandCatalogSearch("film", VodKind.MOVIE, listOf(addon("source")), 1, false).toList(observed) }
        withTimeout(3_000) { started.await() }
        search.cancelAndJoin()
        withTimeout(3_000) { cancelled.await() }
        assertTrue(observed.all { it.rows.isEmpty() })
    }

    private fun mixedAddon(count: Int = 2): ManagedAddon = addon("mixed").let { source ->
        source.copy(manifest = source.manifest!!.copy(types = listOf("movie", "series"), catalogs = (1..count).map { index ->
            val type = if (index % 2 == 1) "movie" else "series"
            AddonCatalog(type, "search$index", "$type $index", listOf(AddonExtraProperty("search")))
        }))
    }

    @Test fun guideMixedSearchUsesOneProgressiveMovieAndSeriesPipelineInSourceOrder() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        coEvery { fetchScopedAddonCatalogText(any()) } coAnswers {
            val url = firstArg<String>()
            requests += url
            val type = if ("/catalog/series/" in url) "series" else "movie"
            if (type == "movie") delay(40)
            """{"metas":[{"id":"same-id","type":"$type","name":"$type result"}]}"""
        }
        val states = withTimeout(3_000) { onDemandCatalogSearch("film", null, listOf(mixedAddon()), 1, false).toList() }
        assertEquals(2, requests.size)
        assertEquals(setOf("movie", "series"), states.last().rows.flatMap { it.items }.map { it.type }.toSet())
        assertEquals(listOf("mixed · movie 1", "mixed · series 2"), states.last().rows.map { it.title })
        assertTrue(states.any { it.loading && it.rows.size == 1 })
        assertFalse(states.last().loading)
    }

    @Test fun movieAndSeriesRequestsShareTheSameConcurrencyAndOverallDeadline() = runBlocking {
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        coEvery { fetchScopedAddonCatalogText(any()) } coAnswers {
            started.incrementAndGet()
            val count = active.incrementAndGet()
            maximum.updateAndGet { maxOf(it, count) }
            try { awaitCancellation() } finally { active.decrementAndGet(); cancelled.incrementAndGet() }
        }
        // Three occupy the shared permits until their 8s timeout; the other three then have
        // only the remainder of the one real 10s page deadline, rather than another full cycle.
        val began = System.nanoTime()
        val states = withTimeout(12_500) { onDemandCatalogSearch("film", null, listOf(mixedAddon(6)), 1, false).toList() }
        val elapsedMs = (System.nanoTime() - began) / 1_000_000
        assertEquals(6, started.get())
        assertEquals(6, cancelled.get())
        assertEquals(0, active.get())
        assertEquals(3, maximum.get())
        assertTrue(elapsedMs in 8_000..12_499)
        assertFalse(states.last().loading)
        assertTrue(states.last().rows.isEmpty())
    }

    @Test fun aProfileChangeCannotPublishLateMixedKindRows() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { fetchScopedAddonCatalogText(any()) } coAnswers {
            started.complete(Unit)
            release.await()
            body
        }
        val observed = mutableListOf<OnDemandCatalogResults>()
        val search = async { onDemandCatalogSearch("film", null, listOf(mixedAddon()), 1, false).toList(observed) }
        withTimeout(3_000) { started.await() }
        profile.value = 2
        release.complete(Unit)
        search.join()
        assertTrue(observed.all { it.rows.isEmpty() })
    }
}
