package com.nuvio.app.features.livetv.sports

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.BackupOrder
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.ui.GameSourceOrderButton
import com.nuvio.app.features.livetv.ui.sports.GuideKind
import com.nuvio.app.features.livetv.ui.sports.GuideLine
import com.nuvio.app.features.livetv.ui.sports.SportsChannelRow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-port-mdpi")
class SportsChannelRowQualityUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sourceOrderCanBePreviewedAppliedAndResetOnTheGamePage() {
        val playlists = linkedMapOf("main" to "Main IPTV", "backup" to "Backup IPTV")
        val addons = listOf("Sports Stream")
        val matches = listOf(
            LiveChannel("main1", "main", "Main IPTV", "Main feed FHD", null, null, null, "g", "Sports", 1, ""),
            LiveChannel("backup1", "backup", "Backup IPTV", "Backup feed UHD", null, null, null, "g", "Sports", 2, ""),
            LiveChannel("addon1", SportsAddonSource.SOURCE_ID, "Sports Stream", "Sports feed HD", null, null, null, "g", "Sports", 3, ""),
        ).map { ChannelMatch(it, 80, "Guide", null, null, false) }
        var settings by mutableStateOf(LiveTvSettings(backupGroupBy = BackupOrder.QUALITY))
        var selected = ""
        compose.setContent {
            NuvioTheme {
                Column {
                    GameSourceOrderButton(settings, playlists, addons) { settings = it(settings) }
                    val order = BackupOrder.ranking(settings)
                    sportsGameChannelRows(matches, emptyMap(), true, order).forEach { row ->
                        SportsChannelRow(row, null, onPlay = { selected = it.channel.key }, onLongPress = {})
                    }
                }
            }
        }
        fun open() = compose.onNodeWithText("Sort sources").performClick()
        fun moveUp() = compose.onNodeWithContentDescription("Move Sports Stream up").performClick()
        fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("4K", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("FHD", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("HD", useUnmergedTree = true).assertIsDisplayed()
        open()
        moveUp()
        compose.onNodeWithText("Close").performClick()
        compose.runOnIdle { assertEquals("", settings.backupSourceOrder) }
        assertTrue(top("Backup feed") < top("Main feed"))
        assertTrue(top("Main feed") < top("Sports feed"))
        open()
        moveUp()
        moveUp()
        compose.onNodeWithText("Use this order").performClick()
        assertTrue(top("Sports feed") < top("Main feed"))
        assertTrue(top("Main feed") < top("Backup feed"))
        compose.onNodeWithText("Sports feed").performClick()
        compose.runOnIdle { assertEquals("addon1", selected) }
        open()
        compose.onNodeWithText("Reset source order").performClick()
        assertTrue(top("Backup feed") < top("Main feed"))
        assertTrue(top("Main feed") < top("Sports feed"))
    }

    @Test fun eachCopyShowsWhereItsQualityCameFromAndTunesTheSelectedChannel() {
        val matches = listOf("TNT Sports 4 (720p25)", "TNT Sports 4 (1080p50)", "TNT Sports 4 (1080p25)")
            .mapIndexed { i, name ->
                val ch = LiveChannel("channel-$i", "tnt", "Playlist", name, null, null, null, "sports", "Sports", i, "")
                ChannelMatch(ch, 80, "Guide", null, null, false)
            }
        val rows = sportsGameChannelRows(matches, mapOf("channel-1" to "1920×1080 · 50 fps", "channel-2" to "1920×1080"), true)
        assertEquals(listOf("channel-1", "channel-2", "channel-0"), rows.map { it.match.channel.key })
        // The native row uses filled/outlined size+FPS badges. Verify attribution
        // against its actual quality model, including the reported-rate fallback.
        val measured = assertNotNull(rows[0].quality)
        assertEquals(SportsQualitySource.PLAYBACK, measured.source)
        assertEquals("1920×1080 · 50 fps", measured.label)
        assertNull(measured.reportedRateLabel)
        assertTrue(measured.measured)
        val mixed = assertNotNull(rows[1].quality)
        assertEquals(SportsQualitySource.PLAYBACK, mixed.source)
        assertEquals("1920×1080", mixed.label)
        assertEquals("1080p25", mixed.reportedRateLabel)
        assertEquals(25f, mixed.frameRate)
        val provider = assertNotNull(rows[2].quality)
        assertEquals(SportsQualitySource.PROVIDER, provider.source)
        assertEquals("720p25", provider.label)
        assertFalse(provider.measured)
        var selected = ""
        compose.setContent {
            NuvioTheme {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rows.forEach { row ->
                        SportsChannelRow(row, GuideLine(GuideKind.NOW, "Showing it now", null),
                            onPlay = { selected = it.channel.key }, onLongPress = {})
                    }
                }
            }
        }
        compose.onAllNodesWithText("TNT Sports 4").assertCountEquals(3)
        val measuredRow = compose.onNode(hasText("TNT Sports 4") and hasText("FHD") and hasText("50fps"))
        val mixedRow = compose.onNode(hasText("TNT Sports 4") and hasText("FHD") and hasText("25fps"))
        val providerRow = compose.onNode(hasText("TNT Sports 4") and hasText("HD") and hasText("25fps"))
        measuredRow.assertIsDisplayed()
        mixedRow.assertIsDisplayed()
        providerRow.assertIsDisplayed()
        assertTrue(measuredRow.fetchSemanticsNode().boundsInRoot.top < mixedRow.fetchSemanticsNode().boundsInRoot.top)
        assertTrue(mixedRow.fetchSemanticsNode().boundsInRoot.top < providerRow.fetchSemanticsNode().boundsInRoot.top)
        measuredRow.performClick()
        compose.runOnIdle { assertEquals("channel-1", selected) }
        mixedRow.performClick()
        compose.runOnIdle { assertEquals("channel-2", selected) }
        providerRow.performClick()
        compose.runOnIdle { assertEquals("channel-0", selected) }
    }
}
