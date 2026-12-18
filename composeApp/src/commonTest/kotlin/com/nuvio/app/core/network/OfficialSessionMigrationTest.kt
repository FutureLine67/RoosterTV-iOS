package com.nuvio.app.core.network

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class OfficialSessionMigrationTest {
    private val old = "sb-roostertv-api-nolanslab-cc-session"
    private val current = "sb-api-roostertv-app-session"

    private fun fixture(project: String = "uqdjzfhirvhkyohhgyqf", subject: String = "test"): String {
        val claims = """{"iss":"https://$project.supabase.co/auth/v1","aud":"authenticated","sub":"$subject"}"""
        val payload = Base64.UrlSafe.encode(claims.encodeToByteArray()).trimEnd('=')
        return """{"access_token":"e30.$payload.c2ln","refresh_token":"test","token_type":"bearer","expires_in":3600,"user":{"aud":"authenticated","id":"test"}}"""
    }

    private fun migrate(values: MutableMap<String, String>) {
        moveOfficialSession(values::get, values::containsKey, { k, v -> values[k] = v }, { values.remove(it) })
    }

    @Test
    fun copyExactSessionOnlyOnce() {
        val blob = fixture()
        val values = mutableMapOf(old to blob)
        migrate(values)
        assertEquals(mapOf(current to blob), values)
        values.remove(current)
        migrate(values)
        assertNull(values[current])
    }

    @Test
    fun existingSessionWinsAndLogoutCannotRestoreOldLogin() {
        val values = mutableMapOf(old to fixture(), current to "new account")
        migrate(values)
        assertEquals(mapOf(current to "new account"), values)
        values.remove(current)
        migrate(values)
        assertFalse(values.containsKey(current))
    }

    @Test
    fun ignoreUnrelatedOrBrokenRecords() {
        val values = mutableMapOf("sb-custom-session" to "custom")
        migrate(values)
        assertEquals(mapOf("sb-custom-session" to "custom"), values)
        for (blob in listOf("not json", "{}", fixture("different"), fixture(subject = "other"), "x".repeat(65537))) {
            val record = mutableMapOf(old to blob)
            migrate(record)
            assertEquals(mapOf(old to blob), record)
        }
    }

    @Test
    fun retainSourceWhenCopyCannotBeReadBack() {
        val values = mutableMapOf(old to fixture())
        moveOfficialSession(values::get, values::containsKey, { _, _ -> }, { values.remove(it) })
        assertEquals(mapOf(old to fixture()), values)
    }

    @Test
    fun skipCustomAndUnrelatedEndpointsBeforeOpeningStorage() {
        migrateOfficialSession(ROOSTER_ORIGIN, isCustom = true)
        migrateOfficialSession("https://api.roostertv.app.invalid", isCustom = false)
    }
}
