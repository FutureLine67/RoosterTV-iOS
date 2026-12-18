package com.nuvio.app.core.build

import platform.Foundation.NSBundle

// Match the shared version-code scale used by About, diagnostics and the updater.
internal actual fun ipaVersionCode(): Int =
    (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleVersion")
        ?.toString()?.toIntOrNull() ?: 0) * 100
