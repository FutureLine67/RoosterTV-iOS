package com.nuvio.app.features.livetv.home

import android.app.Application
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvPreferencesStore
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.sports.SportsRepository
import com.nuvio.app.features.livetv.sports.SportsSettings
import com.nuvio.app.features.livetv.ui.LiveTvListState
import com.nuvio.app.features.livetv.ui.LiveTvViewState
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Exercise the actual modal dialog dispatcher/scrim and its real per-profile row writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalMaterial3Api::class)
class HomeRowSheetLifecycleTest {
    @get:Rule val compose = createComposeRule()
    private val preferences = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
    private val profile = MutableStateFlow(1)
    private val mounted = mutableStateOf(true)
    private val row = HomeLiveRow("copied-id", HomeLiveRow.KIND_SPORTS, "", title = "Evening", after = "continue")
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    @Before fun setup() {
        preferences.editHomeRows { HomeLiveRow.encode(listOf(row)) }
        preferences.onProfileChanged(2)
        preferences.editHomeRows { HomeLiveRow.encode(listOf(row.copy(title = "Second profile"))) }
        preferences.onProfileChanged(1)
        mockkObject(LiveTvPreferences, OnDemandRepository, LiveTvViewState, SportsRepository, ParentalControls, HomeCatalogSettingsRepository)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.homeRowsJson } returns flowOf(null)
        every { LiveTvPreferences.settings } returns MutableStateFlow(preferences.currentSettings())
        every { LiveTvPreferences.userState } returns MutableStateFlow(LiveUserState())
        every { LiveTvPreferences.playlists } returns MutableStateFlow(emptyList())
        every { LiveTvPreferences.editHomeRows(any<Int>(), any()) } answers {
            preferences.editHomeRows(firstArg(), secondArg())
        }
        every { OnDemandRepository.version } returns MutableStateFlow(0)
        every { LiveTvViewState.list } returns MutableStateFlow(LiveTvListState())
        every { SportsRepository.settings } returns MutableStateFlow(SportsSettings())
        every { ParentalControls.unlocked } returns MutableStateFlow(emptySet())
        every { HomeCatalogSettingsRepository.placeAtTopWhenAdded(any()) } just Runs
        mockkObject(HomeLiveRows)
        every { HomeLiveRows.names } returns MutableStateFlow(mapOf(row.id to "Evening"))
    }

    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        unmockkObject(HomeLiveRows, HomeCatalogSettingsRepository, ParentalControls, SportsRepository, LiveTvViewState, OnDemandRepository, LiveTvPreferences)
    }

    private fun showEdit() {
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) HomeRowEditSheet(row) { mounted.value = false }
        } } }
    }

    private fun systemBack() {
        compose.runOnIdle {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog())
            assertTrue(dialog.isShowing)
            (dialog as OnBackPressedDispatcherOwner).onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
    }

    private fun rows(): List<HomeLiveRow> {
        // Read through the actual profile view rather than guessing matched-profile wire keys.
        var json: String? = null
        preferences.editHomeRows { old -> json = old; old.orEmpty() }
        return HomeLiveRow.decode(json)
    }

    /** Observe the real Material state retained by its scrim callback. This test-only,
     * bounded capture walk avoids a product parameter or a synthetic dismissal path. */
    private fun actualSheetState(): SheetState {
        val click = compose.onNodeWithContentDescription("Close sheet").fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action!!
        val pending = ArrayDeque<Pair<Any, Int>>().apply { add(click to 0) }
        val seen = IdentityHashMap<Any, Boolean>()
        while (pending.isNotEmpty() && seen.size < 64) {
            val (value, depth) = pending.removeFirst()
            if (seen.put(value, true) != null) continue
            if (value is SheetState) return value
            if (depth >= 8) continue
            if (value is State<*>) {
                value.value?.let { pending.add(it to depth + 1) }
            } else if (value is Function<*>) {
                var type: Class<*>? = value.javaClass
                while (type != null && type != Any::class.java) {
                    for (field in type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }) {
                        val captured = runCatching { field.isAccessible = true; field.get(value) }.getOrNull()
                        if (captured is SheetState || captured is State<*> || captured is Function<*>)
                            pending.add(captured to depth + 1)
                    }
                    type = type.superclass
                }
            }
        }
        error("Real scrim no longer exposes its Material SheetState capture: ${seen.keys.map { it.javaClass.name }}")
    }

    private fun awaitExpandedSheet(): SheetState {
        compose.waitForIdle()
        val sheet = actualSheetState()
        compose.mainClock.advanceTimeUntil(3_000) {
            sheet.currentValue == SheetValue.Expanded && sheet.targetValue == SheetValue.Expanded && !sheet.isAnimationRunning
        }
        println("Home pre-dismiss: current=${sheet.currentValue}, target=${sheet.targetValue}, animating=${sheet.isAnimationRunning}, clock=${compose.mainClock.currentTime}")
        return sheet
    }

    @Test fun nestedSystemBackReturnsToEditorThenOuterBackSavesAndClosesTheActualDialog() {
        showEdit()
        compose.onNode(hasSetTextAction()).performTextReplacement("Updated evening")
        compose.onNodeWithText("Sports & leagues").performClick()
        compose.onNodeWithText("Live now: all sports").assertIsSelected()
        systemBack()
        compose.onNodeWithText("Done").assertExists()
        compose.runOnIdle { assertTrue(mounted.value); assertTrue(ShadowDialog.getLatestDialog().isShowing) }
        systemBack()
        compose.runOnIdle {
            assertFalse(mounted.value)
            assertEquals(listOf(row.copy(title = "Updated evening")), rows())
        }
    }

    @Test fun scrimAccessibilityDismissalFromNestedPickerSavesTheDraftAndRemovesTheWholeOwner() {
        showEdit()
        awaitExpandedSheet()
        compose.onNode(hasSetTextAction()).performTextReplacement("Saved from scrim")
        compose.onNodeWithText("Sports & leagues").performClick()
        compose.onNodeWithText("Live now: all sports").assertIsSelected()
        val sheet = awaitExpandedSheet()
        // The scrim spans the whole window. Its center is covered by this tall sheet,
        // so a center-coordinate touch targets sheet content rather than the scrim.
        // Invoke the real scrim accessibility action, which owns Material's hide callback.
        compose.onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        try {
            // Query the actual dialog to complete its hide/composition boundary, as opposed
            // to polling a plain callback flag while Material's hide is still queued.
            compose.waitUntil(3_000) {
                compose.onAllNodesWithContentDescription("Close sheet").fetchSemanticsNodes().isEmpty() && !mounted.value
            }
        } finally {
            println("Home scrim: mounted=${mounted.value}, dialogShowing=${ShadowDialog.getLatestDialog()?.isShowing}, current=${sheet.currentValue}, target=${sheet.targetValue}, animating=${sheet.isAnimationRunning}, lifecycle=${lifecycleOwner.lifecycle.currentState}, clock=${compose.mainClock.currentTime}")
        }
        compose.runOnIdle {
            assertFalse(mounted.value)
            assertEquals(listOf(row.copy(title = "Saved from scrim")), rows())
        }
    }

    @Test fun profileChangeDuringDismissAnimationAndQueuedOldButtonsCannotEditCopiedRowIds() {
        showEdit()
        compose.onNode(hasSetTextAction()).performTextReplacement("Wrong profile title")
        val done = compose.onNodeWithText("Done").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val remove = compose.onNodeWithText("Remove this row").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.onNodeWithText("Remove this row").performScrollTo()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Remove this row").performClick()
        // Queue both old product actions while their Modifier nodes are still attached.
        // A detached Compose semantics node rejects the synthetic click before our guard runs.
        compose.runOnIdle { preferences.onProfileChanged(2); profile.value = 2; done(); remove() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(mounted.value)
            assertEquals(listOf(row.copy(title = "Second profile")), rows())
            preferences.onProfileChanged(1)
            assertEquals(listOf(row), rows())
        }
    }

    @Test fun addSheetNestedBackKeepsTheDialogAndOldAddCallbackCannotAddAfterProfileSwitch() {
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) HomeRowAddSheet { mounted.value = false }
        } } }
        compose.onNodeWithText("Live now: one league or sport").performScrollTo().performClick()
        systemBack()
        compose.onNodeWithText("Add a row").assertExists()
        compose.runOnIdle { assertTrue(ShadowDialog.getLatestDialog().isShowing) }
        val add = compose.onNodeWithText("Live now: all sports").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { preferences.onProfileChanged(2); profile.value = 2; add() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(mounted.value)
            assertEquals(listOf(row.copy(title = "Second profile")), rows())
        }
        verify(exactly = 0) { HomeCatalogSettingsRepository.placeAtTopWhenAdded(any()) }
    }
}
