package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.PrefValue
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.model.LiveTvSettings
import io.mockk.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.*

/** Actual recorder deletion/metadata paths on owned synthetic files; no source or device media. */
class RecordingRetentionStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var listed: MutableStateFlow<List<LiveTvRecording>>
    private lateinit var previous: List<LiveTvRecording>
    private lateinit var opened: MutableMap<String, Any>
    private lateinit var previousOpened: Map<String, Any>
    private lateinit var recording: LiveTvRecording
    private lateinit var info: File
    private lateinit var media: File
    private val device = MutableStateFlow<Map<String, PrefValue>>(emptyMap())
    private val playing = MutableStateFlow(0)
    private val offline = MutableStateFlow(OfflineRecordingState())
    private var policy = 3
    private val now get() = LiveTvClock.nowMs() + 60_000L

    @Before fun seedOwnedFilesAndOnlyMockPlatformBoundaries() {
        @Suppress("UNCHECKED_CAST")
        listed = field("_recordings") as MutableStateFlow<List<LiveTvRecording>>
        @Suppress("UNCHECKED_CAST")
        opened = field("retentionPlayback") as MutableMap<String, Any>
        previous = listed.value
        previousOpened = opened.toMap()
        opened.clear()
        val directory = temporary.newFolder("fixture")
        recording = LiveTvRecording("fixture", "channel", "Channel", null, "Show", startedAtMs = now - 10 * 86_400_000L,
            stopAtMs = now - 10 * 86_400_000L + 12_000, endedAtMs = now - 10 * 86_400_000L + 12_000,
            status = RecordingStatus.DONE, dir = directory.absolutePath, durationSec = 12.0)
        info = directory.resolve("info.json").apply { writeText(JsonObject(recording.toJson() + ("foreign" to JsonPrimitive("preserved"))).toString()) }
        media = directory.resolve(recording.fileName).apply { writeBytes(byteArrayOf(0x47, 1, 2, 3)) }
        listed.value = listOf(recording)
        device.value = mapOf(RecordingRetention.CONFIRMED_DAYS_KEY to PrefValue.Int(3))
        mockkObject(RecordingPlatform, LiveTvPreferences, VideoPlaying, OfflineRecordings, RecordingOptimization, NetworkLibrary)
        every { LiveTvPreferences.currentSettings() } answers { LiveTvSettings(recordingKeepDays = policy) }
        every { LiveTvPreferences.rawDevice } returns device
        every { VideoPlaying.open } returns playing
        every { OfflineRecordings.state } returns offline
        every { RecordingOptimization.busy } returns false
        every { RecordingOptimization.pending(any()) } returns false
        every { RecordingOptimization.forget(any()) } just Runs
        every { RecordingOptimization.playbackOpening() } just Runs
        every { NetworkLibrary.isNetwork(any()) } returns false
        every { RecordingPlatform.available } returns true
        every { RecordingPlatform.ownsRecordingDirectory(any(), any()) } answers {
            val directoryAt = File(firstArg<String>())
            directoryAt.isDirectory && directoryAt.name == secondArg<String>() &&
                directoryAt.parentFile.canonicalFile == temporary.root.canonicalFile &&
                directoryAt.canonicalFile == File(temporary.root.canonicalFile, secondArg<String>())
        }
        every { RecordingPlatform.readText(any()) } answers { File(firstArg<String>()).takeIf { it.isFile }?.readText() }
        every { RecordingPlatform.writeText(any(), any()) } answers { File(firstArg<String>()).writeText(secondArg()); Unit }
        every { RecordingPlatform.exists(any()) } answers { File(firstArg<String>()).exists() }
        every { RecordingPlatform.fileSize(any()) } answers { File(firstArg<String>()).takeIf { it.isFile }?.length() ?: 0L }
        every { RecordingPlatform.deleteDir(any()) } answers { File(firstArg<String>()).deleteRecursively(); Unit }
        every { RecordingPlatform.playUrl(any()) } answers { File(firstArg<String>()).toURI().toString() }
        every { RecordingPlatform.replaceText(any(), any(), any()) } answers {
            val target = File(firstArg<String>())
            check(target.readText() == secondArg<String>())
            val replacement = File.createTempFile("retention-test-", ".tmp", target.parentFile)
            try { replacement.writeText(thirdArg()); Files.move(replacement.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            finally { replacement.delete() }
            Unit
        }
    }

    @After fun restoreOnlyTheSyntheticStore() {
        listed.value = previous
        opened.clear(); opened.putAll(previousOpened)
        unmockkObject(RecordingPlatform, LiveTvPreferences, VideoPlaying, OfflineRecordings, RecordingOptimization, NetworkLibrary)
    }

    @Test fun localAuthorizationIsRequiredAndAChangedPolicyCannotReuseOldConsent() = runBlocking {
        device.value = emptyMap()
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        device.value = mapOf(RecordingRetention.CONFIRMED_DAYS_KEY to PrefValue.Int(3))
        policy = 7
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        policy = 0
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        assertTrue(media.isFile)
        verify(exactly = 0) { RecordingPlatform.deleteDir(any()) }
    }

    @Test fun keepForeverPersistsWithoutChangingMediaAndOnlyExplicitlyUnkeptOldMediaIsRemoved() = runBlocking {
        val bytes = media.readBytes()
        assertNull(LiveTvRecorder.setKeepForever(recording, true))
        val kept = listed.value.single()
        assertTrue(kept.keepForever)
        val raw = Json.parseToJsonElement(info.readText()).jsonObject
        assertEquals(JsonPrimitive("preserved"), raw["foreign"])
        assertContentEquals(bytes, media.readBytes())
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        assertNull(LiveTvRecorder.setKeepForever(kept, false))
        assertEquals(1, LiveTvRecorder.sweepRetention(now))
        assertFalse(info.parentFile.exists())
        assertTrue(listed.value.isEmpty())
    }

    @Test fun writeFailureOrStaleMediaIdentityNeverChangesTheKeepChoiceOrDeletesReplacementFiles() = runBlocking {
        val original = info.readText()
        every { RecordingPlatform.replaceText(any(), any(), any()) } throws IOException("Synthetic full storage")
        assertEquals("Synthetic full storage", LiveTvRecorder.setKeepForever(recording, true))
        assertEquals(original, info.readText())
        assertFalse(listed.value.single().keepForever)
        info.writeText(recording.copy(fileName = "replacement.mp4").toJson().toString())
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        assertTrue(media.isFile)
    }

    @Test fun activePlaybackOfflineDownloadsConversionAndPendingUploadsAlwaysPreserveOldMedia() = runBlocking {
        @Suppress("UNCHECKED_CAST")
        val writers = field("writers") as MutableSet<kotlinx.coroutines.Job>
        val finishingWriter = kotlinx.coroutines.Job()
        writers += finishingWriter
        try { assertEquals(0, LiveTvRecorder.sweepRetention(now)) }
        finally { writers.remove(finishingWriter); finishingWriter.cancel() }
        playing.value = 1
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        playing.value = 0
        offline.value = OfflineRecordingState(progress = mapOf(OfflineRecordingKey("Share", "other") to 0.5f))
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        offline.value = OfflineRecordingState()
        every { RecordingOptimization.busy } returns true
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        every { RecordingOptimization.busy } returns false
        val pending = info.parentFile.resolve(NetworkUploads.MARKER).apply { writeText("") }
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        pending.delete()
        every { RecordingOptimization.pending(any()) } returns true
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        every { RecordingOptimization.pending(any()) } returns false
        info.parentFile.resolve("hevc.transaction.json").writeText("interrupted transaction")
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        verify(exactly = 0) { RecordingPlatform.deleteDir(any()) }
    }

    @Test fun openedAndUnknownPlaybackStaysProtectedAndOnlyTheMatchingUrlCanConfirmCompletion() = runBlocking {
        assertFailsWith<IllegalStateException> { LiveTvRecorder.playUrl(recording.copy(startedAtMs = recording.startedAtMs + 1)) }
        val url = LiveTvRecorder.playUrl(recording)
        val marker = info.parentFile.resolve(RecordingRetention.PLAYBACK_FILE)
        assertTrue(RecordingRetention.protectsPlayback(recording, marker.readText()))
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        LiveTvRecorder.noteRetentionPlayback("recording:${recording.id}", "http://other-share/same-id", 12_000, 12_000, true)?.join()
        assertTrue(RecordingRetention.protectsPlayback(recording, marker.readText()))
        LiveTvRecorder.noteRetentionPlayback("recording:${recording.id}", url, 12_000, 12_000, true)?.join()
        assertFalse(RecordingRetention.protectsPlayback(recording, marker.readText()))
        assertEquals(1, LiveTvRecorder.sweepRetention(now))
    }

    @Test fun policyIsRecheckedAfterWaitingForPublicationAndSharedOrUnreadableMarkersAreNotDeleted() = runBlocking {
        val mutex = NetworkUploads.javaClass.getDeclaredField("lock").apply { isAccessible = true }.get(NetworkUploads) as Mutex
        val entered = CompletableDeferred<Unit>()
        every { RecordingPlatform.available } answers { entered.complete(Unit); true }
        mutex.lock()
        val sweep = async { LiveTvRecorder.sweepRetention(now) }
        try {
            entered.await()
            device.value = emptyMap()
        } finally { mutex.unlock() }
        assertEquals(0, sweep.await())
        device.value = mapOf(RecordingRetention.CONFIRMED_DAYS_KEY to PrefValue.Int(3))
        every { RecordingPlatform.ownsRecordingDirectory(any(), any()) } returns false
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        every { RecordingPlatform.ownsRecordingDirectory(any(), any()) } returns true
        val marker = info.parentFile.resolve(RecordingRetention.PLAYBACK_FILE).apply { writeText("unreadable") }
        every { RecordingPlatform.readText(marker.absolutePath) } returns null
        assertEquals(0, LiveTvRecorder.sweepRetention(now))
        assertTrue(media.isFile)
    }

    private fun field(name: String): Any = LiveTvRecorder.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(LiveTvRecorder)
}
