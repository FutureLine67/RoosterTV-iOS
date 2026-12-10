package com.nuvio.app.features.livetv.ui

/** In-memory route/DNS generation only; reading it must not start or reconfigure networking. */
internal expect fun guideProbeTransportEpoch(): String
