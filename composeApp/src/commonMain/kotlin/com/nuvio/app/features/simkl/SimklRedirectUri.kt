package com.nuvio.app.features.simkl

internal val simklAuthRedirectUri: String
    get() = resolveSimklRedirectUri(SimklConfig.REDIRECT_URI)

internal fun resolveSimklRedirectUri(configuredUri: String): String {
    val configured = configuredUri.trim()
    val separator = configured.indexOf("://")
    if (separator < 0) return configured.ifBlank { "nuvio://auth/simkl" }

    val scheme = configured.substring(0, separator)
    return if (scheme.equals("nuvio", ignoreCase = true) || scheme.equals("nuvioiptv", ignoreCase = true)) {
        "nuvio://${configured.substring(separator + 3)}"
    } else {
        configured
    }
}
