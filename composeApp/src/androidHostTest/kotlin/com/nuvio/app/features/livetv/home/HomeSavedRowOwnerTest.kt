package com.nuvio.app.features.livetv.home

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileState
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

/** Uses the production saved-row owner with real composition/lifecycle and native click. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeSavedRowOwnerTest {
    @get:Rule val compose = createComposeRule()
    private val profile = MutableStateFlow(1)
    private val account = MutableStateFlow(ProfileState(activeProfile = NuvioProfile("profile-one", "account-one", 1)))
    private val active = mutableStateOf(true)
    private val mounted = mutableStateOf(true)
    private var generation = 1L
    private var clicked = 0
    private var captured: () -> Unit = {}
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    @Before fun setup() {
        mockkObject(LiveTvPreferences, ProfileRepository)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.activeProfileGeneration } answers { generation }
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { ProfileRepository.state } returns account
    }
    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }; compose.waitForIdle()
        unmockkObject(ProfileRepository, LiveTvPreferences)
    }
    private fun show() {
        compose.setContent { NuvioTheme {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner, LocalScreenActive provides active.value) {
                if (mounted.value) {
                    val owner = rememberHomeSavedRowOwner()
                    val action = { owner.perform { clicked++ } }
                    SideEffect { captured = action }
                    TextButton(onClick = action) { Text("Open saved") }
                }
            }
        } }
        compose.waitForIdle()
    }

    @Test fun queuedOldProfileActionIsRejectedBeforeRecompositionAndNewOwnerStillWorks() {
        show()
        compose.runOnIdle {
            val old = captured
            profile.value = 2; generation++
            account.value = ProfileState(activeProfile = NuvioProfile("profile-two", "account-one", 2))
            old()
            assertEquals(0, clicked)
        }
        compose.waitForIdle(); compose.onNodeWithText("Open saved").performClick()
        assertEquals(1, clicked)
    }

    @Test fun accountReplacementWithTheSameNumericProfileCannotReuseAnOldCardOwner() {
        show()
        compose.runOnIdle {
            val old = captured
            account.value = ProfileState(activeProfile = NuvioProfile("profile-other", "account-other", 1))
            old(); assertEquals(0, clicked)
        }
        compose.waitForIdle(); compose.onNodeWithText("Open saved").performClick()
        assertEquals(1, clicked)
    }

    @Test fun accountAwayAndBackBeforeRecompositionCannotReviveTheOldRenderedCallback() {
        show()
        compose.runOnIdle {
            val old = captured
            val before = account.value
            account.value = ProfileState(activeProfile = NuvioProfile("profile-other", "account-other", 1))
            account.value = before.copy()
            old(); assertEquals(0, clicked)
            // A real subsequent profile presentation update can render a fresh owner.
            account.value = before.copy(activeProfile = before.activeProfile!!.copy(name = "Refreshed"))
        }
        compose.waitForIdle(); compose.onNodeWithText("Open saved").performClick()
        assertEquals(1, clicked)
    }

    @Test fun retainedInactiveOrDisposedCardCannotNavigateAndActualLifecycleIsCheckedImmediately() {
        show()
        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.CREATED; captured(); assertEquals(0, clicked) }
        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.RESUMED; active.value = false }
        compose.waitForIdle(); compose.runOnIdle { captured(); assertEquals(0, clicked) }
        var old: () -> Unit = {}
        compose.runOnIdle { old = captured; mounted.value = false }
        compose.waitForIdle(); compose.runOnIdle { old(); assertEquals(0, clicked) }
    }
}
