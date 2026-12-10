package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.ondemand.*
import kotlin.test.*

class OnDemandGenreFeedTest {
    @Test fun activeFeedFormatUsesAuthoritativeIdAndGenreNumbersWithoutMatchingTitles() {
        val row = OnDemandGenreFeed.parse("m\t42\t2024\t28,35\tFilm\tOriginal")!!
        assertEquals(VodKind.MOVIE, row.kind); assertEquals("42", row.tmdb)
        assertEquals(OnDemandTidyGenres.byKey("action")!!.mask or OnDemandTidyGenres.byKey("comedy")!!.mask, row.bits)
        assertEquals(row, OnDemandGenreFeed.parse("m\t42\t1984\t28,35\tCompletely different name"))
    }

    @Test fun seriesAndUnknownFutureNumericGenresHaveABoundedFallback() {
        val row = OnDemandGenreFeed.parse("s\t100\t\t10765,999999\tShow")!!
        assertEquals(VodKind.SERIES, row.kind)
        assertEquals(OnDemandTidyGenres.byKey("fantasy")!!.mask or OnDemandTidyGenres.byKey("scifi")!!.mask, row.bits)
        assertEquals(0, OnDemandGenreFeed.parse("m\t42\t2024\t\tFilm")!!.bits)
    }

    @Test fun malformedTruncatedOrOversizedRowsCannotReplaceVerifiedGenres() {
        for (line in listOf("m\t42", "x\t42\t2024\t28\tFilm", "m\t../private\t2024\t28\tFilm",
            "m\t42\t2024\tbad\tFilm", "m\t42\t2024\t28\t", "x".repeat(OnDemandGenreFeed.MAX_LINE + 1))) {
            assertFailsWith<IllegalArgumentException> { OnDemandGenreFeed.parse(line) }
        }
    }

    @Test fun indexVersionIsNotAFreshnessTimerAndMalformedMetadataIsIgnored() {
        assertEquals(42L, OnDemandGenreFeed.made("""{"made":42}"""))
        assertNull(OnDemandGenreFeed.made("""{"made":0}""")); assertNull(OnDemandGenreFeed.made("bad"))
        assertNull(OnDemandGenreFeed.made(" ".repeat(32 * 1024 + 1)))
    }
}
