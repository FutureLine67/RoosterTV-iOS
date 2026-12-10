package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveStationIndex
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.ui.GuideStations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LiveStationIndexTest {
    private fun feed(key: String, name: String, id: String? = "ESPN.us", source: String = key, group: String = "US| Sports") =
        LiveChannel(key, source, source, name, id, null, null, source, group, 1, "https://example.test/$key")

    @Test
    fun espnProviderAliasesShareAGuideRowAndBackupMembership() {
        val raw = listOf(
            feed("dream-sling", "US| ESPN 1 HD (S)", "1861102", "Dream", "|US| ✪ SLING SPORTS"),
            feed("strong-hd", "US: ESPN HD", source = "Strong"),
            feed("trex-25", "US| ESPN ᴴᴰ ²⁵ᶠᵖˢ", source = "Trex"),
            feed("trex-60", "US| ESPN ᴴᴰ ⁶⁰ᶠᵖˢ", source = "Trex"),
            feed("trex-hd", "US| ESPN HD", source = "Trex"),
            feed("strong-usa", "US: ESPN USA HD", source = "Strong"),
            feed("strong-att", "AT&T: ESPN ᴿᴬᵂ", "2163095", "Strong", "US| AT&T ᴿᴬᵂ ⁶⁰ᶠᵖˢ"),
            feed("dream-usa", "|US| ESPN USA", source = "Dream"),
            feed("dino", "SP - ESPN 1 HD", source = "Dino", group = "|NA| USA SPORTS"),
            feed("cloud", "US: ESPN ᴴᴰ", source = "Cloud"),
        )
        val display = raw.map { it.copy(name = "Custom label " + it.key) }
        val byKey = display.associateBy { it.key }
        val keys = byKey.keys
        val stations = LiveStationIndex.build(raw)
        assertEquals(keys, stations.copiesFor("trex-hd").toSet())

        val order = linkedMapOf("Trex" to "Trex", "Strong" to "Strong", "Dream" to "Dream", "Dino" to "Dino", "Cloud" to "Cloud")
        val guide = GuideStations.build(display, raw, LiveTvSettings(), order)
        val all = guide.rows(display, keys)
        assertEquals(1, all.size)
        assertEquals("Trex", all.single().sourceId)
        assertEquals(keys - all.single().key, stations.copiesFor(all.single().key).toSet() - all.single().key)

        val strong = display.filter { it.sourceId == "Strong" }
        assertEquals("Strong", guide.rows(strong, keys).single().sourceId)
        val hiddenCopy = display.first()
        assertEquals(
            listOf(hiddenCopy, all.single()),
            guide.rows(display, keys - hiddenCopy.key),
        )
    }

    @Test
    fun otherNetworksAndAmbiguousFeedsRemainDistinct() {
        val main = feed("main", "ESPN HD")
        val copy = feed("copy", "US: ESPN RAW")
        val separate = listOf(
            feed("plus", "ESPN+"),
            feed("two", "ESPN2"),
            feed("u", "ESPN U"),
            feed("news", "ESPN NEWS"),
            feed("deportes", "ESPN Deportes"),
            feed("acc-network", "ACCN HD"),
            feed("alternate", "ESPN Alternate"),
            feed("time-note", "ESPN (West)"),
            feed("time-id", "ESPN HD", "ESPNWest.us"),
            feed("time-shift", "ESPN +1"),
            feed("other-country", "UK: ESPN", "ESPN.uk", group = "UK| Sports"),
            feed("country-conflict", "UK: ESPN", group = "UK| Sports"),
            feed("undecorated-sling", "US: ESPN 1 HD (S)"),
            feed("undecorated-sp", "SP - ESPN 1 HD"),
            feed("undecorated-att", "AT&T: ESPN HD"),
            feed("event-a", "US: (ESPN+ 95) | Team A vs Team B"),
            feed("event-b", "US: (ESPN+ 95) | Team A vs Team B"),
            feed("fox-ny", "FOX (WNYW)", "fox.us"),
            feed("fox-la", "FOX (KTTV)", "fox.us"),
            feed("numeric-station", "Shop 720", "shop.us"),
            feed("shop", "Shop", "shop.us"),
        )
        val stations = LiveStationIndex.build(listOf(main, copy) + separate)
        assertEquals(setOf("main", "copy"), stations.copiesFor(main.key).toSet())
        separate.forEach { assertNull(stations.stationFor(it.key), it.name) }
    }

    @Test
    fun exactUsNetworkAliasesDoNotUseGuideIdsAsIdentity() {
        val groups = listOf(
            listOf(feed("fox-news-short", "Fox News"), feed("fox-news-long", "Fox News Channel")),
            listOf(feed("fox-one", "FS1"), feed("fox-one-long", "Fox Sports 1 USA")),
            listOf(feed("fox-two", "FS2"), feed("fox-two-long", "Fox Sports 2")),
            listOf(feed("golf", "Golf Channel"), feed("nbc-golf", "NBC Golf"), feed("golf-long", "NBC Golf Channel")),
            listOf(feed("cbs", "CBS Sports Network"), feed("provider-cbs", "SP - CBS SPORTS HD",
                "US-CBS Sports Network USA", group = "|NA| USA SPORTS")),
        )
        val ambiguousCbs = feed("cbs-bare", "CBS Sports", "US-CBS Sports Network USA")
        val spanishFox = feed("fox-other", "Fox Sports 1", "FOX.MX", group = "MX| Deportes")
        val stations = LiveStationIndex.build(groups.flatten() + listOf(ambiguousCbs, spanishFox))
        groups.forEach { feeds ->
            assertEquals(feeds.map { it.key }.toSet(), stations.copiesFor(feeds.first().key).toSet())
        }
        assertNull(stations.stationFor(ambiguousCbs.key))
        assertNull(stations.stationFor(spanishFox.key))
    }
}
