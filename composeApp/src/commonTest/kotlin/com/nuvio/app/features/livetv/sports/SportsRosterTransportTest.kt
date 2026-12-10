package com.nuvio.app.features.livetv.sports

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.errors.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlin.test.*

class SportsRosterTransportTest {
    @Test fun fixedPathsUseOneStreamingRequestAndRejectUnsafeTeamIdentifiersBeforeHttp() = runTest {
        var requests = 0
        val client = HttpClient(MockEngine(MockEngineConfig().apply {
            // The fake body and its 8s owner timeout must share runTest's clock.
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                requests++
                assertTrue(request.url.encodedPath.endsWith("/sportsdb/players/42.json"))
                respond("""{"players":[]}""", HttpStatusCode.OK)
            }
        })) { followRedirects = false }
        try {
            val transport = SportsRosterTransport(client)
            assertEquals("""{"players":[]}""", transport.get("42.json", 128))
            assertFailsWith<IllegalArgumentException> { transport.get("../private.json", 128) }
            assertEquals(1, requests)
        } finally { client.close() }
    }

    @Test fun declaredAndUndeclaredOversizedBodiesAreBothBounded() = runTest {
        for (declared in listOf(true, false)) {
            val client = HttpClient(MockEngine(MockEngineConfig().apply {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler {
                    respond(ByteReadChannel("x".repeat(256)), HttpStatusCode.OK,
                        if (declared) headersOf(HttpHeaders.ContentLength, "256") else headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }))
            try {
                val failure = assertFailsWith<IOException> { SportsRosterTransport(client).get("index.json", 64) }
                assertEquals("Response exceeds size limit", failure.message)
            }
            finally { client.close() }
        }
    }

    @Test fun redirectsAndServerErrorsDoNotBecomeRosterDataOrAnExtraRequest() = runTest {
        for (status in listOf(HttpStatusCode.Found, HttpStatusCode.Unauthorized, HttpStatusCode.ServiceUnavailable)) {
            var requests = 0
            val client = HttpClient(MockEngine(MockEngineConfig().apply {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { requests++; respond("not roster data", status, headersOf(HttpHeaders.Location, "https://other.invalid/")) }
            })) {
                followRedirects = false
                expectSuccess = false
            }
            try {
                assertFailsWith<IllegalStateException> { SportsRosterTransport(client).get("42.json", 128) }
                assertEquals(1, requests)
            } finally { client.close() }
        }
    }
}
