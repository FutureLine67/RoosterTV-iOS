package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RoosterUrlsTest {
    @Test
    fun accountAndFeedbackUseApiHost() {
        assertEquals("https://api.roostertv.app/api/account", ACCOUNT_API)
        assertEquals("https://api.roostertv.app/api/feedback", FEEDBACK_API)
    }

    @Test
    fun approvalContainsOnlyTheShortCode() {
        assertEquals("https://roostertv.app/link?code=AB3J48", approvalUrl("AB3J48"))
        assertFailsWith<IllegalArgumentException> { approvalUrl("AB3J48&next=https://bad.example") }
    }

    @Test
    fun newAndExistingPartyInvitationsResolve() {
        val code = "K7M2QX"
        assertEquals("https://webapp.roostertv.app/party/K7M2QX", PARTY_PAGE + code)
        assertNull(partyInviteCode("roostertv.app", listOf("party", code)))
        assertEquals(code, partyInviteCode("webapp.roostertv.app", listOf("party", code)))
        assertEquals(code, partyInviteCode("roostertv-app.nolanslab.cc", listOf("party", code)))
        assertNull(partyInviteCode("webapp.roostertv.app.invalid", listOf("party", code)))
    }

    @Test
    fun cachedObjectsKeepTheirKeysAndParameters() {
        val path = "/storage/v1/object/public/avatars/user/1/p%20ic.png?width=180#image"
        assertEquals("https://api.roostertv.app" + path, canonicalStorageUrl("https://roostertv-api.nolanslab.cc$path"))
        val signed = "/storage/v1/object/sign/backgrounds/user/p.jpg?token=fixture%3D"
        assertEquals(ROOSTER_ORIGIN + signed, canonicalStorageUrl("https://roostertv.nolanslab.cc$signed"))
    }

    @Test
    fun untrustedOrUnrelatedLinksAreNotPromoted() {
        val old = "roostertv-api.nolanslab.cc"
        val path = "/storage/v1/object/public/avatars/image.png"
        for (url in listOf(
            "https://$old.example.com$path", "https://$old@bad.example$path",
            "https://example.com/?url=https://$old$path", "http://$old$path",
            "https://$old/auth/v1/user", "https://$old/storage/v1/object/%2E%2e/test",
            "file:///cached/rooster.png", ROOSTER_ORIGIN + path,
        )) assertEquals(url, canonicalStorageUrl(url))
    }
}
