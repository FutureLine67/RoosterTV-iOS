package com.nuvio.app.features.streams

import com.nuvio.app.features.livetv.ondemand.OnDemandStreams
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamSourceLookupReportTest {
    @Test
    fun lookupErrorsUseFixedLabelsWithoutRawNetworkDetails() {
        assertEquals("HTTP 403", StreamSourceLookupReport.failureLabel("HTTP 403 from https://provider.test/token"))
        assertEquals("DNS failure", StreamSourceLookupReport.failureLabel("UnknownHostException: private.provider.test"))
        assertEquals("request failed", StreamSourceLookupReport.failureLabel("An unexpected token was returned"))
        assertEquals("S2E9", StreamSourceLookupReport.label("series", 2, 9))
    }

    @Test
    fun addonSummaryKeepsFailedAndIncompleteRequestsDistinctFromEmpty() {
        val line = StreamSourceLookupReport.addons(4, listOf(
            AddonLookupResult(3, 4, null, 30),
            AddonLookupResult(1, 0, null, 20),
            AddonLookupResult(2, 0, "timeout", 10),
        ))
        assertEquals(
            "add-ons: 1 returned streams, 1 empty, 1 failed, 1 incomplete. #2 timeout (10ms); #1 empty (20ms); #3 4 streams (30ms)",
            line,
        )
    }

    @Test
    fun onDemandOnlyReportsMissingSourcesButStaysQuietWhenAnotherSourceWorks() {
        val playlist = group(OnDemandStreams.GROUP_ID, playable = true)
        val addon = group("addon", playable = false)
        val plugin = StreamLoadCompletion.PluginScraper("plugin", emptyList(), "timeout")
        assertEquals("no other compatible sources were queried", StreamSourceLookupReport.onDemandOnly(listOf(playlist)))
        assertEquals("other sources returned no streams", StreamSourceLookupReport.onDemandOnly(listOf(playlist, addon)))
        assertTrue(StreamSourceLookupReport.onDemandOnly(listOf(playlist, addon, plugin)).orEmpty().endsWith("some requests failed"))
        assertNull(StreamSourceLookupReport.onDemandOnly(listOf(playlist, group("server", playable = true))))
        assertNull(StreamSourceLookupReport.onDemandOnly(listOf(addon, plugin)))
    }

    private fun group(id: String, playable: Boolean) = StreamLoadCompletion.Addon(
        AddonStreamGroup(
            addonName = id,
            addonId = id,
            streams = if (playable) listOf(StreamItem(url = "https://example.test/stream", addonName = id, addonId = id)) else emptyList(),
            isLoading = false,
        ),
    )
}
