package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/**
 * Restores the audio delay saved for the output media plays on, when the player remembers it per
 * device, and keeps the engine on the current delay. Without that setting the delay lasts until
 * the player closes.
 */
@Composable
internal fun PlayerScreenRuntime.BindAudioDelayEffects() {
    val outputKey = rememberAudioOutputKey(enabled = playerSettingsUiState.rememberAudioDelayPerDevice)
    // Live TV fork: a channel remembers its own audio delay (some channels' sound runs ahead of or
    // behind the picture); channels without one use the device's as before.
    val liveChannelKey = if (isLiveTv) activeVideoId?.takeIf { it.isNotBlank() } else null

    LaunchedEffect(outputKey, liveChannelKey) {
        audioOutputKey = outputKey
        val channelDelay = liveChannelKey?.let { com.nuvio.app.features.livetv.data.LiveTvPreferences.channelAudioSyncMs(it) }
        if (channelDelay != null) {
            audioDelayMs = channelDelay
        } else if (outputKey != null) {
            audioDelayMs = PlayerTrackPreferenceStorage.loadAudioDelayMs(outputKey) ?: 0
        } else if (liveChannelKey != null) {
            audioDelayMs = 0
        }
    }

    LaunchedEffect(playerController, audioDelayMs) {
        playerController?.setAudioDelayMs(audioDelayMs)
    }
}

internal fun PlayerScreenRuntime.setAudioDelay(delayMs: Int) {
    val clamped = delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
    audioDelayMs = clamped
    // Live TV fork: on a channel, kept for that channel instead of for the whole device.
    val liveChannelKey = if (isLiveTv) activeVideoId?.takeIf { it.isNotBlank() } else null
    if (liveChannelKey != null) com.nuvio.app.features.livetv.data.LiveTvPreferences.setChannelAudioSync(liveChannelKey, clamped)
    else audioOutputKey?.let { PlayerTrackPreferenceStorage.saveAudioDelayMs(it, clamped) }
    playerController?.setAudioDelayMs(clamped)
}
