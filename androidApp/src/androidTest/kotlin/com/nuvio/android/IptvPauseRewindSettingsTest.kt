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
class IptvPauseRewindSettingsTest {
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

    @Test fun pauseControlsFollowTheirMasterAndKeepTheirChoiceAcrossReopeningSettings() {
        openSettings()
        val master = "Pause and rewind live TV"
        val wasOn = storedToggle(master)
        try {
            setToggle(master, false)
            toggle(master).assertIsOff()
            toggle("Rewind from when I tuned in").assertIsNotEnabled()
            screenshot("pause-controls-off.png")
            toggle(master).performClick()
            awaitToggle(master, true)
            toggle(master).assertIsOn()
            toggle("Rewind from when I tuned in").assertIsEnabled()
            compose.onNodeWithText("Time to keep").performScrollTo().performClick()
            compose.onNodeWithText("30 minutes").assertExists()
            screenshot("rewind-duration.png")
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            awaitToggle(master, true)
            toggle(master).assertIsOn()
            openSettings()
            awaitToggle(master, true)
            toggle(master).assertIsOn()
        } finally {
            setToggle(master, wasOn)
        }
    }

    @Test fun realAndroidPlaylistReplacementKeepsConcurrentReadersOnCompleteVersions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = File(context.cacheDir, "iptv-playlist-${UUID.randomUUID()}").apply { check(mkdir()) }
        val target = File(base, "index.m3u8")
        val old = "#EXTM3U\n" + "#EXTINF:2.000,\nold.ts\n".repeat(100)
        val next = "#EXTM3U\n" + "#EXTINF:2.000,\nnew.ts\n".repeat(100)
        val writer = Class.forName("com.nuvio.app.features.livetv.player.LivePlaylistWriter")
        val instance = writer.getField("INSTANCE").get(null)
        val write = writer.getDeclaredMethod("write", File::class.java, kotlin.jvm.functions.Function1::class.java)
        fun publish(text: String) {
            val content: (java.io.Writer) -> Unit = { it.write(text) }
            write.invoke(instance, target, content)
        }
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val started = java.util.concurrent.CountDownLatch(1)
        publish(old)
        val reader = Thread({
            try {
                while (running.get()) {
                    val text = target.readText()
                    check(text == old || text == next) { "Reader observed a partial playlist" }
                    reads.incrementAndGet(); started.countDown()
                }
            } catch (error: Throwable) { failure.set(error); started.countDown() }
        }, "owned-playlist-reader").apply { isDaemon = true; start() }
        try {
            assertTrue(started.await(3, java.util.concurrent.TimeUnit.SECONDS))
            repeat(100) { publish(if (it % 2 == 0) next else old) }
            running.set(false); reader.join(3_000)
            assertFalse(reader.isAlive)
            failure.get()?.let { throw AssertionError("Native playlist reader failed", it) }
            assertTrue(reads.get() > 0)
            assertTrue(target.readText() == old)
        } finally {
            running.set(false); reader.join(3_000)
            check(!reader.isAlive)
            check(base.parentFile.canonicalFile == context.cacheDir.canonicalFile)
            base.deleteRecursively()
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
