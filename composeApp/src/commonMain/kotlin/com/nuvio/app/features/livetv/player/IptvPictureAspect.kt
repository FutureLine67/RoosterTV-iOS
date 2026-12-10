package com.nuvio.app.features.livetv.player

import kotlin.math.abs

private val squareIptvWidths = setOf(1280, 1920, 2560, 3840)

/** The current route must own this exact registered channel, not just reuse a remembered URL. */
internal fun iptvPictureAspectQualified(
    ownsLiveTv: Boolean,
    routeProfile: Int,
    currentProfile: Int,
    channelKey: String?,
    registeredChannelKey: String?,
): Boolean = ownsLiveTv && routeProfile > 0 && routeProfile == currentProfile &&
    !channelKey.isNullOrBlank() && channelKey == registeredChannelKey

/** Brian's AUTO correction: genuine anamorphic SD and 1440-wide HDV still follow their flags. */
internal fun iptvDisplayAspect(
    width: Int,
    height: Int,
    pixelRatio: Float,
    qualified: Boolean,
    rotationDegrees: Int = 0,
): Float? {
    if (width <= 0 || height <= 0) return null
    val ratio = pixelRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
    val correctFlag = qualified && width in squareIptvWidths && abs(ratio - 1f) > .01f
    val aspect = width.toFloat() * (if (correctFlag) 1f else ratio) / height
    return (if (rotationDegrees % 180 != 0) 1f / aspect else aspect).takeIf { it.isFinite() && it > 0f }
}
