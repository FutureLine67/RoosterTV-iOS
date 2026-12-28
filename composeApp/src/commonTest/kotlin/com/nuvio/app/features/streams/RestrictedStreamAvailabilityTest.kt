package com.nuvio.app.features.streams

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.servers.installFakeServer
import com.nuvio.app.features.servers.removeFakeServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RestrictedStreamAvailabilityTest {
    @AfterTest
    fun clean() = runBlocking {
        StreamSearchSessions.clear()
        removeFakeServer()
    }

    @Test
    fun completedRestrictedSearchRechecksRemovedInventory() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        StreamSearchSessions.clear()
        var available = true
        var loads = 0
        val target = targets {
            loads++
            if (available) listOf(stream()) else emptyList()
        }
        assertEquals(1, StreamSearchSessions.search(1, target, false).toList().streams().size)
        available = false
        assertTrue(StreamSearchSessions.search(1, target, false).toList().streams().isEmpty())
        assertEquals(2, loads)
    }

    @Test
    fun sourceChangeDoesNotJoinThePreviousInflightSearch() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        StreamSearchSessions.clear()
        val connection = installFakeServer()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var loads = 0
        val target = targets {
            loads++
            val enabled = ServerRepository.connection(connection.id)?.enabled == true
            if (enabled) {
                started.complete(Unit)
                finish.await()
                listOf(stream())
            } else emptyList()
        }
        val previous = async { StreamSearchSessions.search(1, target, false).toList() }
        try {
            withTimeout(10_000) { started.await() }
            ServerRepository.setEnabled(connection.id, false)
            val current = withTimeout(10_000) { StreamSearchSessions.search(1, target, false).toList() }
            assertTrue(current.streams().isEmpty())
            assertEquals(2, loads)
            assertTrue(withTimeout(10_000) { previous.await() }.streams().isEmpty())
        } finally {
            finish.complete(Unit)
            previous.cancel()
        }
    }

    @Test
    fun fullEditionKeepsItsExistingCompletedSearchReuse() = runBlocking {
        if (AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        StreamSearchSessions.clear()
        var loads = 0
        val target = targets { loads++; listOf(stream()) }
        val first = StreamSearchSessions.search(1, target, false).toList()
        val second = StreamSearchSessions.search(1, target, false).toList()
        assertEquals(first, second)
        assertEquals(1, loads)
    }

    private fun targets(load: suspend () -> List<StreamItem>) = StreamSearchTargets(
        type = "movie",
        videoId = "restricted-cache-fixture",
        season = null,
        episode = null,
        streamAddons = emptyList(),
        serverSources = listOf(ServerStreamSource("server:fixture", "Fixture", false) { load() }),
        pluginProviderGroups = emptyList(),
        debridConfiguration = "",
    )

    private fun stream() = StreamItem(
        name = "Fixture",
        url = "https://example.invalid/fixture.mp4",
        addonId = "server:fixture",
        addonName = "Fixture",
    )

    private fun List<StreamLoadCompletion>.streams(): List<StreamItem> =
        filterIsInstance<StreamLoadCompletion.Addon>().flatMap { it.group.streams }
}
