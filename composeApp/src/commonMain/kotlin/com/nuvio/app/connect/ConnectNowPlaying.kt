package com.nuvio.app.connect

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The action follows the receiver's reported state, not a separate local toggle. */
internal val ConnectCurrentState.playPauseAction: String?
    get() = when (state) {
        "paused" -> "play"
        "playing", "opening", "buffering", "recovering" -> "pause"
        else -> null
    }

internal val ConnectCurrentState.mediaKind: String?
    get() = (content?.get("kind") as? JsonPrimitive)?.contentOrNull

internal val ConnectCurrentState.displayTitle: String
    get() = preview?.title?.takeIf { it.isNotBlank() } ?: when (mediaKind) {
        "live" -> "Live TV"
        "episode" -> "TV episode"
        "movie" -> "Movie"
        else -> "TV playback"
    }
