package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.data.parseObject
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.justRun
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertNotNull

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class RecordingMovesAdmissionTest {
    private val profile = MutableStateFlow(1)
    private val generation = MutableStateFlow(1L)
    private val auth = MutableStateFlow<AuthState>(AuthState.Loading)
    private val foreground = MutableStateFlow(true)
    private val playing = MutableStateFlow(0)
    private val writers = MutableStateFlow(0)
    private var recording = false
    private var converting = false
    private var uploading = false
    private val item = LiveTvRecording.fromJson(parseObject("""{"id":"rec1","title":"Recording","status":"DONE","startedAtMs":1}"""), "/owned/rec1")!!

    @Before fun setup() {
        mockkObject(LiveTvPreferences, ProfileRepository, AuthRepository, VideoPlaying, LiveTvRecorder, RecordingOptimization,
            RecordingOptimizationPlatform, NetworkUploads, RecordingPlatform, RecordingNotices)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.activeProfileGeneration } answers { generation.value }
        every { AuthRepository.state } returns auth
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { VideoPlaying.open } returns playing
        every { RecordingOptimizationPlatform.foreground } returns foreground
        every { LiveTvRecorder.anyRecording() } answers { recording }
        every { LiveTvRecorder.writerCount } returns writers
        every { LiveTvRecorder.recordings } returns MutableStateFlow(listOf(item))
        every { LiveTvRecorder.refreshStorage() } returns Job().apply { complete() }
        every { RecordingOptimization.busy } answers { converting }
        every { NetworkUploads.busy } answers { uploading }
        every { NetworkUploads.isPending(any()) } returns false
        every { RecordingPlatform.ownsRecordingDirectory(any(), any()) } returns true
        justRun { NetworkUploads.kick(any()) }
        justRun { RecordingNotices.show(any()) }
    }
    @After fun cleanup() = runBlocking {
        RecordingMoves.cancel()
        withTimeout(5000) { while (RecordingMoves.busy) delay(5) }
        unmockkObject(RecordingNotices, RecordingPlatform, NetworkUploads, RecordingOptimizationPlatform,
            RecordingOptimization, LiveTvRecorder, VideoPlaying, ProfileRepository, AuthRepository, LiveTvPreferences)
    }

    @Test fun `playback background recording writers conversion and upload deny a new move`() {
        coEvery { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) } throws IllegalStateException("Must not copy")
        playing.value = 1; assertNotNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234")); playing.value = 0
        foreground.value = false; assertNotNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234")); foreground.value = true
        recording = true; assertNotNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234")); recording = false
        writers.value = 1; assertNotNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234")); writers.value = 0
        converting = true; assertNotNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234")); converting = false
        uploading = true; assertNotNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234"))
        coVerify(exactly = 0) { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) }
    }

    @Test fun `profile change revokes an active move before publication and prevents a second owner`() = runBlocking(Dispatchers.Default) {
        val entered = CompletableDeferred<Unit>()
        val revoked = CompletableDeferred<Unit>()
        coEvery { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) } coAnswers {
            val current = thirdArg<() -> Boolean>()
            entered.complete(Unit)
            while (current()) delay(5)
            revoked.complete(Unit)
            error("Permission changed")
        }
        assertNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234"))
        withTimeout(5000) { entered.await() }
        assertNotNull(RecordingMoves.start(listOf(item), ""))
        profile.value = 2
        withTimeout(5000) { revoked.await(); while (RecordingMoves.busy) delay(5) }
        coVerify(exactly = 1) { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) }
    }

    @Test fun `an away and back profile generation revokes the same numeric profile owner`() = runBlocking(Dispatchers.Default) {
        withHeldMove { current ->
            assertTrue(current())
            // The StateFlow may conflate a rapid 1->2->1; the synchronous generation cannot.
            generation.value += 2
            assertEquals(1, profile.value)
            assertFalse(current())
        }
    }

    @Test fun `same user metadata refresh retains a move but an actual account change revokes it`() = runBlocking(Dispatchers.Default) {
        auth.value = AuthState.Authenticated("owner", null, true)
        withHeldMove { current ->
            auth.value = AuthState.Authenticated("owner", "updated@example.invalid", true)
            assertTrue(current())
            auth.value = AuthState.Authenticated("different-owner", null, true)
            assertFalse(current())
        }
    }

    @Test fun `a document delete reservation blocks moves until its one idempotent retirement`() = runBlocking(Dispatchers.Default) {
        val retire = assertNotNull(RecordingMoves.reserveDocumentDelete())
        try {
            assertNotNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234"))
            coVerify(exactly = 0) { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) }
        } finally { retire(); retire() }
        withHeldMove { current -> assertTrue(current()) } // no sign-in is required for local usage
    }

    private suspend fun withHeldMove(block: (current: () -> Boolean) -> Unit) {
        val entered = CompletableDeferred<() -> Boolean>()
        val release = CompletableDeferred<Unit>()
        coEvery { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) } coAnswers {
            entered.complete(thirdArg<() -> Boolean>())
            release.await()
            error("Controlled move stopped before publication")
        }
        try {
            assertNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234"))
            val current = withTimeout(5000) { entered.await() }
            block(current)
        } finally {
            release.complete(Unit)
            withTimeout(5000) { while (RecordingMoves.busy) delay(5) }
        }
    }

    @Test fun `a queued conversion cannot reuse its old directory snapshot after a move`() {
        val stateField = RecordingOptimization::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val states = stateField.get(RecordingOptimization) as MutableStateFlow<Map<String, RecordingOptimizationState>>
        val old = states.value
        val recordings = MutableStateFlow(listOf(item))
        every { LiveTvRecorder.recordings } returns recordings
        try {
            states.value = mapOf(item.id to RecordingOptimizationState("PENDING"))
            assertTrue(RecordingOptimization.pending(item))
            val moved = item.copy(dir = "/usb/rec1")
            recordings.value = listOf(moved)
            assertFalse("Old queued work must not recreate the removed source folder", RecordingOptimization.pending(item))
            assertTrue(RecordingOptimization.pending(moved))
        } finally { states.value = old }
    }

    @Test fun `manual delete during accepted publication is rejected before list mutation or queued deletion`() = runBlocking(Dispatchers.Default) {
        withActualRecordingState { records ->
            val published = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            coEvery { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) } coAnswers {
                assertTrue(arg<(String) -> Boolean>(4)("/external/rec1"))
                published.complete(Unit); finish.await()
                RecordingMoveResult("/external/rec1", false)
            }
            try {
                assertNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234"))
                withTimeout(5000) { published.await() }
                LiveTvRecorder.delete(item.id)
                assertEquals("/external/rec1", records.value.single().dir)
                verify(exactly = 1) { RecordingNotices.show("Stop moving recordings before deleting") }
                verify(exactly = 0) { RecordingPlatform.deleteDir(any()) }
            } finally { finish.complete(Unit) }
        }
    }

    @Test fun `failed destination proof restores exact published selection to intact original`() = runBlocking(Dispatchers.Default) {
        withActualRecordingState { records ->
            coEvery { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) } coAnswers {
                assertTrue(arg<(String) -> Boolean>(4)("/external/rec1"))
                assertEquals("/external/rec1", records.value.single().dir)
                RecordingMoveResult("/external/rec1", false, restoreSource = true)
            }
            assertNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234"))
            withTimeout(5000) { while (RecordingMoves.busy) delay(5) }
            assertEquals(item, records.value.single())
        }
    }

    @Test fun `failed source deletion never selects a possibly partially removed source`() = runBlocking(Dispatchers.Default) {
        withActualRecordingState { records ->
            coEvery { RecordingPlatform.moveRecording(any(), any(), any(), any(), any()) } coAnswers {
                assertTrue(arg<(String) -> Boolean>(4)("/external/rec1"))
                RecordingMoveResult("/external/rec1", false, restoreSource = false)
            }
            assertNull(RecordingMoves.start(listOf(item), "app-volume:ABCD-1234"))
            withTimeout(5000) { while (RecordingMoves.busy) delay(5) }
            assertEquals("/external/rec1", records.value.single().dir)
        }
    }

    private suspend fun withActualRecordingState(block: suspend (MutableStateFlow<List<LiveTvRecording>>) -> Unit) {
        val field = LiveTvRecorder::class.java.getDeclaredField("_recordings").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val records = field.get(LiveTvRecorder) as MutableStateFlow<List<LiveTvRecording>>
        val before = records.value
        every { LiveTvRecorder.recordings } returns records
        records.value = listOf(item)
        try { block(records) }
        finally {
            withTimeout(5000) { while (RecordingMoves.busy) delay(5) }
            records.value = before
        }
    }
}
