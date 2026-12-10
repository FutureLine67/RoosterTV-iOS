package com.nuvio.android

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.app.MainActivity
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.settings.SettingsScreen
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real phone settings host; preserves every choice it touches. */
@RunWith(AndroidJUnit4::class)
class IptvSearchSourcesNativeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun openSettings() = compose.runOnUiThread {
        compose.activity.setContent { NuvioTheme { SettingsScreen(initialPageName = "LiveTv") } }
    }

    @Test fun searchSourceOptionsShowOrderingAndNativeBackReturnsToSettings() {
        openSettings()
        compose.onNodeWithText("Search options").performScrollTo().performClick()
        compose.onNodeWithText("Searching from the TV guide").assertIsDisplayed()
        compose.onNodeWithText("Result order across search").assertExists()
        compose.onNodeWithContentDescription("Move Live TV channels and guide up").assertIsNotEnabled()
        screenshot("search-options.png")
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Searching from the TV guide").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("Search options").assertIsDisplayed()
        compose.onNodeWithText("Search options").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Search options").assertIsDisplayed()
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
