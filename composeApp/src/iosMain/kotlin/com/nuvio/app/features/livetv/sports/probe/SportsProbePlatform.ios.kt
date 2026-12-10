package com.nuvio.app.features.livetv.sports.probe

internal actual val sportsProbeSupported = false

internal actual suspend fun probeSportsSource(source: SportsProbeSource): SportsProbeResult =
    SportsProbeResult(SportsProbeStatus.DEFERRED)

internal actual suspend fun sportsProbeTransportChanges(onChange: () -> Unit) = Unit
