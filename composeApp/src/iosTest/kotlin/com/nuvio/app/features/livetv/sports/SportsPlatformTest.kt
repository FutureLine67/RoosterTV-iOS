package com.nuvio.app.features.livetv.sports

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SportsPlatformTest {
    @Test
    fun getsFixtureTextWithDefaultAndCustomHeaders() = runTest {
        val client = HttpClient(MockEngine { request ->
            assertEquals("application/json", request.headers[HttpHeaders.Accept])
            assertTrue(request.headers[HttpHeaders.UserAgent].orEmpty().contains("Android 14"))
            assertEquals("local-fixture", request.headers["X-Fixture"])
            respond("{\"fixture\":true}", HttpStatusCode.OK)
        })

        try {
            assertEquals(
                "{\"fixture\":true}",
                getSportsFeedText(
                    client,
                    "https://fixture.invalid/sports.json",
                    mapOf("X-Fixture" to "local-fixture"),
                ),
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun reportsHttpStatusAndEmptyFixtures() = runTest {
        val errorClient = HttpClient(MockEngine { respond("unavailable", HttpStatusCode.ServiceUnavailable) })
        val emptyClient = HttpClient(MockEngine { respond("", HttpStatusCode.OK) })

        try {
            val httpError = runCatching {
                getSportsFeedText(errorClient, "https://fixture.invalid/error", emptyMap())
            }.exceptionOrNull()
            val emptyError = runCatching {
                getSportsFeedText(emptyClient, "https://fixture.invalid/empty", emptyMap())
            }.exceptionOrNull()

            assertEquals("HTTP 503", httpError?.message)
            assertEquals("empty answer", emptyError?.message)
        } finally {
            errorClient.close()
            emptyClient.close()
        }
    }
}
