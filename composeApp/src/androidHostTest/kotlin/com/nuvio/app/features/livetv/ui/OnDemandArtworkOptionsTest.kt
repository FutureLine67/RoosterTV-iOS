package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class OnDemandArtworkOptionsTest {
    @get:Rule val compose=createComposeRule()
    private val settings=MutableStateFlow(LiveTvSettings())
    @Before fun setup(){
        mockkObject(LiveTvPreferences)
        every{LiveTvPreferences.settings} returns settings
        every{LiveTvPreferences.updateSettings(any())} answers {
            settings.value=firstArg<(LiveTvSettings)->LiveTvSettings>().invoke(settings.value)
        }
        compose.setContent { NuvioTheme { OnDemandArtworkOptionsContent() } }
    }
    @After fun cleanup(){unmockkObject(LiveTvPreferences)}

    @Test fun nativeOptionsSelectAllThreeModesAndKeepTheSelectedSource(){
        for((label,source) in listOf("My addons" to "ADDONS","Provider" to "PROVIDER","TMDB" to "TMDB")){
            compose.onNodeWithText("Artwork").performClick()
            compose.onNode(hasText(label) and hasAnyAncestor(isDialog())).performClick()
            compose.runOnIdle{assertEquals(source,settings.value.onDemandArtworkSource)}
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText("Artwork").performClick()
            compose.onNode(hasText(label) and hasAnyAncestor(isDialog())).assertIsSelected()
            compose.onNodeWithText("Cancel").performClick()
        }
    }

    @Test fun realDialogBackClosesWithoutChangingTheSource(){
        compose.onNodeWithText("Artwork").performClick()
        compose.runOnIdle{(ShadowDialog.getLatestDialog() as OnBackPressedDispatcherOwner).onBackPressedDispatcher.onBackPressed()}
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle{assertEquals("TMDB",settings.value.onDemandArtworkSource)}
    }
}
