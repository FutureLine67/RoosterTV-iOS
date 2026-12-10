package com.nuvio.app.features.player

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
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
import com.nuvio.app.features.livetv.player.LiveTvPlayback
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingCommercialPlayerRuntimeTest {
    @get:Rule val compose = createComposeRule()
    private val mounted = mutableStateOf(true)
    private val profile = MutableStateFlow(1)
    private val profileState = MutableStateFlow(ProfileState(isLoaded = true,
        activeProfile = NuvioProfile(id = "profile-a", userId = "account-a")))
    private val options = MutableStateFlow(RecordingCommercialOptions(showSkip = true))
    private var freshOverride: RecordingCommercialOptions? = null
    private val position = AtomicLong(6_000)
    private val observedPosition = AtomicLong(-1)
    private val nativePlaying = AtomicBoolean(true)
    private val seeks = CopyOnWriteArrayList<Long>()
    private val controller = mockk<PlayerEngineController>(relaxed = true)
    private val rec = LiveTvRecording("id", "ch", "Channel", null, "Show", startedAtMs = 1, stopAtMs = 100_001,
        dir = "/owned/id", durationSec = 100.0, status = RecordingStatus.DONE)
    private val lifecycleOwner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }
    private lateinit var runtime: PlayerScreenRuntime
    @Before fun setup() {
        mockkObject(LiveTvPreferences, LiveTvRecorder, LiveTvPlayback, ProfileRepository, RecordingCommercialDetection, RecordingCommercialPlatform)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.currentSettings() } answers {
            val value = freshOverride ?: options.value
            LiveTvSettings(showCommercialSkip = value.showSkip, autoSkipCommercials = value.autoSkip, detectCommercials = value.detectNew)
        }
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { ProfileRepository.state } returns profileState
        every { RecordingCommercialDetection.options } returns options
        every { LiveTvRecorder.openedRecording(any(), any()) } answers {
            if (firstArg<String?>() == "recording:id" && secondArg<String>() == URL) rec else null
        }
        every { LiveTvPlayback.isRecording(URL) } returns true
        coEvery { RecordingCommercialPlatform.markers(rec, any()) } returns listOf(CommercialBreak(5000, 15_000), CommercialBreak(25_000, 35_000))
        every { controller.currentSeekPositionMs(any()) } answers {
            if (firstArg<Boolean>() && !nativePlaying.get()) null else position.get().also { observedPosition.set(it) }
        }
        every { controller.seekTo(any()) } answers { seeks += firstArg<Long>(); Unit }
        runtime = PlayerScreenRuntime(args()).apply {
            playerController = controller; playerControllerSourceUrl = URL
            initialLoadCompleted = true; initialSeekApplied = true
            playbackSnapshot = snapshot()
            playbackSnapshotKey = activePlaybackKey
        }
    }
    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        unmockkObject(LiveTvPreferences, LiveTvRecorder, LiveTvPlayback, ProfileRepository, RecordingCommercialDetection, RecordingCommercialPlatform)
    }
    private fun show() {
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner, LocalScreenActive provides true) {
                NuvioTheme { if (mounted.value) {
                    runtime.RememberRecordingCommercials()
                    Box { RecordingCommercialSkipOverlay(runtime) }
                } }
            }
        }
        compose.waitForIdle()
    }
    private fun shown() {
        compose.waitUntil(3_000) { runtime.recordingCommercials?.shown != null }
        compose.onNodeWithText("Skip commercial").assertExists()
    }
    @Test fun actualTouchActionUsesFreshEnginePositionRatherThanAnOldSnapshotOrButtonInterval() {
        show(); shown()
        val click = compose.onNodeWithText("Skip commercial").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { position.set(26_000); click() }
        assertTrue(seeks.isEmpty())
        compose.runOnIdle { position.set(6_100); click() }
        assertEquals(listOf(15_000L), seeks.toList())
        coVerify(exactly = 1) { RecordingCommercialPlatform.markers(rec, any()) }
    }
    @Test fun capturedProfileAndLifecycleGuardsRejectQueuedActionsBeforeWidgetRemoval() {
        show(); shown()
        val click = compose.onNodeWithText("Skip commercial").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            runtime.args = runtime.args.copy(profileId = 2); profile.value = 2; click()
        }
        assertTrue(seeks.isEmpty())
        compose.runOnIdle {
            runtime.args = runtime.args.copy(profileId = 1); profile.value = 1
            lifecycleOwner.registry.currentState = Lifecycle.State.CREATED
            runtime.recordingCommercials?.let { runtime.skipRecordingCommercial(it, CommercialBreak(5000, 15_000)) }
        }
        assertTrue(seeks.isEmpty())
    }
    @Test fun actualUiDisposalInvalidatesTheOwnedActionEvenWhenSourceAndControllerStillMatch() {
        show(); shown()
        val owner = runtime.recordingCommercials!!
        val shown = owner.shown!!
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        compose.runOnIdle { runtime.skipRecordingCommercial(owner, shown) }
        assertTrue(seeks.isEmpty())
    }
    @Test fun sameNumericProfileAccountAwayAndBackCannotResurrectAQueuedSkip() {
        show(); shown()
        val old = compose.onNodeWithText("Skip commercial").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val original = profileState.value
        compose.runOnIdle {
            profileState.value = original.copy(activeProfile = NuvioProfile(id = "profile-b", userId = "account-b"))
            profileState.value = original.copy()
            old()
        }
        assertTrue(seeks.isEmpty())
    }
    @Test fun directPrivateChoiceRevocationBlocksAQueuedManualAndAutomaticActionBeforeCollectorDelivery() {
        show(); shown()
        val old = compose.onNodeWithText("Skip commercial").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            freshOverride = RecordingCommercialOptions()
            old() // The visible options flow still says manual skip is enabled.
            options.value = RecordingCommercialOptions(showSkip = true, autoSkip = true)
            runtime.playbackSnapshot = snapshot(6_100)
        }
        compose.waitForIdle()
        assertTrue(seeks.isEmpty())
    }
    @Test fun unsupportedNativePositionCapabilityAndDefaultOffChoicesPerformNoMarkerIo() {
        options.value = RecordingCommercialOptions()
        every { controller.currentSeekPositionMs(any()) } returns null
        show()
        compose.onNodeWithText("Skip commercial").assertDoesNotExist()
        coVerify(exactly = 0) { RecordingCommercialPlatform.markers(any(), any()) }
        compose.runOnIdle { options.value = RecordingCommercialOptions(showSkip = true, autoSkip = true) }
        compose.waitForIdle()
        coVerify(exactly = 0) { RecordingCommercialPlatform.markers(any(), any()) }
        assertTrue(seeks.isEmpty())
    }
    @Test fun automaticSkipIsOncePerActualViewingAndDoesNotClaimWhileResumeIsPending() {
        options.value = RecordingCommercialOptions(autoSkip = true)
        runtime.activeInitialPositionMs = 28_000
        show()
        compose.waitUntil(3_000) { runtime.recordingCommercials?.loaded == true }
        assertTrue(seeks.isEmpty())
        compose.runOnIdle {
            position.set(28_000); runtime.playbackSnapshot = snapshot(28_000)
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        compose.waitUntil(3_000) { seeks.size == 1 }
        compose.runOnIdle {
            position.set(28_100); runtime.playbackSnapshot = snapshot(28_100)
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        assertEquals(28_100L, observedPosition.get(), "The observer consumed the second native position before the once-per-view assertion")
        assertEquals(listOf(35_000L), seeks.toList())
        coVerify(exactly = 1) { RecordingCommercialPlatform.markers(rec, any()) }
    }
    @Test fun anOldPlayingSnapshotCannotAutomaticallySkipWhileNativeIsAlreadyPaused() {
        options.value = RecordingCommercialOptions(autoSkip = true)
        nativePlaying.set(false) // The existing asynchronous snapshot deliberately still says playing.
        show()
        compose.waitUntil(3_000) { runtime.recordingCommercials?.loaded == true }
        compose.waitForIdle()
        assertTrue(seeks.isEmpty())
        compose.runOnIdle {
            nativePlaying.set(true); position.set(6_100); runtime.playbackSnapshot = snapshot(6_100)
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        compose.waitUntil(3_000) { seeks.size == 1 }
        assertEquals(listOf(15_000L), seeks.toList())
        coVerify(exactly = 1) { RecordingCommercialPlatform.markers(rec, any()) }
    }
    private fun snapshot(position: Long = 6_000) = PlayerPlaybackSnapshot(isPlaying = true, isLoading = false,
        isSeekable = true, durationMs = 100_000, positionMs = position)
    private fun args() = PlayerScreenArgs(profileId = 1, title = "Show", sourceUrl = URL, sourceAudioUrl = null,
        sourceHeaders = emptyMap(), sourceResponseHeaders = emptyMap(), streamType = null, providerName = "Live TV",
        streamTitle = "Show", streamSubtitle = null, initialBingeGroup = null, pauseDescription = null, onBack = {},
        onOpenInExternalPlayer = null, onOpenExternalUrl = null, modifier = Modifier, logo = null, poster = null,
        background = null, seasonNumber = null, episodeNumber = null, episodeTitle = null, episodeThumbnail = null,
        contentType = "livetv", videoId = "recording:id", parentMetaId = "recording:id", parentMetaType = "livetv",
        providerAddonId = "livetv", torrentInfoHash = null, torrentFileIdx = null, torrentFilename = null,
        torrentTrackers = emptyList(), initialPositionMs = 0, initialProgressFraction = null)
    companion object { private const val URL = "file:///owned/id/recording.ts" }
}
