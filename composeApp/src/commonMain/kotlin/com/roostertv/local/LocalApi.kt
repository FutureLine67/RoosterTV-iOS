package com.roostertv.local

import com.nuvio.app.core.network.ACCOUNT_API

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Share the portal's profile-scoped ZIP lookup and revision-checked save. Send
// only the short-lived access token and never follow a redirect with it.
@OptIn(ExperimentalEncodingApi::class)
internal suspend fun loadLocal(profile: Int, zip: String?, token: String?): Market {
    if (token.isNullOrBlank() || profile < 1) throw LocalProblem("Sign in to RoosterTV to load your stations.")
    require(zip == null || Regex("[0-9]{5}").matches(zip))
    val session = buildJsonObject { put("access_token", token) }.toString()
    val cookie = "rooster_site_session=" + Base64.UrlSafe.encode(session.encodeToByteArray()).trimEnd('=')
    val url = "$ACCOUNT_API/local-channels?profile=$profile&starred=1" +
        if (zip == null) "" else "&zip=$zip"
    val (status, body) = getMarket(url, cookie)
    when (status) {
        401, 403 -> throw LocalProblem("Please sign in again to load your stations.")
        400, 404 -> throw LocalProblem("No stations found. Check your ZIP code.")
        !in 200..299 -> throw LocalProblem("Local TV is temporarily unavailable. Try again.")
    }
    return decodeMarket(body)
}

private suspend fun getMarket(url: String, cookie: String): Pair<Int, String> {
    val response = com.nuvio.app.features.addons.httpRequestRaw(
        method = "GET", url = url, headers = mapOf("Cookie" to cookie, "Accept" to "application/json"),
        body = "", followRedirects = false,
    )
    return response.status to response.body
}
