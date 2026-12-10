package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.data.ForkDns
import com.nuvio.vpn.android.VpnPlaybackProtection

internal actual fun guideProbeTransportEpoch(): String =
    "${VpnPlaybackProtection.settingsRevision()}:${VpnPlaybackProtection.networkRecoveryRevision()}:${ForkDns.choice.name}"
