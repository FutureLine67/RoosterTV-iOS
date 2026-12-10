package com.nuvio.app.features.livetv.data

import com.nuvio.app.features.livetv.model.PlaylistSource
import kotlin.test.*

class PlaylistNameChangesTest {
    private val original = PlaylistSource("provider", "Original", "https://example.invalid/list")

    @Test fun nameOnlyClassificationAppliesAcrossProviderKindsWithoutChangingTheirIdentity() {
        for (kind in listOf("", "m3u", "xtream", "stalker", "addon")) {
            val source = original.copy(providerKind = kind)
            assertTrue(PlaylistNameChanges.onlyNameChanged(source, source.copy(name = "New")))
            assertEquals(source.copy(name = "New"), PlaylistNameChanges.rename(source, source, "New"))
        }
    }

    @Test fun staleEditorRuntimeFieldsCannotReplaceWhatTheDeviceLearnedMeanwhile() {
        val current = original.copy(lastUpdatedMs = 123, lastError = "Last update", channelCount = 200,
            fallbackUserAgent = "Provider agent", serverTimezone = "UTC", catchupNoHlsSince = 456,
            linkServer = "https://example.invalid", linkUsername = "found-user", linkPassword = "found-password", vodInPlaylist = true)
        val edited = original.copy(name = "New")
        assertTrue(PlaylistNameChanges.onlyNameChanged(current, edited))
        assertEquals(current.copy(name = "New"), PlaylistNameChanges.rename(current, current, edited.name))
    }

    @Test fun meaningfulSetupChangesStayOnTheNormalRefreshPath() {
        val edits = listOf(original.copy(url = "https://example.invalid/other"), original.copy(userAgent = "Custom"),
            original.copy(enabled = false), original.copy(importLive = false), original.copy(importVod = false),
            original.copy(useEmbeddedEpg = false), original.copy(streamFormat = "m3u8"), original.copy(guidesOff = setOf("guide")),
            original.copy(catchupTimezone = "UTC"), original.copy(guideShiftMinutes = 30), original.copy(guideNameMatch = false),
            original.copy(xtreamPassword = "new-password"), original.copy(addonCatalog = "another-list"))
        edits.forEach { assertFalse(PlaylistNameChanges.onlyNameChanged(original, it.copy(name = "New")), it.toString()) }
    }

    @Test fun sourceReplacementOrConcurrentRenameRejectsTheCapturedRename() {
        val replaced = original.copy(url = "https://example.invalid/replacement")
        assertSame(replaced, PlaylistNameChanges.rename(replaced, original, "New"))
        val renamed = original.copy(name = "Changed elsewhere")
        assertSame(renamed, PlaylistNameChanges.rename(renamed, original, "New"))
    }

    @Test fun blankAndTrimmedNoOpNamesNeverCreateAnEdit() {
        assertSame(original, PlaylistNameChanges.rename(original, original, "  "))
        assertSame(original, PlaylistNameChanges.rename(original, original, " Original "))
        assertEquals(original.copy(name = "New"), PlaylistNameChanges.rename(original, original, " New "))
    }

    @Test fun anotherPlaylistCannotAcquireTheCapturedNamesIdentity() {
        val other = original.copy(id = "other")
        assertFalse(PlaylistNameChanges.onlyNameChanged(original, other.copy(name = "New")))
        assertSame(other, PlaylistNameChanges.rename(other, original, "New"))
    }

    @Test fun renamedLabelIsPortableWithoutReportingAConnectionChangeOrLosingLocalStatus() {
        val current = original.copy(lastUpdatedMs = 123, channelCount = 200, serverTimezone = "UTC", lastError = "Prior update")
        val renamed = PlaylistNameChanges.rename(current, current, "New")
        fun stored(source: PlaylistSource) = mapOf(LiveTvKeys.playlists to PrefValue.Str(LiveTvCodec.encodePlaylists(listOf(source))))
        val exported = LiveTvBackup.exportForSync(stored(renamed))
        val imported = LiveTvBackup.importInto(stored(current), exported)
        val restored = LiveTvCodec.decodePlaylists((imported.data.getValue(LiveTvKeys.playlists) as PrefValue.Str).value).single()
        assertEquals(renamed, restored)
        assertTrue(imported.changed.isEmpty())
    }
}
