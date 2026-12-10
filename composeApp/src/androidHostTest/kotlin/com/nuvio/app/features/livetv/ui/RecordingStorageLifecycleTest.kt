package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.record.*
import io.mockk.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Actual composed rows/dialog callbacks and retained-tab lifecycle; no real filesystem/device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingStorageLifecycleTest {
    @get:Rule val compose = createComposeRule()
    private val active = mutableStateOf(true)
    private val mounted = mutableStateOf(true)
    private val profile = MutableStateFlow(1)
    private val reads = AtomicInteger()
    private val refreshes = AtomicInteger()
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private val choices = listOf(RecordingStorageChoice("", "", "/internal", Long.MAX_VALUE),
        RecordingStorageChoice("app-volume:ABCD-1234", "SD card", "/external", Long.MAX_VALUE))
    private val recording = LiveTvRecording("rec1", "ch", "Channel", null, "Show", startedAtMs = 1,
        stopAtMs = 2, status = RecordingStatus.DONE, dir = "/internal/rec1")

    @Before fun setup() {
        mockkObject(LiveTvPreferences, RecordingPlatform, LiveTvRecorder, RecordingMoves)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.settings } returns MutableStateFlow(LiveTvSettings())
        every { LiveTvPreferences.currentNetworkFolderJson() } returns ""
        every { LiveTvPreferences.setRecordingStorageChoice(any()) } just Runs
        every { RecordingPlatform.available } returns true
        every { RecordingPlatform.storageChoices() } answers { reads.incrementAndGet(); choices }
        every { RecordingPlatform.sameRecordingStorage(any(), any()) } answers { firstArg<String>().startsWith(secondArg<String>() + "/") }
        every { LiveTvRecorder.refreshStorage() } answers { refreshes.incrementAndGet(); Job().apply { complete() } }
        every { RecordingMoves.state } returns MutableStateFlow(RecordingMoveState())
        every { RecordingMoves.cancel() } just Runs
        every { RecordingMoves.start(any(), any()) } returns null
    }

    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        unmockkObject(RecordingMoves, LiveTvRecorder, RecordingPlatform, LiveTvPreferences)
    }

    private fun queuedChoice() = compose.onNodeWithText("SD card").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!

    private fun waitForWork(condition: () -> Boolean) = compose.waitUntil(5000) {
        // Pump queued lifecycle/IO publication back onto the actual UI owner, not wall time alone.
        compose.runOnIdle {
            assertEquals(Lifecycle.State.RESUMED, lifecycleOwner.lifecycle.currentState)
            condition()
        }
    }

    private fun waitForChoice() = compose.waitUntil(5000) {
        compose.onAllNodesWithText("SD card").fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun retainedInactiveTabStopsPollingAndRefreshThenResumesWhenVisible() {
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalScreenActive provides active.value, LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) RememberRecordingStorageScreen()
        } } }
        waitForWork { reads.get() > 0 && refreshes.get() > 0 }
        compose.runOnIdle { active.value = false }
        compose.waitForIdle()
        val pausedReads = reads.get()
        val pausedRefreshes = refreshes.get()
        compose.runOnIdle { ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS) }
        compose.waitForIdle()
        assertEquals(pausedReads, reads.get())
        assertEquals(pausedRefreshes, refreshes.get())
        verify(atLeast = 1) { RecordingMoves.cancel() }
        compose.runOnIdle { active.value = true }
        waitForWork { reads.get() > pausedReads && refreshes.get() > pausedRefreshes }
    }

    @Test fun oldProfileChoiceIsRejectedAndDisposedStorageModalHasNoActionSurface() {
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalScreenActive provides active.value, LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) RecordingStorageSettingsRow(isTablet = false)
        } } }
        waitForWork { reads.get() > 0 }
        compose.onNodeWithText("Save new recordings to").performClick()
        waitForChoice()
        val oldProfileChoice = queuedChoice()
        // Enter the real product callback before recomposition detaches the framework click node.
        compose.runOnIdle { profile.value = 2; oldProfileChoice() }
        compose.waitForIdle()
        verify(exactly = 0) { LiveTvPreferences.setRecordingStorageChoice(any()) }
        compose.onNodeWithText("Save new recordings to").performClick()
        waitForChoice()
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        compose.onNodeWithText("SD card").assertDoesNotExist()
        verify(exactly = 0) { LiveTvPreferences.setRecordingStorageChoice(any()) }
        assertEquals(0, refreshes.get())
    }

    @Test fun queuedMoveChoiceCannotStartForANewProfileOrAnInactiveRetainedTab() {
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalScreenActive provides active.value, LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) RecordingMoveAction(listOf(recording))
        } } }
        compose.onNodeWithText("Move to another location").performClick()
        waitForChoice()
        val oldProfileChoice = queuedChoice()
        compose.runOnIdle { profile.value = 2; oldProfileChoice() }
        compose.waitForIdle()
        verify(exactly = 0) { RecordingMoves.start(any(), any()) }
        compose.onNodeWithText("Move to another location").performClick()
        waitForChoice()
        compose.runOnIdle { active.value = false }
        compose.waitForIdle()
        compose.onNodeWithText("SD card").assertDoesNotExist()
        verify(exactly = 0) { RecordingMoves.start(any(), any()) }
        assertTrue(profile.value == 2)
    }
}
