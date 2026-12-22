package com.nuvio.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceAvailabilityTest {
    @Test
    fun stockMetadataAndSubtitleProvidersAreNotMediaSources() {
        assertFalse(hasMediaAddon("https://v3-cinemeta.strem.io/manifest.json"))
        assertFalse(hasMediaAddon("https://opensubtitles-v3.strem.io/manifest.json"))
        assertFalse(hasMediaAddon("https://cinemeta-v3.strem.io/manifest.json"))
        assertFalse(hasMediaAddon(""))
        assertTrue(hasMediaAddon("https://provider.example/manifest.json"))
    }

    @Test
    fun keepsBrowsingLockedUntilSourcesAreLoadedAndPresent() {
        assertTrue(sourceSetupNeeded(false))
        assertFalse(sourceSetupNeeded(true))
        assertTrue(sourceSetupNeeded(null))
    }

    @Test
    fun catalogOnlyAddonsCannotUnlockBrowsing() {
        assertFalse(hasMediaAddon("https://provider.example/manifest.json", listOf("catalog", "meta", "subtitles")))
        assertTrue(hasMediaAddon("https://provider.example/manifest.json", listOf("catalog", "stream")))
    }

    @Test
    fun configuredAddonStillCountsWhileItsManifestIsTemporarilyUnavailable() {
        assertTrue(hasMediaAddon("https://provider.example/manifest.json", null))
    }

    @Test
    fun removingTheLastSourceLocksBrowsingAgain() {
        assertFalse(sourceSetupNeeded(true))
        assertTrue(sourceSetupNeeded(false))
        assertFalse(sourceSetupNeeded(true))
    }
}
