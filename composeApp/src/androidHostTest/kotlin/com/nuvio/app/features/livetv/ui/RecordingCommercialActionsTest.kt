package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.record.*
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileState
import com.nuvio.app.features.profiles.NuvioProfile
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingCommercialActionsTest {
    @get:Rule val compose = createComposeRule()
    private val profile = MutableStateFlow(1)
    private val profileState = MutableStateFlow(ProfileState(isLoaded = true,
        activeProfile = NuvioProfile(id = "profile-a", userId = "account-a")))
    private val rec = LiveTvRecording("id", "ch", "Channel", null, "Show", startedAtMs = 1, stopAtMs = 100_001,
        dir = "/owned/id", durationSec = 100.0, status = RecordingStatus.DONE)
    private val recordings = MutableStateFlow(listOf(rec))
    private var accepted = 0
    private val mounted = mutableStateOf(true)
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }
    @Before fun setup() {
        mockkObject(LiveTvPreferences, ProfileRepository, LiveTvRecorder, RecordingCommercialDetection, RecordingCommercialPlatform)
        every { LiveTvPreferences.activeProfile } returns profile
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { ProfileRepository.state } returns profileState
        every { LiveTvRecorder.recordings } returns recordings
        every { RecordingCommercialPlatform.available() } returns true
        every { RecordingCommercialPlatform.supports(rec) } returns true
        every { RecordingCommercialDetection.state } returns MutableStateFlow(RecordingCommercialWorkState())
        every { RecordingCommercialDetection.pending } returns MutableStateFlow(emptySet())
        every { RecordingCommercialDetection.request(rec, any(), any()) } returns null
    }
    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }; compose.waitForIdle()
        unmockkObject(LiveTvPreferences, ProfileRepository, LiveTvRecorder, RecordingCommercialDetection, RecordingCommercialPlatform)
    }
    private fun show() {
        compose.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) {
            NuvioTheme { Column { if (mounted.value) RecordingCommercialActions(rec) { accepted++ } } }
        } }
        compose.waitForIdle()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Find commercials").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click() = compose.onNodeWithText("Find commercials").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
    @Test fun openingIsPassiveAndAnExplicitNativeActionQueuesOnlyItsCapturedProfile() {
        show()
        verify(exactly = 0) { RecordingCommercialDetection.request(any(), any(), any()) }
        compose.onNodeWithText("Find commercials").performClick()
        verify(exactly = 1) { RecordingCommercialDetection.request(rec, 1, profileState.value) }
        assertEquals(1, accepted)
    }
    @Test fun queuedNativeActionCannotAdoptANewProfileInTheSameUiTurn() {
        show(); val old = click()
        compose.runOnIdle { profile.value = 2; old() }
        verify(exactly = 0) { RecordingCommercialDetection.request(any(), any(), any()) }
        assertEquals(0, accepted)
    }
    @Test fun backgroundingRevokesTheStillAttachedActionBeforeItCanCreateWork() {
        show(); val old = click()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED; old() }
        verify(exactly = 0) { RecordingCommercialDetection.request(any(), any(), any()) }
    }
    @Test fun mediaReplacementRevokesTheOldActionWithoutChangingOrdinaryRecordingActions() {
        show(); val old = click()
        compose.runOnIdle { recordings.value = listOf(rec.copy(fileName = "hevc-new.mp4")); old() }
        verify(exactly = 0) { RecordingCommercialDetection.request(any(), any(), any()) }
        assertEquals(0, accepted)
    }
    @Test fun accountAwayAndBackWithTheSameNumericProfileCannotAdoptTheOldNativeCommand() {
        show(); val old = click()
        val original = profileState.value
        compose.runOnIdle {
            profileState.value = original.copy(activeProfile = NuvioProfile(id = "profile-b", userId = "account-b"))
            profileState.value = original.copy()
            old()
        }
        verify(exactly = 0) { RecordingCommercialDetection.request(any(), any(), any()) }
        assertEquals(0, accepted)
    }
}
