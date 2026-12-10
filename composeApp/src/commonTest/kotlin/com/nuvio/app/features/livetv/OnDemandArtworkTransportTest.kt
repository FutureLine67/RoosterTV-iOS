package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.ondemand.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.errors.IOException
import kotlinx.coroutines.test.*
import kotlin.test.*

class OnDemandArtworkTransportTest {
    @Test fun declaredAndUnknownLengthBodiesBothEnforceTheArtworkBudget() = runTest {
        for (declared in listOf(true,false)) {
            val client = HttpClient(MockEngine(MockEngineConfig().apply {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { respond(ByteReadChannel("x".repeat(ON_DEMAND_ARTWORK_RESPONSE_BYTES + 1)),HttpStatusCode.OK,
                    if(declared) headersOf(HttpHeaders.ContentLength,"${ON_DEMAND_ARTWORK_RESPONSE_BYTES + 1}") else headersOf(HttpHeaders.ContentType,"application/json")) }
            }))
            try { assertFailsWith<IOException> { OnDemandArtworkTransport(client).get("https://example.invalid/catalog") } }
            finally { client.close() }
        }
    }

    @Test fun unsupportedAddressesFailBeforeAnHttpRequestAndOneValidResponseIsReturned() = runTest {
        var calls=0
        val client=HttpClient(MockEngine(MockEngineConfig().apply {
            dispatcher=StandardTestDispatcher(testScheduler)
            addHandler { calls++;respond("{\"metas\":[]}",HttpStatusCode.OK) }
        }))
        try {
            val transport=OnDemandArtworkTransport(client)
            assertFailsWith<IllegalArgumentException>{transport.get("file:///private")}
            assertEquals("{\"metas\":[]}",transport.get("https://example.invalid/catalog"));assertEquals(1,calls)
        } finally {client.close()}
    }
}
