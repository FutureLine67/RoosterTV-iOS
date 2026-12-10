package com.nuvio.app.features.livetv.player

import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.common.VideoSize

@Suppress("DEPRECATION")
internal fun iptvDisplayAspect(size: VideoSize, qualified: Boolean): Float? = iptvDisplayAspect(
    size.width, size.height, size.pixelWidthHeightRatio, qualified, size.unappliedRotationDegrees)

/** Changes only the view's display ratio; no codec, source, zoom mode or playback owner changes. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class IptvPictureAspectBinding {
    private var overriding = false

    fun apply(view: PlayerView, qualified: Boolean) {
        // Leave the generic renderer alone unless restoring an override this binding applied.
        if (!qualified && !overriding) return
        val size = view.player?.videoSize ?: return
        val frame = view.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        val raw = iptvDisplayAspect(size, false) ?: return
        val shown = iptvDisplayAspect(size, qualified) ?: return
        frame.setAspectRatio(shown)
        overriding = qualified && shown != raw
    }
}
