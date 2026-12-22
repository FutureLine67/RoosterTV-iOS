package com.nuvio.app.connect

/** Local player actions used only around a Connect handoff commit. */
data class ConnectCutoverHooks(
    val release: () -> Unit,
    val restore: () -> Unit,
)

/**
 * Tracks the phone player that was paused for a handoff. A TV failure after commit must
 * restore the paused player instead of silently leaving the phone stopped.
 */
class ConnectLocalCutoverGate {
    private var owner: Any? = null
    private var hooks: ConnectCutoverHooks? = null
    private var releasedForTv = false

    val isReleasedForTv: Boolean get() = releasedForTv

    fun register(owner: Any, hooks: ConnectCutoverHooks) {
        this.owner = owner
        this.hooks = hooks
    }

    fun unregister(owner: Any) {
        if (this.owner !== owner) return
        this.owner = null
        this.hooks = null
        this.releasedForTv = false
    }

    /** Pauses the local player immediately before commit. Returns true when a player was paused. */
    fun releaseForCutover(): Boolean {
        if (releasedForTv) return true
        val current = hooks ?: return false
        current.release()
        releasedForTv = true
        return true
    }

    /** Restores local playback after a failed commit or a TV failure before first frame. */
    fun restoreAfterFailure(): Boolean {
        if (!releasedForTv) return false
        releasedForTv = false
        val current = hooks ?: return false
        current.restore()
        return true
    }

    /** The TV confirmed playback, so the paused local player must not resume later. */
    fun finishTvOwnership() {
        releasedForTv = false
    }
}

/** Process-wide gate; the active player screen registers its current controller while visible. */
val ConnectLocalPlaybackGate = ConnectLocalCutoverGate()
