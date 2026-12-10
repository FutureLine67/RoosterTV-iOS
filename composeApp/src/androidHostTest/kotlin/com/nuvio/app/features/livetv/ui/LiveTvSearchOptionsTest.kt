package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvPreferencesStore
import com.nuvio.app.features.livetv.model.LiveTvSettings
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The real native settings entry/dialog, backed by an isolated real preference store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LiveTvSearchOptionsTest {
    @get:Rule val compose = createComposeRule()
    private val preferences = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
    private val settings = MutableStateFlow(preferences.currentSettings())
    private val live = "Live TV channels and guide"
    private val vod = "On Demand"
    private val catalog = "Installed addons and media servers"

    @Before fun setup() {
        mockkObject(LiveTvPreferences)
        every { LiveTvPreferences.settings } returns settings
        every { LiveTvPreferences.updateSettings(any()) } answers {
            preferences.updateSettings(firstArg<(LiveTvSettings) -> LiveTvSettings>())
            settings.value = preferences.currentSettings()
        }
    }
    @After fun cleanup() { unmockkObject(LiveTvPreferences) }

    @Test fun theReachableDialogReordersActualSectionsAndKeepsBoundaryButtonsDisabled() {
        compose.setContent { NuvioTheme { LiveTvSearchOptionsRow(isTablet = false) } }
        compose.onNodeWithText("Search options").performClick()
        compose.onNodeWithContentDescription("Move $live up").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Move $live down").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Move $vod up").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Move $catalog up").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Move $live down").assertIsNotEnabled()
        compose.runOnIdle { assertEquals("ondemand,catalog,live", preferences.currentSettings().searchOrder) }
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Result order across search").assertDoesNotExist()
        compose.onNodeWithText("Search options").assertExists()
    }

    @Test fun guideSourceSwitchesUseTheRealPortablePreferenceWithoutChangingOnDemandFlags() {
        val dismissed = mutableStateOf(false)
        compose.setContent { NuvioTheme { if (!dismissed.value) LiveTvSearchOptionsDialog { dismissed.value = true } } }
        compose.onNode(hasText(live) and hasClickAction()).performClick()
        compose.onNode(hasText("My provider movies and series") and hasClickAction()).performClick()
        compose.onNode(hasText(catalog) and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle {
            val selected = preferences.currentSettings()
            assertFalse(selected.guideSearchLive)
            assertTrue(selected.guideSearchOnDemand)
            assertTrue(selected.guideSearchCatalog)
            assertTrue(selected.onDemandSearchOnDemand)
            assertFalse(selected.onDemandSearchLive)
            assertFalse(selected.onDemandSearchCatalog)
            assertEquals(listOf(LiveTvSearchSource.ON_DEMAND, LiveTvSearchSource.CATALOG), liveTvSearchSources(selected, LiveTvSearchOrigin.GUIDE))
        }
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertTrue(dismissed.value) }
        compose.onNodeWithText("Result order across search").assertDoesNotExist()
    }
}
