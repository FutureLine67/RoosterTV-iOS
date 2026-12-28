package com.nuvio.app.connect

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConnectRemoteTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun connectedTvOpensRemoteDirectlyAndHidesCodePairing() = runTest {
        val television = ReceiverSummary("tv", "Living Room", presence = "online", status = "available")
        val otherTv = television.copy(receiverId = "other", name = "Bedroom")
        val api = mockk<ConnectApi>()
        coEvery { api.directory("account", "phone") } returns DirectoryResult(listOf(otherTv, television))
        coEvery { api.state("account", any(), "phone") } returns ConnectSnapshot(
            generation = "generation",
            availability = "ready",
        )
        val controller = ConnectController(
            api = api,
            scope = backgroundScope,
            accountToken = { "account" },
            signedIn = { true },
            activeProfileId = { 1 },
            controllerId = "phone",
            installationId = "install",
            installationSecret = "secret",
        )
        controller.openSheet()
        compose.setContent {
            val ui by controller.ui.collectAsState()
            MaterialTheme {
                ConnectSheet(controller, ui, code = "", onCodeChange = {})
            }
        }

        compose.onNodeWithText("Connect with code").assertExists()
        compose.onNodeWithText("Disconnect").assertDoesNotExist()
        controller.selectReceiver(television)
        compose.onNodeWithText("Connect with code").assertDoesNotExist()
        val connectedCard = compose.onNodeWithText("Living Room").assertIsDisplayed().getUnclippedBoundsInRoot()
        val otherCard = compose.onNodeWithText("Bedroom").getUnclippedBoundsInRoot()
        assertTrue(connectedCard.top < otherCard.top)
        val openRemote = compose.onNode(hasText("Open Remote") and hasClickAction()).assertIsDisplayed()
        val buttonBounds = openRemote.getUnclippedBoundsInRoot()
        assertTrue(buttonBounds.bottom - buttonBounds.top >= 56.dp)
        assertTrue(buttonBounds.right - buttonBounds.left >= 200.dp)
        val disconnect = compose.onNode(hasText("Disconnect") and hasClickAction())
        assertTrue(disconnect.getUnclippedBoundsInRoot().top >= buttonBounds.bottom)
        openRemote.performClick()

        compose.onNodeWithText("Rooster TV Remote").assertIsDisplayed()
        compose.onNodeWithText("Now playing").assertIsDisplayed()
        compose.onNodeWithText("Cast from this phone").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back to Connect").performClick()

        compose.onNodeWithText("TVs on this account").assertIsDisplayed()
        compose.onNodeWithText("Connect with code").assertDoesNotExist()
        disconnect.performClick()
        testScheduler.runCurrent()
        compose.onNodeWithText("Connect with code").assertExists()
        compose.onNodeWithText("Disconnect").assertDoesNotExist()
    }

    @Test
    fun tapsSelectAndSwipesMoveWithoutScrollingTheSheet() {
        val keys = mutableListOf<String>()
        var sheetScroll = -1
        compose.setContent {
            val scroll = rememberScrollState()
            sheetScroll = scroll.value
            MaterialTheme {
                Column(Modifier.height(280.dp).verticalScroll(scroll)) {
                    RemoteDpad("tv", { keys += it }, Modifier.testTag("pad"))
                    Box(Modifier.height(500.dp))
                }
            }
        }

        compose.onNodeWithText("OK").performTouchInput { click() }
        compose.onNodeWithContentDescription("Up").performTouchInput { click() }
        val pad = compose.onNodeWithTag("pad")
        pad.performTouchInput {
            down(center)
            moveTo(center + Offset(0f, height * 0.17f))
            up()
        }
        pad.performTouchInput {
            down(center)
            moveTo(center - Offset(width * 0.17f, 0f))
            up()
        }
        pad.performTouchInput {
            down(Offset(width * 0.14f, center.y))
            moveTo(Offset(width * 0.32f, center.y))
            moveTo(Offset(width * 0.60f, center.y))
            up()
        }
        pad.performTouchInput {
            down(center)
            moveTo(center - Offset(0f, height * 0.17f))
            up()
        }

        compose.runOnIdle {
            assertEquals(listOf("select", "up", "down", "left", "right", "right", "up"), keys)
            assertEquals(0, sheetScroll)
        }
    }

    @Test
    fun nowPlayingShowsTheTvItemAndScrubsTheSameSession() {
        val keys = mutableListOf<String>()
        val seeks = mutableListOf<Pair<Long, ConnectActiveSession>>()
        compose.setContent {
            MaterialTheme {
                RemotePlaybackPanel(
                    receiverId = "tv",
                    snapshot = ConnectSnapshot(current = ConnectCurrentState(
                        sessionId = "session",
                        itemId = "item",
                        state = "playing",
                        positionMs = 30_000,
                        durationMs = 120_000,
                        preview = ConnectPreview("Movie title", "TV subtitle"),
                    )),
                    enabled = true,
                    onKey = { keys += it },
                    onSeek = { target, session -> seeks += target to session },
                )
            }
        }

        compose.onNodeWithText("Movie title").assertIsDisplayed()
        compose.onNodeWithText("TV subtitle").assertIsDisplayed()
        compose.onNodeWithText("0:30").assertIsDisplayed()
        compose.onNodeWithText("2:00").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pause").performTouchInput { click() }
        compose.onNodeWithContentDescription("Back 10 seconds").performTouchInput { click() }
        compose.onNodeWithContentDescription("Forward 10 seconds").performTouchInput { click() }
        compose.onNodeWithContentDescription("TV playback position").performTouchInput {
            down(Offset(width * 0.25f, center.y))
            moveTo(Offset(width * 0.75f, center.y))
        }
        compose.runOnIdle { assertTrue(seeks.isEmpty()) }

        compose.onNodeWithContentDescription("TV playback position").performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(listOf("pause", "rewind", "forward"), keys)
            val (target, session) = seeks.single()
            assertTrue(target in 85_000L..95_000L, "Expected a seek to about 1:30, got ${target}ms")
            assertEquals(ConnectActiveSession("tv", "session", "item"), session)
        }
    }
}
