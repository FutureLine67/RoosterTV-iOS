package com.nuvio.app.features.livetv.model

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.precomposedStringWithCompatibilityMapping

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
internal actual fun stationCompatibilityText(text: String): String =
    NSString.create(string = text).precomposedStringWithCompatibilityMapping
