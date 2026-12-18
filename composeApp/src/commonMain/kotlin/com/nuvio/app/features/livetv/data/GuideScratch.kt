package com.nuvio.app.features.livetv.data

import com.nuvio.app.features.livetv.model.EpgAssignment
import com.nuvio.app.features.livetv.model.EpgProgram

// A schedule is valid only during one rebuild. Never publish these handles to UI state.
internal fun interface GuideSchedule {
    fun read(): List<EpgProgram>
}

internal interface GuideScratch {
    fun save(rows: List<EpgProgram>): GuideSchedule
    fun commit(fingerprint: String, schedules: Map<String, GuideSchedule>, auto: Map<String, EpgAssignment>)
    fun close()
}

internal expect fun openGuideScratch(): GuideScratch?

internal class GuideScratchFailure(cause: Throwable) : Exception("Couldn't stage the TV guide", cause)
internal sealed class GuideInterruption : Exception()
internal class GuidePlaybackStarted : GuideInterruption()
internal class GuideNeedsDisk : GuideInterruption()

internal expect fun guideHeadroomBytes(): Long

// Initial tuning values, not OS limits. Leave room for playback, artwork and SQLite.
// Check periodically rather than crossing the Swift bridge for every channel.
internal class GuideMemoryBudget {
    private var remaining = 0

    fun check() {
        if (remaining-- > 0) return
        remaining = 63
        if (guideHeadroomBytes() < 512L * 1024 * 1024) throw GuideNeedsDisk()
    }

    companion object {
        fun startOnDisk(): Boolean = guideHeadroomBytes() < 1024L * 1024 * 1024
    }
}
