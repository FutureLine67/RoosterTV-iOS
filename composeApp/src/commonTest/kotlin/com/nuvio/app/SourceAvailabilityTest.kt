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
    fun opensOnlyForConfirmedEmptySources() {
        assertTrue(sourceSetupNeeded(false))
        assertFalse(sourceSetupNeeded(true))
        assertFalse(sourceSetupNeeded(null))
    }
}
