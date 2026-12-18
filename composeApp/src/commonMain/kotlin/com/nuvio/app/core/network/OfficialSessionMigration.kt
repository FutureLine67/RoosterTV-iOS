package com.nuvio.app.core.network

import com.russhwolf.settings.Settings
import io.github.jan.supabase.auth.user.UserSession
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Supabase Kotlin 3.4.1 uses the API hostname to name entries in Settings().
// Run under the provider lock before Auth starts loading its initial session.
private const val PREVIOUS = "sb-roostertv-api-nolanslab-cc-session"
private const val CURRENT = "sb-api-roostertv-app-session"
private const val ISSUER = "https://uqdjzfhirvhkyohhgyqf.supabase.co/auth/v1"

internal fun migrateOfficialSession(backendUrl: String, isCustom: Boolean) {
    if (isCustom || backendUrl != ROOSTER_ORIGIN) return
    val settings = Settings()
    moveOfficialSession(settings::getStringOrNull, settings::hasKey, settings::putString, settings::remove)
}

internal fun moveOfficialSession(
    read: (String) -> String?,
    exists: (String) -> Boolean,
    write: (String, String) -> Unit,
    remove: (String) -> Unit,
) {
    val stored = read(PREVIOUS) ?: return
    if (stored.length !in 1..65536 || !isRoosterSession(stored)) return
    if (!exists(CURRENT)) {
        write(CURRENT, stored)
        if (read(CURRENT) != stored) return
    }
    // Avoid restoring a retired login if the current account signs out later.
    remove(PREVIOUS)
}

// This only identifies candidate records. AuthRepository validates the signed
// session against the server, including refresh of expired access tokens.
private fun isRoosterSession(stored: String): Boolean = runCatching {
    val session = Json.decodeFromString(UserSession.serializer(), stored)
    val id = session.user?.id ?: return false
    if (id.isBlank() || session.refreshToken.isBlank()) return false
    val parts = session.accessToken.split('.', limit = 4)
    if (parts.size != 3 || parts.any { it.isBlank() }) return false
    val decoder = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
    val claims = Json.parseToJsonElement(decoder.decode(parts[1]).decodeToString()).jsonObject
    claims["iss"]?.jsonPrimitive?.content == ISSUER &&
        claims["sub"]?.jsonPrimitive?.content == id &&
        claims["aud"]?.jsonPrimitive?.content == "authenticated"
}.getOrDefault(false)
