package com.nuvio.app.features.livetv.multiview

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.features.livetv.model.LiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Actual production grid/buttons/native Back handler with controlled pane owners, no codecs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-mdpi")
class MultiviewZoomGridTest {
    @get:Rule val compose = createComposeRule()
    private val channels = (0..3).map { i -> LiveChannel("channel-$i", "provider", "Provider", "Channel $i", null, null, null,
        "provider:group", "Group", i, "https://example.invalid/$i.ts") }
    private val selection = MutableStateFlow(channels.foldIndexed(MultiviewSelection(layout = MultiviewLayout.QUAD)) { pane, state, channel -> state.assign(pane, channel) }.focus(1))
    private val zoom = MultiviewZoomState()
    private val audio = MultiviewAudioCoordinator()
    private val mounted = mutableStateOf(true)
    private val tall = mutableStateOf(false)
    private val sportsControlsOpen = mutableStateOf(false)
    private val owners = LinkedHashMap<Int, PanePlayer>()
    private var dispatcher: OnBackPressedDispatcher? = null
    private var exits = 0

    @After fun cleanup() { compose.runOnIdle { mounted.value = false }; compose.waitForIdle() }

    private fun show() {
        compose.setContent {
            NuvioTheme {
                dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                PlatformBackHandler(enabled = true) { exits++ }
                PlatformBackHandler(enabled = sportsControlsOpen.value) { sportsControlsOpen.value = false }
                if (mounted.value) {
                    val current by selection.collectAsState()
                    MultiviewZoomBackHandler(zoom, current, enabled = !sportsControlsOpen.value)
                    MultiviewVideoGrid(current, zoom.pane(current), expandedLandscape = !tall.value,
                        modifier = Modifier.requiredSize(if (tall.value) 500.dp else 800.dp, if (tall.value) 800.dp else 500.dp)) { pane, modifier ->
                        val id = current.paneIds[pane]
                        val player = remember { PanePlayer().also { check(owners.put(id, it) == null) } }
                        DisposableEffect(player) {
                            player.play(current.channels[pane]!!)
                            audio.register(id, player)
                            audio.focus(current.focusedOwnerId)
                            onDispose { audio.unregister(id, player); player.release() }
                        }
                        Box(modifier.testTag("pane:$id")) {
                            MultiviewExpandButton(zoom.pane(current) == pane) { zoom.toggle(current, pane) }
                        }
                    }
                }
            }
        }
    }

    @Test fun actualExpandReturnAndRotationKeepEveryPaneAndItsAudioOwnerAlive() {
        show()
        val before = owners.toMap()
        compose.onNode(hasContentDescription("Expand this pane") and hasAnyAncestor(hasTestTag("pane:2"))).performClick()
        compose.onNodeWithContentDescription("Show all panes").assertIsDisplayed().performClick()
        compose.onNode(hasContentDescription("Expand this pane") and hasAnyAncestor(hasTestTag("pane:2"))).performClick()
        compose.runOnIdle { tall.value = true }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Show all panes").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(4, owners.size)
            before.forEach { (id, player) -> assertSame(player, owners[id]); assertEquals(1, player.plays); assertEquals(0, player.releases) }
            assertEquals(selection.value.paneIds[1], selection.value.focusedOwnerId)
            assertTrue(!owners.getValue(1).mutedValue && owners.filterKeys { it != 1 }.values.all { it.mutedValue })
            assertNull(zoom.pane(selection.value))
        }
    }

    @Test fun nativeBackCollapsesBeforeExitWithoutReopeningOrReleasingAnyPane() {
        show()
        compose.onNode(hasContentDescription("Expand this pane") and hasAnyAncestor(hasTestTag("pane:0"))).performClick()
        compose.runOnIdle { requireNotNull(dispatcher).onBackPressed() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertNull(zoom.pane(selection.value)); assertEquals(0, exits)
            assertTrue(owners.values.all { it.plays == 1 && it.releases == 0 })
            requireNotNull(dispatcher).onBackPressed()
            assertEquals(1, exits)
        }
    }

    @Test fun nativeBackDismissesOpenSportsControlsThenCollapsesExpansionThenExits() {
        show()
        compose.onNode(hasContentDescription("Expand this pane") and hasAnyAncestor(hasTestTag("pane:0"))).performClick()
        compose.runOnIdle { sportsControlsOpen.value = true }
        compose.waitForIdle()
        compose.runOnIdle { requireNotNull(dispatcher).onBackPressed() }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(!sportsControlsOpen.value); assertEquals(0, zoom.pane(selection.value)); assertEquals(0, exits) }
        compose.runOnIdle { requireNotNull(dispatcher).onBackPressed() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertNull(zoom.pane(selection.value)); assertEquals(0, exits)
            assertTrue(owners.values.all { it.plays == 1 && it.releases == 0 })
            requireNotNull(dispatcher).onBackPressed()
            assertEquals(1, exits)
        }
    }

    private class PanePlayer : MultiviewPlayer {
        override val state = MutableStateFlow(MultiviewTileState())
        var plays = 0; var releases = 0; var mutedValue = true
        override fun play(channel: LiveChannel) { plays++ }
        override fun setMuted(muted: Boolean) { this.mutedValue = muted }
        override fun setPaused(paused: Boolean) {}
        override fun release() { releases++ }
    }
}
