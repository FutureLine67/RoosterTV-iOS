package com.nuvio.app.core.deeplink

import com.nuvio.app.appDeepLinkScheme
import com.nuvio.app.isIos
import com.nuvio.app.features.livetv.LiveTvDeepLinks
import com.nuvio.app.features.livetv.LiveTvLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUrlBridgeTest {

    @Test
    fun `parses party invites from the app and the website`() {
        assertEquals(AppDeepLink.Party("K7M2QX"), parseAppDeepLink("$appDeepLinkScheme://party/k7m-2qx"))
        assertEquals(AppDeepLink.Party("K7M2QX"), parseAppDeepLink("https://nuvio.tv/party/K7M2QX"))
        assertEquals(AppDeepLink.Party("K7M2QX"), parseAppDeepLink("https://NUVIO.tv/party/K7M2QX/"))
        assertNull(parseAppDeepLink("https://nuvio.tv/party/K7M2Q"))
        assertNull(parseAppDeepLink("https://nuvio.tv/link?code=K7M2QX"))
        assertNull(parseAppDeepLink("https://evil.example/party/K7M2QX"))
        assertNull(parseAppDeepLink("http://nuvio.tv/party/K7M2QX"))
    }

    @Test
    fun `parses existing notification meta deeplink`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tt0944947"),
            parseAppDeepLink("$appDeepLinkScheme://meta?type=series&id=tt0944947"),
        )
        assertEquals("$appDeepLinkScheme://downloads", buildDownloadsDeepLinkUrl())
        assertEquals(
            "$appDeepLinkScheme://meta?type=series&id=tt0944947",
            buildMetaDeepLinkUrl("series", "tt0944947"),
        )
    }

    @Test
    fun `accepts the platform scheme and the legacy Nuvio scheme`() {
        val expectedLegacy = if (isIos || appDeepLinkScheme == "nuvio") AppDeepLink.Downloads else null
        assertEquals(expectedLegacy, parseAppDeepLink("nuvio://downloads"))
        assertEquals(AppDeepLink.Downloads, parseAppDeepLink("${appDeepLinkScheme}://downloads"))
        val unsupportedScheme = if (appDeepLinkScheme == "nuvio") "nuvioiptv" else "unknownnuvio"
        assertNull(parseAppDeepLink("$unsupportedScheme://downloads"))
    }

    @Test
    fun `live tv links accept the platform scheme and the legacy Nuvio scheme`() {
        val expectedLegacy = if (isIos || appDeepLinkScheme == "nuvio") LiveTvLink.Sports else null
        assertEquals(expectedLegacy, LiveTvDeepLinks.parse("nuvio://livetv/sports"))
    }

    @Test
    fun `live tv links use the platform app scheme`() {
        val url = LiveTvDeepLinks.channelUrl("channel one")

        assertTrue(url.startsWith("$appDeepLinkScheme://livetv/"))
        assertEquals(LiveTvLink.Channel("channel one"), LiveTvDeepLinks.parse(url))
    }

    @Test
    fun `parses direct nuvio addon install deeplink`() {
        assertEquals(
            AppDeepLink.AddonInstall("https://free.nebulapro.xyz/sports/i/free/manifest.json"),
            parseAppDeepLink("$appDeepLinkScheme://free.nebulapro.xyz/sports/i/free/manifest.json"),
        )
    }

    @Test
    fun `parses stremio addon install deeplink`() {
        assertEquals(
            AppDeepLink.AddonInstall("https://free.nebulapro.xyz/sports/i/free/manifest.json"),
            parseAppDeepLink("stremio://free.nebulapro.xyz/sports/i/free/manifest.json"),
        )
    }

    @Test
    fun `parses direct imdb detail deeplink`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tt0944947"),
            parseAppDeepLink("$appDeepLinkScheme://series/tt0944947"),
        )
    }

    @Test
    fun `parses provider imdb detail deeplink`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tt0944947"),
            parseAppDeepLink("$appDeepLinkScheme://imdb/series/tt0944947"),
        )
    }

    @Test
    fun `parses provider tmdb detail deeplink`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tmdb:1399"),
            parseAppDeepLink("$appDeepLinkScheme://tmdb/tv/1399"),
        )
    }

    @Test
    fun `does not treat reserved auth link as addon install`() {
        assertNull(parseAppDeepLink("$appDeepLinkScheme://auth/trakt?code=abc"))
    }

    @Test
    fun `does not treat non-host stremio link as addon install`() {
        assertNull(parseAppDeepLink("stremio://detail/series/tt0944947"))
    }
}
