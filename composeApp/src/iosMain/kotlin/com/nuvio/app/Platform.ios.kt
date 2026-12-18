package com.nuvio.app

import platform.Foundation.NSProcessInfo
import platform.UIKit.UIDevice

class IOSPlatform: Platform {
    override val name: String = UIDevice.currentDevice.systemName() + " " + UIDevice.currentDevice.systemVersion
}

actual fun getPlatform(): Platform = IOSPlatform()

internal actual val isIos: Boolean = true

internal actual val isLowMemoryIosDevice: Boolean =
    NSProcessInfo.processInfo.physicalMemory <= 3_221_225_472uL // 3 GiB

internal actual val appDeepLinkScheme: String = "nuvioiptv"

internal actual val supportsPosterNavigationMotion: Boolean = false
