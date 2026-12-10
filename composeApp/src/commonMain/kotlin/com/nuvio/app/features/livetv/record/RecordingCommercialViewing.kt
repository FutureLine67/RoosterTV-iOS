package com.nuvio.app.features.livetv.record

/** Immutable owning identity. It must not delegate profile/source values back to mutable UI state. */
internal data class RecordingCommercialViewIdentity(val profile: Int, val id: String, val startedAtMs: Long,
    val dir: String, val fileName: String, val sourceUrl: String)

/** Pure per-view policy. Engine recovery resets readiness, but keeps already claimed intervals. */
internal class RecordingCommercialViewing(val identity: RecordingCommercialViewIdentity) {
    private val skips = RecordingAutoSkip()
    private var controller: Any? = null
    private var resumeTarget: Long? = null
    private var ready = false
    private var present = true
    var breaks: List<CommercialBreak> = emptyList()
        private set

    fun publish(value: List<CommercialBreak>) { if (present) breaks = value }
    fun close() { present = false; breaks = emptyList(); ready = false }
    fun observe(owner: Any, initialTargetMs: Long?, actualPositionMs: Long, loaded: Boolean) {
        if (!present) return
        if (owner !== controller || resumeTarget != initialTargetMs) { controller = owner; resumeTarget = initialTargetMs; ready = false }
        if (!loaded || actualPositionMs < 0) return
        val target = resumeTarget
        if (target == null || target <= 0 || kotlin.math.abs(actualPositionMs - target) <= 1_000) ready = true
    }
    fun shown(positionMs: Long, permitted: Boolean): CommercialBreak? = if (present && ready && permitted)
        RecordingCommercials.active(breaks, positionMs) else null
    fun automatic(positionMs: Long, permitted: Boolean, playing: Boolean, scrubbing: Boolean): Long? =
        skips.automaticTarget(breaks, positionMs, present && permitted, ready, playing, scrubbing)
    fun manual(shown: CommercialBreak, positionMs: Long, permitted: Boolean): Long? =
        if (present && ready && permitted) skips.manualTarget(breaks, shown, positionMs) else null
}
