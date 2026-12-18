package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppleReleaseTest {
    private val tag = "v1.1.0-beta.5"
    private val ipa = "$APPLE_RELEASES/download/$tag/RoosterTV-1.1.0-beta.5-b167-release-ios-full-arm64-unsigned.ipa"

    @Test
    fun onlyOffersNewerBuilds() {
        val release = validatedAppleRelease(tag, ipa)
        assertTrue(release.isNewerThan("1.1.0-beta.4", 168))
        assertTrue(release.isNewerThan("1.1.0-beta.5", 166))
        assertFalse(release.isNewerThan("1.1.0-beta.5", 167))
        assertFalse(release.isNewerThan("1.1.0-beta.8", 206))
    }

    @Test
    fun rejectsForeignOrMismatchedDownloads() {
        assertFails { validatedAppleRelease("v1.1.0-beta.8", ipa) }
        assertFails { validatedAppleRelease(tag, ipa.replace("FutureLine67", "other")) }
        assertFails { validatedAppleRelease(tag, ipa.replace("ios-full", "ios-appstore")) }
        assertFails { validatedAppleRelease(tag, "$ipa?redirect=somewhere") }
        assertFails { validatedAppleRelease(tag, ipa.replace("b167", "b0")) }
    }
}
