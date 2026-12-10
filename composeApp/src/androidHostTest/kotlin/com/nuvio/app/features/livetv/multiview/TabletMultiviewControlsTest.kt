package com.nuvio.app.features.livetv.multiview

import android.app.Application
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.player.HidePlayerSystemBars
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Actual existing touch modal, using expanded versus compact window constraints. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
class TabletMultiviewControlsTest {
    @get:Rule val compose = createComposeRule()
    private val channels = (0..2).map { i -> LiveChannel(key = "channel-$i", sourceId = "provider", sourceName = "Provider",
        name = "Channel $i", tvgId = null, tvgName = null, logo = null, groupId = "provider:group", group = "Group",
        number = i + 1, url = "https://example.invalid/$i.ts") }

    @Test fun tabletArrangementIsReachableSelectedAndBackKeepsChannelsAndAudioSelection() {
        val original = channels.foldIndexed(MultiviewSelection(layout = MultiviewLayout.TRIPLE)) { pane, selection, channel ->
            selection.assign(pane, channel)
        }.focus(2)
        var selection by mutableStateOf(original)
        var open by mutableStateOf(true)
        compose.setContent { NuvioTheme { HidePlayerSystemBars(); BoxWithConstraints(Modifier.fillMaxSize()) {
            // Use the actual owner window, not Material's narrower, capped modal content.
            if (open) MultiviewControlsSheet(selection, 0, channels,
                onLayout = { selection = selection.withLayout(it) }, onAssign = { _, _ -> }, onClear = {}, onDismiss = { open = false },
                expandedLandscapeWindow = maxWidth > maxHeight && minOf(maxWidth, maxHeight) >= 600.dp)
        } } }
        compose.onNodeWithText("3 · Large left").performScrollTo().performClick()
        compose.onNodeWithText("3 · Large left").assertIsSelected()
        compose.runOnIdle {
            assertEquals(MultiviewLayout.TRIPLE_BIG_LEFT, selection.layout)
            assertEquals(original.channels, selection.channels)
            assertEquals(original.paneIds, selection.paneIds)
            assertEquals(original.focusedOwnerId, selection.focusedOwnerId)
            (ShadowDialog.getLatestDialog() as OnBackPressedDispatcherOwner).onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
        compose.runOnIdle { assertFalse(open); assertEquals(MultiviewLayout.TRIPLE_BIG_LEFT, selection.layout) }
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land-mdpi")
    fun landscapePhoneKeepsItsThreeExistingLayoutChoices() {
        compose.setContent { NuvioTheme { HidePlayerSystemBars(); MultiviewControlsSheet(MultiviewSelection(), 0, channels,
            onLayout = {}, onAssign = { _, _ -> }, onClear = {}, onDismiss = {}) } }
        listOf("Dual", "Triple", "Quad").forEach { compose.onNodeWithText(it).assertExists() }
        listOf("2 · Stacked", "3 · Large top", "3 · Large left", "4 · Large top").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
    }
}
