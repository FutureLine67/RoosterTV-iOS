package com.nuvio.app.features.search

import com.nuvio.app.features.servers.FakeServerProvider
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.installFakeServer
import com.nuvio.app.features.servers.removeFakeServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchSourceAvailabilityTest {
    @Test
    fun refreshedSourceKeepsUnavailableTitlesVisible() = runBlocking {
        val provider = FakeServerProvider(movieCount = 3)
        val connection = installFakeServer(provider)
        try {
            SearchRepository.reset()
            SearchRepository.search("item", emptyList())
            withTimeout(10_000) { SearchRepository.uiState.first { !it.isLoading && it.sections.isNotEmpty() } }
            SearchRepository.refreshDiscover(emptyList())
            withTimeout(10_000) { SearchRepository.discoverUiState.first { !it.isLoading && it.items.isNotEmpty() } }

            val searchSections = SearchRepository.uiState.value.sections
            val discoverItems = SearchRepository.discoverUiState.value.items
            provider.unavailableItems += listOf("0", "1", "2", "7")
            ServerRepository.refreshLibraries(connection.id)
            SearchRepository.search("item", emptyList())
            withTimeout(10_000) { SearchRepository.uiState.first { !it.isLoading } }
            SearchRepository.refreshDiscover(emptyList())
            withTimeout(10_000) { SearchRepository.discoverUiState.first { !it.isLoading } }
            assertEquals(searchSections.map { it.items }, SearchRepository.uiState.value.sections.map { it.items })
            assertEquals(discoverItems, SearchRepository.discoverUiState.value.items)
        } finally {
            SearchRepository.reset()
            removeFakeServer(connection.id)
        }
    }

    @Test
    fun sourceChangesInvalidateBothSearchAndDiscover() = runBlocking {
        val provider = FakeServerProvider(movieCount = 3)
        val connection = installFakeServer(provider)
        try {
            SearchRepository.reset()
            SearchRepository.search("item", emptyList())
            withTimeout(10_000) { SearchRepository.uiState.first { !it.isLoading && it.sections.isNotEmpty() } }
            SearchRepository.refreshDiscover(emptyList())
            withTimeout(10_000) { SearchRepository.discoverUiState.first { !it.isLoading && it.items.isNotEmpty() } }

            // Keep the connection and catalog IDs unchanged; only authorization changes.
            ServerRepository.setEnabled(connection.id, false)
            SearchRepository.search("item", emptyList())
            SearchRepository.refreshDiscover(emptyList())
            assertTrue(SearchRepository.uiState.value.sections.isEmpty())
            assertTrue(SearchRepository.discoverUiState.value.items.isEmpty())
            assertEquals(SearchEmptyStateReason.NoActiveAddons, SearchRepository.uiState.value.emptyStateReason)
            assertEquals(DiscoverEmptyStateReason.NoActiveAddons, SearchRepository.discoverUiState.value.emptyStateReason)

            ServerRepository.setEnabled(connection.id, true)
            SearchRepository.search("item", emptyList())
            withTimeout(10_000) { SearchRepository.uiState.first { !it.isLoading && it.sections.isNotEmpty() } }
            SearchRepository.refreshDiscover(emptyList())
            withTimeout(10_000) { SearchRepository.discoverUiState.first { !it.isLoading && it.items.isNotEmpty() } }

            ServerRepository.remove(connection.id)
            SearchRepository.refreshDiscover(emptyList())
            assertTrue(SearchRepository.uiState.value.sections.isEmpty())
            assertTrue(SearchRepository.discoverUiState.value.items.isEmpty())
            assertTrue(SearchRepository.discoverUiState.value.catalogOptions.isEmpty())
        } finally {
            SearchRepository.reset()
            removeFakeServer(connection.id)
        }
    }
}
