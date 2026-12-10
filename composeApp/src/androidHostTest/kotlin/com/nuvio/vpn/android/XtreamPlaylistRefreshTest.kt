package com.nuvio.vpn.android

import com.nuvio.app.features.livetv.data.XtreamClient
import com.nuvio.vpn.core.ProtectionMode
import com.nuvio.vpn.core.VpnPreferences
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class XtreamPlaylistRefreshTest {
    @Test fun redirectsAndHeadersSurviveReplacingTheVpnRoute() = runBlocking(Dispatchers.IO) {
        val context = RuntimeEnvironment.getApplication()
        VpnPlaybackProtection.initialize(context)
        VpnPlaybackProtection.setActiveUserProfile(1)
        val settings = AndroidVpnSettings(context)
        settings.save(VpnPreferences.defaults())

        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val client = XtreamClient()
            val entry = server.url("/player_api.php").newBuilder().host("127.0.0.1").build().toString()
            val body = "{\"channels\":[]}"
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/catalog"))
            server.enqueue(MockResponse().setBody(body))
            assertEquals(body, client.getText(entry, "Refresh fixture"))

            // Loopback stays direct, so a real provider and native VPN are unnecessary here.
            settings.save(VpnPreferences(ProtectionMode.HTTP_ONLY, "00000000-0000-0000-0000-000000000001"))
            assertEquals(ProtectionMode.HTTP_ONLY, VpnPlaybackProtection.settings().mode)
            server.enqueue(MockResponse().setBody(body))
            assertEquals(body, client.getText(entry, "Refresh fixture"))

            for (path in listOf("/player_api.php", "/catalog", "/player_api.php")) {
                val request = assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
                assertEquals(path, request.path)
                assertEquals("Refresh fixture", request.getHeader("User-Agent"))
                assertEquals("*/*", request.getHeader("Accept"))
            }
        }
    }
}
