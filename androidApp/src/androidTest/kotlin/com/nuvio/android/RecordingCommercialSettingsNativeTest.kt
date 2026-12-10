package com.nuvio.android

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.app.MainActivity
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.settings.SettingsScreen
import java.io.File
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real phone settings host; preserves every choice it touches. */
@RunWith(AndroidJUnit4::class)
class RecordingCommercialSettingsNativeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun openSettings() = compose.runOnUiThread {
        compose.activity.setContent { NuvioTheme { SettingsScreen(initialPageName = "LiveTv") } }
    }

    private fun toggle(title: String): SemanticsNodeInteraction {
        compose.onNodeWithText(title).performScrollTo()
        return compose.onNode(isToggleable() and hasAnyAncestor(hasText(title)))
    }

    private val livePreferences by lazy {
        Class.forName("com.nuvio.app.features.livetv.data.LiveTvPreferences").getField("INSTANCE").get(null)
    }

    private fun storedToggle(title: String): Boolean {
        val settings = livePreferences.javaClass.getMethod("currentSettings").invoke(livePreferences) as LiveTvSettings
        return when (title) {
            "Pause and rewind live TV" -> settings.timeshiftEnabled
            "Show commercial skip" -> settings.showCommercialSkip
            "Skip commercials automatically" -> settings.autoSkipCommercials
            "Find commercials in new recordings" -> settings.detectCommercials
            else -> error("Unknown fixture toggle: $title")
        }
    }

    private fun awaitToggle(title: String, expected: Boolean) {
        val row = toggle(title)
        val state = if (expected) ToggleableState.On else ToggleableState.Off
        // The settings projection runs on Dispatchers.Default, outside Compose's idle tracking.
        compose.waitUntil(5_000) {
            storedToggle(title) == expected &&
                row.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == state
        }
    }

    private fun setToggle(title: String, expected: Boolean) {
        awaitToggle(title, storedToggle(title))
        if (storedToggle(title) != expected) toggle(title).performClick()
        awaitToggle(title, expected)
    }

    @Test fun commercialChoicesUseIndependentNativeRowsAndPersistWithoutStartingARecording() {
        openSettings()
        val titles = listOf("Show commercial skip", "Skip commercials automatically", "Find commercials in new recordings")
        val original = titles.associateWith(::storedToggle)
        try {
            titles.forEach { setToggle(it, false) }
            toggle("Skip commercials automatically").performClick()
            awaitToggle("Skip commercials automatically", true)
            toggle("Skip commercials automatically").assertIsOn()
            toggle("Show commercial skip").assertIsOff()
            toggle("Find commercials in new recordings").assertIsOff()
            toggle("Show commercial skip").performClick()
            awaitToggle("Show commercial skip", true)
            toggle("Show commercial skip").assertIsOn()
            toggle("Find commercials in new recordings").performClick()
            awaitToggle("Find commercials in new recordings", true)
            toggle("Find commercials in new recordings").assertIsOn()
            screenshot("recording-commercial-options.png")
            openSettings()
            titles.forEach { awaitToggle(it, true); toggle(it).assertIsOn() }
        } finally {
            for ((title, expected) in original) setToggle(title, expected)
        }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "iptv-parity-tests").apply { mkdirs() }
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
