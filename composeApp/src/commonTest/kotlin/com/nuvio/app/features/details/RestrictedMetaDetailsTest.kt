package com.nuvio.app.features.details

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.servers.FakeServerProvider
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.installFakeServer
import com.nuvio.app.features.servers.removeFakeServer
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.withTimeout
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
    fun missingNativeSourceDoesNotProduceMetadata() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        removeFakeServer()
        assertNull(MetaDetailsRepository.fetch("movie", ServerItemRef("missing", "0").encode()))
        assertNull(MetaDetailsRepository.peek("movie", ServerItemRef("missing", "0").encode()))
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
        assertEquals(listOf("tmdb:84:1:1", "tmdb:84:1:2"), result.videos.map { it.id })
        assertEquals(setOf(1), result.seasonPosters.keys)
        assertTrue(!result.hasScheduledVideos)
    }

    @Test
    fun emptyOrUnavailableSourcesCannotCreateASeries() {
        assertNull(mergeRestrictedDetails("series", "tmdb:84", emptyList()))
        assertNull(mergeRestrictedDetails("series", "tmdb:84", listOf(MetaDetails("a", "series", "Empty"))))
        assertNull(mergeRestrictedDetails("series", "tmdb:84", listOf(MetaDetails("a", "movie", "Wrong kind"))))
    }

    @Test
    fun sharedEpisodeMetadataKeepsBothSourcesAndOnlyPlayableEpisodes() {
        val firstStream = StreamItem(addonName = "First", addonId = "first")
        val secondStream = StreamItem(addonName = "Second", addonId = "second")
        val first = MetaDetails("first:show", "series", "Provider title", videos = listOf(
            MetaVideo("first:1:1", "Provider episode", season = 1, episode = 1, streams = listOf(firstStream)),
        ))
        val second = first.copy(id = "second:show", videos = listOf(
            first.videos.single().copy(id = "second:1:1", streams = listOf(secondStream)),
        ))
        val catalog = MetaDetails("tmdb:42", "series", "Shared title", videos = listOf(
            MetaVideo("tmdb:42:1:1", "Shared episode", season = 1, episode = 1),
            MetaVideo("tmdb:42:1:2", "Unavailable episode", season = 1, episode = 2),
        ))
        val result = assertNotNull(mergeRestrictedDetails("series", "tmdb:42", listOf(first, second)))
            .withCatalogPresentation(catalog)
        assertEquals("Shared title", result.name)
        assertEquals("Shared episode", result.videos.single().title)
        assertEquals("tmdb:42:1:1", result.videos.single().id)
        assertEquals(listOf(firstStream, secondStream), result.videos.single().streams)
    }
}
