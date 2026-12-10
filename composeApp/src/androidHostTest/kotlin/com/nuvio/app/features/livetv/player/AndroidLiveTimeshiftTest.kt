package com.nuvio.app.features.livetv.player

import android.app.Application
import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.DrmInfo
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.sports.probe.LiveChannelProbeLease
import com.nuvio.app.features.livetv.sports.probe.LiveChannelProbeOwner
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidLiveTimeshiftTest {
    @get:Rule val temporary = TemporaryFolder()
    private val profile = MutableStateFlow(1)
    private val settings = MutableStateFlow(LiveTvSettings(timeshiftEnabled = false, rewindAlways = false, catchupCache = false))
    private val owners = ArrayList<AndroidLiveTimeshift>()
    private val liveReaders = CopyOnWriteArrayList<Job>()
    private val liveReaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = LiveChannel("fixture", "provider", "Provider", "Channel", null, null, null, "group", "Group", 1, URL)
    private lateinit var cache: File
    private var catchup = false

    @Before fun setup() {
        cache = temporary.newFolder()
        mockkObject(LiveTvPreferences, LiveTvPlayback)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.settings } returns settings
        every { LiveTvPlayback.bufferChannel(URL) } returns channel
        every { LiveTvPlayback.isCatchup(URL) } answers { catchup }
    }
    @After fun cleanup() {
        owners.forEach { it.release() }
        waitUntil { File(cache, "live-timeshift").listFiles().orEmpty().isEmpty() }
        runBlocking { withTimeout(5_000) { liveReaders.joinAll() } }
        liveReaderScope.cancel()
        unmockkObject(LiveTvPreferences, LiveTvPlayback)
    }

    @Test fun `default off prepare and pause perform no cache IO or provider requests`() {
        val fixture = owner()
        fixture.owner.prepare(item(), null, true)
        fixture.owner.pause()
        assertEquals(1, fixture.direct.get())
        assertEquals(0, fixture.transport.opens.get())
        assertNull(fixture.owner.state())
        assertFalse(File(cache, "live-timeshift").exists())
    }

    @Test fun `default off native HLS DVR seeks fall through while an unseekable live source has no fabricated seek`() {
        val fixture = owner()
        every { fixture.player.isCurrentMediaItemSeekable } returns true
        fixture.owner.prepare(MediaItem.Builder().setUri(URL).setMimeType(MimeTypes.APPLICATION_M3U8).build(), null, true)
        assertNull(fixture.owner.state())
        assertFalse("Controller and Now Playing must forward this seek to the native HLS timeline", fixture.owner.seekTo(8_000))
        assertEquals(0, fixture.transport.opens.get())
        assertFalse(File(cache, "live-timeshift").exists())
        every { fixture.player.isCurrentMediaItemSeekable } returns false
        assertTrue(fixture.owner.seekTo(8_000))
    }

    @Test fun `pause only captures on pause and go live drops the cache before direct playback`() {
        settings.value = settings.value.copy(timeshiftEnabled = true)
        val fixture = owner()
        fixture.owner.prepare(item(), null, true)
        assertEquals(0, fixture.transport.opens.get())
        fixture.owner.pause()
        waitUntil { fixture.owner.state()?.canGoLive == true }
        assertTrue(fixture.owner.snapshot(PlayerPlaybackSnapshot(durationMs = 18000)).isSeekable)
        fixture.owner.play(); fixture.owner.pause()
        assertTrue(fixture.owner.retry())
        assertEquals(1, fixture.transport.opens.get())
        assertTrue(fixture.owner.goLive())
        waitUntil { fixture.owner.state() == null && fixture.direct.get() == 2 }
        assertEquals(0, fixture.transport.active.get())
    }

    @Test fun `rewind starts at tune with one reader and background cancels before a fresh window`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner()
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.owner.state()?.canSeek == true }
        val old = fixture.local.last()
        assertEquals(0, fixture.direct.get())
        fixture.owner.setForeground(false, false)
        waitUntil { fixture.owner.state() == null && fixture.transport.active.get() == 0 && !old.parentFile.exists() }
        assertEquals(0, fixture.direct.get())
        fixture.owner.setForeground(true, true)
        waitUntil { fixture.local.size == 2 }
        assertNotEquals(old.parentFile, fixture.local.last().parentFile)
        assertEquals(1, fixture.transport.active.get())
    }

    @Test fun `inactive background defers native prepare while active background playback can continue`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val inactive = owner()
        inactive.owner.prepare(item(), null, true)
        waitUntil { inactive.owner.state()?.canSeek == true }
        inactive.owner.setForeground(false, false)
        waitUntil { inactive.owner.state() == null && inactive.transport.active.get() == 0 }
        assertEquals("No new native source or prebuffer while inactive", 0, inactive.direct.get())
        verify(exactly = 1) { inactive.player.prepare() } // Only the foreground local publication.
        inactive.owner.play() // Explicit Now Playing/PiP resume can use the native source.
        assertEquals(1, inactive.direct.get())
        verify(exactly = 2) { inactive.player.prepare() }

        val active = owner()
        active.owner.prepare(item(), null, true)
        waitUntil { active.owner.state()?.canSeek == true }
        active.owner.setForeground(false, true)
        waitUntil { active.owner.state() == null && active.direct.get() == 1 }
        assertEquals(0, active.transport.active.get())
    }

    @Test fun `profile change closes a blocked provider read removes its cache and never restores old source`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner()
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.owner.state()?.canSeek == true }
        val old = fixture.local.single()
        profile.value = 2
        waitUntil { fixture.transport.active.get() == 0 && !old.parentFile.exists() }
        assertEquals(0, fixture.direct.get())
        assertNull(fixture.owner.state())
    }

    @Test fun `TS catchup cache is independent of pause and rewind and ends normally`() {
        catchup = true
        settings.value = settings.value.copy(catchupCache = true)
        val fixture = owner(continuous = false, finite = true)
        fixture.owner.prepare(item(), null, true)
        // NIO preserves Android's open-file replacement sharing on the Windows host. Keep the
        // read strict: a missing/partial playlist or retired cache still fails this assertion.
        waitUntil { fixture.owner.state()?.canSeek == true && java.nio.file.Files.readString(fixture.local.single().toPath()).contains("#EXT-X-ENDLIST") }
        assertFalse(fixture.owner.state()!!.canGoLive)
        assertEquals(0, fixture.direct.get())
        assertEquals(1, fixture.transport.opens.get())
        assertEquals(0, fixture.transport.active.get())
    }

    @Test fun `local playback failure retires its reader before native fallback without cache retries`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner()
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.owner.state()?.canSeek == true }
        assertTrue(fixture.owner.recoverLocalFailure())
        waitUntil { fixture.owner.state() == null && fixture.direct.get() == 1 }
        assertEquals(0, fixture.transport.active.get())
        fixture.owner.pause()
        assertEquals(1, fixture.transport.opens.get())
        assertFalse(fixture.owner.recoverLocalFailure())
    }

    @Test fun `release cancellation deletes its owned cache after retiring state on the main dispatcher`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner()
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.owner.state()?.canSeek == true }
        val owned = fixture.local.single().parentFile
        val unrelated = File(cache, "unrelated-recording").apply { mkdir(); File(this, "keep").writeText("keep") }
        fixture.owner.release()
        waitUntil("Release did not retire the player/provider state") { fixture.owner.state() == null && fixture.transport.active.get() == 0 }
        waitUntil("Cancelled release skipped its owned cache deletion after the Main dispatcher hop") { !owned.exists() }
        assertEquals(0, fixture.direct.get())
        assertEquals("keep", File(unrelated, "keep").readText())
    }

    @Test fun `cancelling capture while a prior check retires clears ownership before any provider read`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val entered = CountDownLatch(1)
        val retiring = CountDownLatch(1)
        val permitRetirement = CountDownLatch(1)
        val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val probe = probeScope.launch {
            LiveChannelProbeLease.check(LiveChannelProbeOwner.Guide("station", 1, 1), { true }) {
                entered.countDown()
                try { awaitCancellation() } finally {
                    withContext(NonCancellable) {
                        retiring.countDown()
                        check(permitRetirement.await(5, TimeUnit.SECONDS))
                    }
                }
            }
        }
        val fixture = owner()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            fixture.owner.prepare(item(), null, true)
            waitUntil { retiring.count == 0L && LiveChannelProbeLease.mediaBusy }
            assertNotNull(fixture.owner.state())
            fixture.owner.setForeground(false, false)
            waitUntil { fixture.owner.state() == null && !LiveChannelProbeLease.mediaBusy }
            assertEquals(0, fixture.transport.opens.get())
            assertEquals(0, fixture.direct.get())
            assertTrue(File(cache, "live-timeshift").listFiles().orEmpty().isEmpty())
            permitRetirement.countDown()
            runBlocking { withTimeout(5_000) { probe.join() } }
            settings.value = settings.value.copy(timeshiftEnabled = false, rewindAlways = false)
            fixture.owner.setForeground(true, true)
            assertEquals("Retirement must not leave capture stuck", 1, fixture.direct.get())
        } finally {
            permitRetirement.countDown()
            runBlocking { withTimeout(5_000) { probe.join() } }
            probeScope.cancel()
        }
    }

    @Test fun `DRM DASH and resumed catchup keep native playback without a fabricated buffer`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true, catchupCache = true)
        every { LiveTvPlayback.bufferChannel(URL) } returns channel.copy(drm = DrmInfo("widevine", "fixture"))
        val protected = owner()
        protected.owner.prepare(item(), null, true)
        protected.owner.pause()
        assertEquals(1, protected.direct.get()); assertNull(protected.owner.state())
        every { LiveTvPlayback.bufferChannel(URL) } returns channel
        val dash = owner()
        dash.owner.prepare(MediaItem.Builder().setUri(URL).setMimeType(MimeTypes.APPLICATION_MPD).build(), null, true)
        assertEquals(1, dash.direct.get()); assertNull(dash.owner.state())
        catchup = true
        val resumed = owner(continuous = false)
        resumed.owner.prepare(item(), 60_000, true)
        assertEquals(1, resumed.direct.get()); assertNull(resumed.owner.state())
        assertEquals(0, protected.transport.opens.get() + dash.transport.opens.get() + resumed.transport.opens.get())
    }

    @Test fun `fast TS shows protected forward bytes before history and pause seek go live retain one open`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner(fast = true)
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.liveBytes.get() > 0 && fixture.owner.state()?.canSeek == true }
        assertEquals(1, fixture.live.get()); assertTrue(fixture.local.isEmpty())
        assertNull("The fixture models a healthy forward decoder", fixture.player.playerError)
        fixture.owner.pause(); fixture.owner.play()
        assertTrue(fixture.local.isEmpty())
        assertTrue(fixture.owner.seekTo(1_000))
        assertEquals(1, fixture.local.size)
        assertTrue(fixture.owner.goLive())
        assertEquals(1, fixture.transport.opens.get()); assertEquals(0, fixture.direct.get())
    }

    @Test fun `fast background retirement closes its reader before a fresh foreground capture`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner(fast = true)
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.liveBytes.get() > 0 }
        fixture.owner.setForeground(false, false)
        waitUntil { fixture.owner.state() == null && fixture.transport.active.get() == 0 }
        fixture.owner.setForeground(true, true)
        waitUntil { fixture.live.get() == 2 && fixture.transport.opens.get() == 2 }
        assertEquals(1, fixture.transport.active.get())
    }

    @Test fun `fast release before its decoder attaches never opens the provider`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner(fast = true, attachLive = false)
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.live.get() == 1 }
        fixture.owner.release()
        waitUntil { fixture.owner.state() == null }
        assertEquals(0, fixture.transport.opens.get()); assertEquals(0, fixture.direct.get())
    }

    @Test fun `fast profile change retires forward and history readers without opening the next profile`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner(fast = true)
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.liveBytes.get() > 0 }
        profile.value = 2
        waitUntil { fixture.owner.state() == null && fixture.transport.active.get() == 0 }
        fixture.owner.play()
        assertEquals(1, fixture.transport.opens.get()); assertEquals(0, fixture.direct.get())
    }

    @Test fun `fast reader that can no longer resume switches to verified history without another provider open`() {
        settings.value = settings.value.copy(timeshiftEnabled = true, rewindAlways = true)
        val fixture = owner(fast = true)
        fixture.owner.prepare(item(), null, true)
        waitUntil { fixture.liveBytes.get() > 0 && fixture.owner.state()?.canSeek == true }
        fixture.owner.pause()
        every { fixture.player.playbackState } returns androidx.media3.common.Player.STATE_ENDED
        fixture.owner.play()
        waitUntil { fixture.local.size == 1 }
        assertTrue(fixture.owner.goLive())
        assertEquals(1, fixture.transport.opens.get()); assertEquals(0, fixture.direct.get())
    }

    private data class Fixture(val owner: AndroidLiveTimeshift, val transport: Transport, val direct: AtomicInteger,
        val local: CopyOnWriteArrayList<File>, val player: ExoPlayer, val live: AtomicInteger, val liveBytes: AtomicInteger)
    private fun owner(continuous: Boolean = true, finite: Boolean = false, fast: Boolean = false, attachLive: Boolean = true): Fixture {
        val app = RuntimeEnvironment.getApplication()
        val context = object : ContextWrapper(app) { override fun getCacheDir(): File = cache }
        val player = mockk<ExoPlayer>(relaxed = true)
        every { player.currentTracks } returns Tracks.EMPTY
        every { player.playerError } returns null
        every { player.playbackState } returns androidx.media3.common.Player.STATE_READY
        every { player.currentLiveOffset } returns 0
        every { player.currentPosition } returns 2_000
        every { player.duration } returns 18_000
        val transport = Transport(finite)
        val direct = AtomicInteger()
        val local = CopyOnWriteArrayList<File>()
        val live = AtomicInteger()
        val liveBytes = AtomicInteger()
        val native = LiveBufferNativeReads(transport)
        val owner = AndroidLiveTimeshift(context, player, transport, { native }, URL, emptyMap(), continuous,
            false, { _, _ -> direct.incrementAndGet(); Unit }, { file, _, _ -> local += file },
            setLive = if (!fast) null else { feed ->
                live.incrementAndGet()
                if (attachLive) liveReaders += liveReaderScope.launch {
                    val source = feed.createDataSource()
                    try {
                        source.open(DataSpec.Builder().setUri(URL).build())
                        val bytes = ByteArray(64 * 1024)
                        while (true) {
                            val count = source.read(bytes, 0, bytes.size)
                            if (count < 0) break
                            if (count > 0) liveBytes.addAndGet(count)
                        }
                    } catch (_: IOException) { } finally { source.close() }
                }
            }).also { owners += it }
        return Fixture(owner, transport, direct, local, player, live, liveBytes)
    }
    private fun item() = MediaItem.Builder().setUri(URL).setMimeType(MimeTypes.VIDEO_MP2T).build()
    private fun waitUntil(description: String = "Asynchronous buffer owner did not settle", predicate: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!predicate() && System.nanoTime() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertTrue(description, predicate())
    }
    private class Transport(private val finite: Boolean) : DataSource.Factory {
        val opens = AtomicInteger(); val active = AtomicInteger()
        override fun createDataSource(): DataSource = object : DataSource {
            val delegate = ByteArrayDataSource(LiveBufferFixtures.ts())
            val closed = AtomicBoolean(true)
            val stop = CountDownLatch(1)
            override fun open(dataSpec: DataSpec): Long { opens.incrementAndGet(); active.incrementAndGet(); closed.set(false); return delegate.open(dataSpec) }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = delegate.read(buffer, offset, length)
                if (count < 0 && !finite) { check(stop.await(5, TimeUnit.SECONDS)); throw IOException("closed") }
                return count
            }
            override fun close() { if (closed.compareAndSet(false, true)) { active.decrementAndGet(); stop.countDown(); delegate.close() } }
            override fun getUri(): Uri = Uri.parse(URL)
            override fun addTransferListener(transferListener: TransferListener) {}
        }
    }
    companion object { private const val URL = "https://fixture.invalid/channel.ts" }
}
