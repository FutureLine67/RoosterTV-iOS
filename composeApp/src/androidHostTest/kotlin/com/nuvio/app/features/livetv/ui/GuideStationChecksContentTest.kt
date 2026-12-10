package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.sports.probe.*
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Actual native result dialog and retained touch callbacks, with controlled media checks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GuideStationChecksContentTest {
    @get:Rule val compose = createComposeRule()
    private val mounted = mutableStateOf(true)
    private val calls = AtomicInteger()
    private val retired = AtomicInteger()
    private val opened = ArrayList<LiveChannel>()
    private var profile = 1
    private var hold = false
    private lateinit var checks: GuideStationChecks
    private fun feed(index: Int) = LiveChannel("feed$index", "provider", "Provider", if (index == 1) "ESPN HD" else "ESPN FHD",
        null, null, null, "group", "USA Sports", index, "https://example.invalid/$index.ts")
    private val host = object : GuideStationProbeHost {
        override fun channels() = listOf(feed(1), feed(2))
        override fun currentProfile(profile: Int) = profile == this@GuideStationChecksContentTest.profile
        override fun blocked() = false
        override fun nowMs() = 1_000L
        override fun transportEpoch() = "route"
        override suspend fun probe(channel: LiveChannel, current: () -> Boolean): SportsProbeResult {
            calls.incrementAndGet()
            if (hold) try { awaitCancellation() } finally { retired.incrementAndGet() }
            return SportsProbeResult(SportsProbeStatus.WORKING, 1280, 720)
        }
    }
    private fun show() {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val owner = remember { GuideStationChecks(scope, 1, "station", host, ChannelProbeLease(), SportsProbeHistory()) }
            checks = owner
            DisposableEffect(owner) { onDispose { owner.close() } }
            LaunchedEffect(owner) { owner.setVisible(true) }
            NuvioTheme { if (mounted.value) GuideStationChecksContent("ESPN", owner, { mounted.value = false }, { opened += it }) }
        }
        compose.waitForIdle()
    }

    @Test fun openingIsPassiveAndExplicitCheckOffersAnActuallyWorkingFeedForTouchSelection() {
        show()
        assertEquals(0, calls.get())
        compose.onNodeWithText("Check alternatives").performClick()
        compose.waitUntil(3_000) { calls.get() == 2 }
        compose.onNode(hasText("ESPN HD") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf("feed1"), opened.map { it.key }); assertTrue(checks.state.value.rows.isEmpty()) }
        compose.onNodeWithText("Check alternatives").assertDoesNotExist()
    }

    @Test fun queuedWorkingFeedTapCannotOpenAfterAnImmediateProfileChange() {
        show()
        compose.onNodeWithText("Check alternatives").performClick()
        compose.waitUntil(3_000) { calls.get() == 2 }
        val click = compose.onNode(hasText("ESPN HD") and hasClickAction()).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { profile = 2; click() }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Check alternatives").assertDoesNotExist()
    }

    @Test fun closingTheDialogCancelsItsOwnedReaderAndOldCheckActionCannotRestartIt() {
        hold = true
        show()
        val retry = compose.onNodeWithText("Check alternatives").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.onNodeWithText("Check alternatives").performClick()
        compose.waitUntil(3_000) { calls.get() == 1 }
        val close = compose.onNodeWithText("Close").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        // The queued callback still belongs to an attached widget in this UI turn. The
        // production owner is already closed; removal follows after its guard is exercised.
        compose.runOnIdle { close(); retry() }
        compose.waitUntil(3_000) { retired.get() == 1 }
        compose.waitForIdle()
        assertEquals(1, calls.get()); assertTrue(opened.isEmpty())
    }
}
