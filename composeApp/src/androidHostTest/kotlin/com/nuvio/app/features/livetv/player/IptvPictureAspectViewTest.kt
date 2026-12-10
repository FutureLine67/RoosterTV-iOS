package com.nuvio.app.features.livetv.player

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The real Media3 view/frame and one retained player; no codec/provider is involved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class IptvPictureAspectViewTest {
    private fun player(size: VideoSize): Player = mockk(relaxed = true) {
        every { applicationLooper } returns Looper.getMainLooper()
        every { videoSize } returns size
        every { currentTracks } returns Tracks.EMPTY
        every { availableCommands } returns Player.Commands.EMPTY
        every { isCommandAvailable(any()) } returns false
    }

    private fun frame(view: PlayerView) = view.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)

    private fun measure(view: PlayerView): Pair<Int, Int> {
        val exact = View.MeasureSpec.EXACTLY
        view.measure(View.MeasureSpec.makeMeasureSpec(960, exact), View.MeasureSpec.makeMeasureSpec(800, exact))
        view.layout(0, 0, 960, 800)
        return frame(view).measuredWidth to frame(view).measuredHeight
    }

    private fun assertFrame(view: PlayerView, expectedHeight: Int) {
        val (width, height) = measure(view)
        assertEquals(960, width)
        // Media3 measures by float aspect ratio and truncates fractional physical pixels.
        assertTrue(kotlin.math.abs(height - expectedHeight) <= 1, "Expected height $expectedHeight ±1 pixel; actual $height")
    }

    @Test fun liveToDebridAndRecordingRestoresStreamShapeWithoutChangingTheMedia3OwnerOrResizeMode() {
        @Suppress("DEPRECATION") val size = VideoSize(1920, 800, 0, .5f)
        val player = player(size)
        val view = PlayerView(RuntimeEnvironment.getApplication()).apply { useController = false; this.player = player }
        val binding = IptvPictureAspectBinding()
        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        binding.apply(view, iptvPictureAspectQualified(true, 1, 1, "live", "live"))
        assertFrame(view, 400)
        binding.apply(view, iptvPictureAspectQualified(false, 1, 1, "live", "live"))
        assertEquals(960 to 800, measure(view), "Debrid keeps the stream's PAR")
        binding.apply(view, iptvPictureAspectQualified(true, 1, 1, "live", "live"))
        assertFrame(view, 400)
        binding.apply(view, iptvPictureAspectQualified(true, 1, 1, "recording", null))
        assertEquals(960 to 800, measure(view), "A saved recording does not inherit the old live override")
        assertSame(player, view.player)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, view.resizeMode)
        view.player = null
    }

    @Test fun fillZoomAndAnamorphicSdRemainNativeModesOnTheSameView() {
        @Suppress("DEPRECATION") val size = VideoSize(720, 576, 0, 16f / 15f)
        val player = player(size)
        val view = PlayerView(RuntimeEnvironment.getApplication()).apply { useController = false; this.player = player }
        val binding = IptvPictureAspectBinding()
        for (mode in listOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_FILL, AspectRatioFrameLayout.RESIZE_MODE_ZOOM)) {
            view.resizeMode = mode
            binding.apply(view, true)
            assertEquals(mode, view.resizeMode)
            assertSame(player, view.player)
        }
        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        assertFrame(view, 720)
        view.player = null
    }
}
