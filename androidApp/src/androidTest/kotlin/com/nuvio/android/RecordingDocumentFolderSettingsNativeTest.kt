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
class RecordingDocumentFolderSettingsNativeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun openSettings() = compose.runOnUiThread {
        compose.activity.setContent { NuvioTheme { SettingsScreen(initialPageName = "LiveTv") } }
    }

    @Test fun systemFolderPickerCanBeCanceledAndReturnToTheSameDestinationDialog() {
        openSettings()
        compose.onNodeWithText("Save new recordings to").performScrollTo().performClick()
        compose.onNodeWithText("Choose a folder").performClick()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun waitFor(timeoutMs: Long, condition: () -> Boolean) {
            val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
            while (!condition() && android.os.SystemClock.uptimeMillis() < deadline) android.os.SystemClock.sleep(25)
            assertTrue("Expected system folder-picker state", condition())
        }
        waitFor(5000) { automation.rootInActiveWindow?.packageName?.toString() in setOf("com.android.documentsui", "com.google.android.documentsui") }
        automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        waitFor(5000) { automation.rootInActiveWindow?.packageName?.toString() == InstrumentationRegistry.getInstrumentation().targetContext.packageName }
        compose.onNodeWithText("Choose a folder").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Save new recordings to").assertIsDisplayed()
        screenshot("recording-folder-picker-return.png")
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
