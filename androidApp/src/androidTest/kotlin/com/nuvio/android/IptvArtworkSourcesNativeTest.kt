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
class IptvArtworkSourcesNativeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun openSettings() = compose.runOnUiThread {
        compose.activity.setContent { NuvioTheme { SettingsScreen(initialPageName = "LiveTv") } }
    }

    @Test fun artworkChoicesUseNativeSelectionAndRestoreTheOriginalChoice() {
        openSettings()
        compose.onNodeWithText("On Demand Options").performScrollTo().performClick()
        val labels = listOf("TMDB", "My addons", "Provider")
        fun option(label: String) = compose.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
        fun openArtwork() {
            if (labels.none { compose.onAllNodes(hasText(it) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).fetchSemanticsNodes().isNotEmpty() })
                compose.onNodeWithText("Artwork").performScrollTo().performClick()
        }
        openArtwork()
        val original = labels.single { compose.onAllNodes(hasText(it) and isSelected()).fetchSemanticsNodes().size == 1 }
        fun select(label: String) {
            openArtwork(); option(label).performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).fetchSemanticsNodes().isEmpty()
            }
        }
        try {
            labels.forEachIndexed { index, label ->
                select(label); openArtwork(); option(label).assertIsSelected()
                screenshot("on-demand-artwork-$index.png")
            }
        } finally {
            select(original)
            compose.onNodeWithText("Done").performClick()
        }
        compose.onNodeWithText("On Demand Options").assertIsDisplayed()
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
