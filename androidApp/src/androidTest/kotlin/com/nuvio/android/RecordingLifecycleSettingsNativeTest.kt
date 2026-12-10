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
class RecordingLifecycleSettingsNativeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun openSettings() = compose.runOnUiThread {
        compose.activity.setContent { NuvioTheme { SettingsScreen(initialPageName = "LiveTv") } }
    }

    @Test fun retentionChooserCanBeInspectedAndDismissedWithoutChangingItsPolicy() {
        openSettings()
        compose.onNodeWithText("Delete recordings after").performScrollTo().performClick()
        compose.onAllNodesWithText("Never").onLast().assertExists()
        compose.onNodeWithText("7 days").assertExists()
        screenshot("recording-retention.png")
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Delete recordings after").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Delete recordings after").assertIsDisplayed()
    }

    @Test fun realAndroidDirectoryGuardRejectsLinksWithoutTouchingTheirTargets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = File(context.cacheDir, "iptv-guard-${UUID.randomUUID()}").apply { check(mkdir()) }
        val root = File(base, "recordings").apply { check(mkdir()) }
        val ordinary = File(root, "ordinary").apply { check(mkdir()) }
        val outside = File(base, "outside").apply { check(mkdir()) }
        val sentinel = File(outside, "keep.txt").apply { writeText("owned fixture") }
        val link = File(root, "linked")
        val linkedRoot = File(base, "root-link")
        val method = Class.forName("com.nuvio.app.features.livetv.record.RecordingPlatform_androidKt")
            .getDeclaredMethod("recordingDirectoryOwnedBy", File::class.java, String::class.java, String::class.java)
            .apply { isAccessible = true }
        fun owns(parent: File, child: File, id: String) = method.invoke(null, parent, child.absolutePath, id) as Boolean
        try {
            assertTrue(owns(root, ordinary, "ordinary"))
            android.system.Os.symlink(outside.absolutePath, link.absolutePath)
            android.system.Os.symlink(root.absolutePath, linkedRoot.absolutePath)
            assertFalse(owns(root, link, "linked"))
            assertFalse(owns(linkedRoot, File(linkedRoot, "ordinary"), "ordinary"))
            assertFalse(owns(root, outside, "outside"))
            assertTrue(sentinel.readText() == "owned fixture")
        } finally {
            link.delete(); linkedRoot.delete()
            check(base.parentFile.canonicalFile == context.cacheDir.canonicalFile)
            base.deleteRecursively()
        }
    }

    @Test fun recordingDestinationPickerShowsTheRealDeviceAndReturnsWithoutChangingIt() {
        openSettings()
        compose.onNodeWithText("Save new recordings to").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("This device").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText("This device").onLast().assertIsDisplayed()
        screenshot("recording-destination.png")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Save new recordings to").assertIsDisplayed()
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
