package com.nuvio.app.features.notifications

import com.nuvio.app.core.time.parseEpisodeReleaseLocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class EpisodeReleaseNotificationSchedulingTest {
    @Test
    fun releaseDateComponentsAreValidatedGregorianDatePartsAtNineLocal() {
        assertEquals(
            EpisodeReleaseLocalDateTime(year = 2028, month = 2, day = 29),
            episodeReleaseLocalDateTime("2028-02-29"),
        )
        assertNull(episodeReleaseLocalDateTime("2027-02-29"))
        assertNull(episodeReleaseLocalDateTime("2028-13-01"))
    }

    @Test
    fun timestampReleaseDateUsesTheResolvedLocalCalendarDate() {
        val normalizedDate = requireNotNull(
            parseEpisodeReleaseLocalDate("2028-03-01T01:30:00Z") { "2028-02-29" },
        )

        assertEquals(EpisodeReleaseLocalDateTime(2028, 2, 29), episodeReleaseLocalDateTime(normalizedDate))
    }

    @Test
    fun stableIdsAvoidTheFormer32BitContentHashCollision() {
        val first = buildEpisodeReleaseNotificationId(
            profileId = 1,
            contentType = "series",
            contentId = "Aa",
            episodeId = "episode-1",
            releaseDateIso = "2028-02-29",
        )
        val colliding32BitValue = buildEpisodeReleaseNotificationId(
            profileId = 1,
            contentType = "series",
            contentId = "BB",
            episodeId = "episode-1",
            releaseDateIso = "2028-02-29",
        )

        assertEquals(first, buildEpisodeReleaseNotificationId(1, "series", "Aa", "episode-1", "2028-02-29"))
        assertNotEquals(first, colliding32BitValue)
        assertNotEquals(first, buildEpisodeReleaseNotificationId(2, "series", "Aa", "episode-1", "2028-02-29"))
    }
}
