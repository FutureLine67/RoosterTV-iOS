@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package com.nuvio.app.features.livetv.multiview

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import platform.UIKit.UIViewController
import com.nuvio.app.features.livetv.model.DrmInfo
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.player.LivePlayRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IosMultiviewPlayerTest {
    @Test
    fun separateTilesLoadAndTrackPlaybackIndependently() = runTest {
        val firstEngine = FakeIosMultiviewEngine()
        val secondEngine = FakeIosMultiviewEngine()
        val requestFor: suspend (LiveChannel) -> LivePlayRequest = { channel ->
            LivePlayRequest(
                url = "https://fixture.invalid/${channel.key}.m3u8",
                headers = mapOf("User-Agent" to "Local fixture"),
                streamType = "hls",
            )
        }
        val first = IosMultiviewPlayer(firstEngine, { true }, requestFor, parentScope = this)
        val second = IosMultiviewPlayer(secondEngine, { true }, requestFor, parentScope = this)

        listOf(first, second).forEach {
            it.attachSurface()
            it.setLifecycleStarted(true)
        }
        first.play(channel("fixture-a"))
        second.play(channel("fixture-b"))
        runCurrent()

        assertEquals(listOf("https://fixture.invalid/fixture-a.m3u8"), firstEngine.loadedUrls)
        assertEquals(listOf("https://fixture.invalid/fixture-b.m3u8"), secondEngine.loadedUrls)
        assertTrue(first.state.value.isPlaying)
        assertTrue(second.state.value.isPlaying)
        assertTrue(firstEngine.muteChanges.first())
        assertTrue(secondEngine.muteChanges.first())
        first.setMuted(false)
        assertFalse(firstEngine.muteChanges.last())
        assertTrue(secondEngine.muteChanges.last())

        first.release()
        second.release()
    }

    @Test
    fun pauseMuteLifecycleAndReleaseControlOneEngine() = runTest {
        val engine = FakeIosMultiviewEngine()
        val player = IosMultiviewPlayer(
            engine = engine,
            mayPlayChannel = { true },
            requestForChannel = { LivePlayRequest("https://fixture.invalid/live.m3u8", emptyMap(), "hls") },
            parentScope = this,
        )
        player.attachSurface()
        player.setLifecycleStarted(true)
        player.play(channel("fixture"))
        runCurrent()
        assertTrue(player.state.value.isPlaying)

        player.setMuted(false)
        assertFalse(engine.muteChanges.last())
        player.setPaused(true)
        assertFalse(player.state.value.isPlaying)
        player.setPaused(false)
        assertTrue(player.state.value.isPlaying)
        player.setLifecycleStarted(false)
        assertFalse(player.state.value.isPlaying)
        player.setLifecycleStarted(true)
        assertTrue(player.state.value.isPlaying)
        player.detachSurface()
        assertFalse(player.state.value.isPlaying)
        player.attachSurface()
        assertTrue(player.state.value.isPlaying)

        player.release()
        player.release()
        assertEquals(1, engine.destroyCount)
        assertTrue(engine.muteChanges.last())
    }

    @Test
    fun protectedStreamsFailWithoutResolvingAProvider() = runTest {
        val engine = FakeIosMultiviewEngine()
        var requestCount = 0
        val player = IosMultiviewPlayer(
            engine = engine,
            mayPlayChannel = { true },
            requestForChannel = {
                requestCount++
                LivePlayRequest("https://fixture.invalid/live.m3u8", emptyMap(), "hls")
            },
            parentScope = this,
        )
        player.attachSurface()
        player.setLifecycleStarted(true)
        player.play(channel("protected").copy(drm = DrmInfo("widevine", "https://fixture.invalid/license")))
        runCurrent()

        assertEquals(0, requestCount)
        assertTrue(player.state.value.failed)
        assertEquals("Protected streams are unavailable in iOS Multiview.", player.state.value.error)
        assertTrue(engine.loadedUrls.isEmpty())

        player.release()
    }

    @Test
    fun beforePrepareCanRejectPlaybackBeforeResolvingAProvider() = runTest {
        val engine = FakeIosMultiviewEngine()
        var prepareCount = 0
        var requestCount = 0
        val player = IosMultiviewPlayer(
            engine = engine,
            mayPlayChannel = { true },
            requestForChannel = {
                requestCount++
                LivePlayRequest("https://fixture.invalid/live.m3u8", emptyMap(), "hls")
            },
            parentScope = this,
            beforePrepare = {
                prepareCount++
                false
            },
        )
        player.attachSurface()
        player.setLifecycleStarted(true)
        player.play(channel("fixture"))
        runCurrent()

        assertEquals(1, prepareCount)
        assertEquals(0, requestCount)
        assertTrue(engine.loadedUrls.isEmpty())
        assertFalse(player.state.value.isLoading)

        player.release()
    }

    @Test
    fun nativeErrorsNeverReachTileState() = runTest {
        val engine = FakeIosMultiviewEngine()
        val player = IosMultiviewPlayer(
            engine = engine,
            mayPlayChannel = { true },
            requestForChannel = { LivePlayRequest("https://fixture.invalid/live.m3u8", emptyMap(), "hls") },
            parentScope = this,
        )
        player.attachSurface()
        player.setLifecycleStarted(true)
        player.play(channel("fixture"))
        runCurrent()
        engine.error = "https://user:private@fixture.invalid/live?token=private"
        player.refreshState()

        assertTrue(player.state.value.failed)
        assertEquals("This channel could not be played. Select it again to retry.", player.state.value.error)
        assertFalse(player.state.value.error.orEmpty().contains("private"))
        player.release()
    }

    private fun channel(key: String) = LiveChannel(
        key = key,
        sourceId = "fixture-source",
        sourceName = "Local fixture",
        name = key,
        tvgId = null,
        tvgName = null,
        logo = null,
        groupId = "fixture-group",
        group = "Fixtures",
        number = 1,
        url = "https://fixture.invalid/$key.m3u8",
    )

    private class FakeIosMultiviewEngine : IosMultiviewEngine {
        private val controller = UIViewController()
        val loadedUrls = mutableListOf<String>()
        val muteChanges = mutableListOf<Boolean>()
        var error = ""
        var destroyCount = 0
        private var loading = false
        private var playing = false

        override fun createPlayerViewController() = controller
        override fun loadFile(url: String, headersJson: String?) {
            loadedUrls += url
            loading = true
        }
        override fun play() {
            loading = false
            playing = true
        }
        override fun pause() { playing = false }
        override fun setMuted(muted: Boolean) { muteChanges += muted }
        override fun syncVideoSurfaceLayout(width: Double, height: Double) = Unit
        override fun getIsLoading() = loading
        override fun getIsOpening() = loading
        override fun getIsPlaying() = playing
        override fun getIsEnded() = false
        override fun getErrorMessage() = error
        override fun destroy() { destroyCount++ }
    }
}
