package com.nuvio.app.features.details

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.servers.FakeServerProvider
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.installFakeServer
import com.nuvio.app.features.servers.removeFakeServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.withTimeout
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.servers.ServerCatalog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RestrictedMetaDetailsTest {
    @AfterTest
    fun clean() {
        MetaDetailsRepository.clear()
        removeFakeServer()
    }

    @Test
    fun noSourceDoesNotProduceMetadata() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        removeFakeServer()
        assertNull(MetaDetailsRepository.fetch("movie", "tmdb:999999999"))
        assertNull(MetaDetailsRepository.peek("movie", "tmdb:999999999"))
    }

    @Test
    fun cachedMovieIsRejectedAfterSourceRemoval() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        val connection = installFakeServer()
        val id = ServerItemRef(connection.id, "0").encode()
        assertNotNull(MetaDetailsRepository.fetch("movie", id))
        ServerRepository.remove(connection.id)
        assertNull(MetaDetailsRepository.fetch("movie", id))
    }

    @Test
    fun cachedSeriesIsRejectedAfterItsLastEpisodeBecomesUnavailable() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        val provider = FakeServerProvider()
        val connection = installFakeServer(provider)
        val id = ServerItemRef(connection.id, FakeServerProvider.SHOW_ID).encode()
        assertEquals(1, assertNotNull(MetaDetailsRepository.fetch("series", id)).videos.size)
        provider.unavailableItems += "901"
        assertNull(MetaDetailsRepository.fetch("series", id))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun loadedDetailsAreHiddenAsSoonAsTheSourceIsDisabled() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val connection = installFakeServer()
            val id = ServerItemRef(connection.id, "0").encode()
            MetaDetailsRepository.load("movie", id, force = true)
            val loaded = withTimeout(10_000) { MetaDetailsRepository.uiState.first { !it.isLoading } }
            assertNotNull(loaded.meta, "Source-backed details must load before removal: ${loaded.errorMessage}")
            assertNotNull(MetaDetailsRepository.peek("movie", id))
            ServerRepository.setEnabled(connection.id, false)
            assertNull(MetaDetailsRepository.peek("movie", id))
            assertNull(MetaDetailsRepository.fetch("movie", id))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun savedPreviewsRequireCurrentPlaybackAvailability() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        val provider = FakeServerProvider()
        val connection = installFakeServer(provider)
        val id = ServerItemRef(connection.id, "0").encode()
        val saved = listOf(MetaPreview(id, "movie", "Saved movie"))
        assertEquals(listOf(id), ServerCatalog.playablePreviews(saved).map { it.id })
        provider.unavailableItems += "0"
        assertTrue(ServerCatalog.playablePreviews(saved).isEmpty())
    }

    @Test
    fun configuredMovieRetainsRequestedIdentity() {
        val source = MetaDetails("srv1:source:movie", "movie", "Available movie", description = "Provider metadata")
        val result = assertNotNull(mergeRestrictedDetails("movie", "tmdb:42", listOf(source)))
        assertEquals("tmdb:42", result.id)
        assertEquals(source.description, result.description)
    }

    @Test
    fun seriesMergesOnlyAvailableEpisodesAndTheirSeasons() {
        val first = MetaDetails("a", "series", "Available series", videos = listOf(
            MetaVideo("a:1:1", "Available", season = 1, episode = 1),
            MetaVideo("a:2:1", "Unavailable", season = 2, episode = 1, available = false)),
            seasonPosters = mapOf(1 to "one", 2 to "two"), hasScheduledVideos = true)
        val second = MetaDetails("b", "series", "Available series", videos = listOf(
            MetaVideo("b:1:1", "Duplicate", season = 1, episode = 1),
            MetaVideo("download:1:2", "Downloaded", season = 1, episode = 2)))
        val result = assertNotNull(mergeRestrictedDetails("series", "tmdb:84", listOf(first, second)))
        assertEquals(listOf("a:1:1", "download:1:2"), result.videos.map { it.id })
        assertEquals(setOf(1), result.seasonPosters.keys)
        assertTrue(!result.hasScheduledVideos)
    }

    @Test
    fun emptyOrUnavailableSourcesCannotCreateASeries() {
        assertNull(mergeRestrictedDetails("series", "tmdb:84", emptyList()))
        assertNull(mergeRestrictedDetails("series", "tmdb:84", listOf(MetaDetails("a", "series", "Empty"))))
        assertNull(mergeRestrictedDetails("series", "tmdb:84", listOf(MetaDetails("a", "movie", "Wrong kind"))))
    }
}
