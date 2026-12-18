package com.nuvio.app.core.network

internal const val ROOSTER_ORIGIN = "https://api.roostertv.app"
internal const val ACCOUNT_API = "$ROOSTER_ORIGIN/api/account"
internal const val FEEDBACK_API = "$ROOSTER_ORIGIN/api/feedback"
internal const val APPROVAL_PAGE = "https://roostertv.app/link"
internal const val PARTY_PAGE = "https://webapp.roostertv.app/party/"

// Older pairing RPCs can return a URL on the previous website. Only the short
// code belongs in the approval link, never the exchange token or device nonce.
internal fun approvalUrl(userCode: String): String {
    require(userCode.isNotBlank() && userCode.all { it.isLetterOrDigit() || it == '-' })
    return "$APPROVAL_PAGE?code=$userCode"
}

// These legacy names are accepted only as inputs, never as request targets.
internal fun partyInviteCode(host: String, segments: List<String>): String? {
    val path = when (host) {
        "webapp.roostertv.app", "roostertv-app.nolanslab.cc", "nuvio.tv" -> segments
        else -> return null
    }
    return path.getOrNull(1)?.takeIf { path.firstOrNull() == "party" }
}

// The storage project and object keys are unchanged. Rewrite only HTTPS object
// URLs from our former origins. Preserve the original path and signed query.
internal fun canonicalStorageUrl(url: String): String {
    if (!url.startsWith("https://", ignoreCase = true)) return url
    val boundary = url.indexOf('/', startIndex = 8)
    if (boundary < 0) return url
    when (url.substring(8, boundary).lowercase()) {
        "roostertv-api.nolanslab.cc", "roostertv.nolanslab.cc" -> Unit
        else -> return url
    }
    val path = url.substring(boundary)
    if (!path.startsWith("/storage/v1/object/")) return url
    val objectPath = path.substringBefore('?').substringBefore('#')
    if ('\\' in objectPath || objectPath.split('/').any { it.replace("%2e", ".", ignoreCase = true) == ".." }) return url
    return ROOSTER_ORIGIN + path
}
