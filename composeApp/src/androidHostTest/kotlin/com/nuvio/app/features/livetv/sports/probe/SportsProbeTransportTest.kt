package com.nuvio.app.features.livetv.sports.probe

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class SportsProbeTransportTest {
    @Test fun `provider headers stay on their original origin across HTTP redirects`() {
        MockWebServer().use { provider ->
            MockWebServer().use { cdn ->
                provider.enqueue(MockResponse().setResponseCode(302).setHeader("Location", cdn.url("/media.ts")))
                cdn.enqueue(MockResponse().setResponseCode(206).setBody("video"))
                val client = OkHttpClient.Builder().addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val scope = request.tag(ProbeHeaderScope::class.java)
                    chain.proceed(scope?.apply(request) ?: request)
                }.build()
                val url = provider.url("/start")
                val scope = ProbeHeaderScope(url, setOf("Authorization", "Cookie", "X-Provider-Token"))
                SportsProbeHttpSession(client, headerScope = scope).use { session ->
                    val request = Request.Builder().url(url)
                        .header("Authorization", "Bearer fixture")
                        .header("Cookie", "account=fixture")
                        .header("X-Provider-Token", "fixture")
                        .header("Range", "bytes=1024-")
                        .build()
                    session.newCall(request).execute().use { assertEquals(206, it.code) }
                }
                val authenticated = checkNotNull(provider.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("Bearer fixture", authenticated.getHeader("Authorization"))
                assertEquals("account=fixture", authenticated.getHeader("Cookie"))
                assertEquals("fixture", authenticated.getHeader("X-Provider-Token"))
                val asset = checkNotNull(cdn.takeRequest(1, TimeUnit.SECONDS))
                assertNull(asset.getHeader("Authorization"))
                assertNull(asset.getHeader("Cookie"))
                assertNull(asset.getHeader("X-Provider-Token"))
                assertEquals("bytes=1024-", asset.getHeader("Range"))
            }
        }
    }

    @Test fun `calls cannot launch after their profile or VPN route changes`() {
        MockWebServer().use { provider ->
            val current = AtomicBoolean(true)
            SportsProbeHttpSession(OkHttpClient(), routeCurrent = current::get).use { session ->
                val call = session.newCall(Request.Builder().url(provider.url("/start")).build())
                current.set(false)
                val failure = assertThrows(IOException::class.java) { call.execute() }
                assertEquals(SportsProbeStatus.DEFERRED, sportsProbeFailure(failure).status)
                assertEquals(0, provider.requestCount)
            }
        }
    }
}
