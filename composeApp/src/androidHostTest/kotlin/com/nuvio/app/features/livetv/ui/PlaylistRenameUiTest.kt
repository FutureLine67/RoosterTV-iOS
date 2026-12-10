package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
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
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The actual production dropdown + native DialogSurface + input/buttons; no replica controls. */
@RunWith(RobolectricTestRunner::class)
// Match the existing green text-field dialog fixture: explicit width qualifiers loop
// in Robolectric dialog layout (see RenameRecordingDialogTest). Native device UI is separate.
@Config(sdk = [34], application = Application::class, qualifiers = "h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaylistRenameUiTest {
    @get:Rule val compose = createComposeRule()
    private val profile = MutableStateFlow(1)
    private var generation = 0L
    private val states = MutableStateFlow(ProfileState(isLoaded = true,
        activeProfile = NuvioProfile(id = "a", userId = "account-a")))
    private var choices by mutableStateOf(listOf(PlaylistChoice("provider", "Original", "2 groups")))
    private val saves = mutableListOf<Pair<String, String>>()
    private val selections = mutableListOf<String?>()
    private val lifecycleOwner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle get() = registry
    }

    @Before fun setup() {
        mockkObject(LiveTvPreferences, ProfileRepository)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.activeProfileGeneration } answers { generation }
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { ProfileRepository.state } returns states
    }
    @After fun cleanup() { unmockkObject(ProfileRepository, LiveTvPreferences) }

    private fun show(selected: String? = "provider") {
        compose.setContent {
            CompositionLocalProvider(LocalScreenActive provides true, LocalLifecycleOwner provides lifecycleOwner) {
                NuvioTheme {
                    PlaylistDropdown(choices, selected, "2 groups", { selections += it }, compact = true,
                        onRename = { choice, name ->
                            saves += choice.id to name.trim()
                            choices = choices.map { if (it.id == choice.id) it.copy(name = name.trim()) else it }
                            true
                        })
                }
            }
        }
    }
    private fun edit() {
        compose.onNodeWithText("Original").performClick()
        compose.onNodeWithText("Rename: Original").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement(" New name ")
    }

    @Test fun aSinglePlaylistHasAReachableNativeRenameAndSaveKeepsTheFilter() {
        show(selected = null)
        edit()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("New name").assertIsDisplayed()
        compose.onNodeWithText("Save").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf("provider" to "New name"), saves)
            assertTrue(selections.isEmpty(), "Renaming does not change the selected playlist or guide filter")
        }
    }

    @Test fun cancellingTheNativeEditorChangesNeitherLabelNorSelection() {
        show(); edit()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Original").assertIsDisplayed()
        compose.runOnIdle { assertTrue(saves.isEmpty()); assertTrue(selections.isEmpty()) }
    }

    @Test fun queuedSaveCannotFollowAProfileSwitchBeforeTheEditorRecomposes() {
        show(); edit()
        val save = compose.onNodeWithText("Save").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { profile.value = 2; generation++; save() }
        compose.runOnIdle { assertTrue(saves.isEmpty()); assertTrue(selections.isEmpty()) }
    }

    @Test fun sameProfileAccountAwayAndBackCannotReviveAnOldSave() {
        show(); edit()
        val save = compose.onNodeWithText("Save").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val original = states.value
        compose.runOnIdle {
            states.value = original.copy(activeProfile = NuvioProfile(id = "b", userId = "account-b"))
            states.value = original.copy()
            save()
        }
        compose.runOnIdle { assertTrue(saves.isEmpty()) }
    }

    @Test fun aRetainedInactiveScreenCannotCommitAQueuedName() {
        show(); edit()
        val save = compose.onNodeWithText("Save").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { lifecycleOwner.registry.currentState = Lifecycle.State.CREATED; save() }
        compose.runOnIdle { assertTrue(saves.isEmpty()); assertTrue(selections.isEmpty()) }
    }
}
