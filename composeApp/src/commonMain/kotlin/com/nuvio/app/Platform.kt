package com.nuvio.app

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform

internal expect val isIos: Boolean

internal expect val isLowMemoryIosDevice: Boolean

internal expect val appDeepLinkScheme: String

internal expect val supportsPosterNavigationMotion: Boolean

internal fun isSupportedAppDeepLinkScheme(scheme: String): Boolean =
    scheme.equals(appDeepLinkScheme, ignoreCase = true) ||
        (isIos && scheme.equals("nuvio", ignoreCase = true))
