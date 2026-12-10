package com.nuvio.app.features.livetv.ui.sports

import android.app.Application
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.sports.*
import io.mockk.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals

/** Use the actual team ModalBottomSheet, including its dialog-owned Back dispatcher/scrim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SportsPlayersSheetTest {
    @get:Rule val compose = createComposeRule()
    private val profile = MutableStateFlow(1)
    private val team = TeamInfo("basketball/nba", "A", "Example Team", "Example Team", "EX", null, null, null, null)
    private val mounted = mutableStateOf(true)
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private val roster = SportsRoster(listOf(SportsPlayer("1", "Alex Example", bio = "Player biography."), SportsPlayer("2", "Case Example")))
    private val actions = SportsActions(onPlay = { _, _ -> }, onPlayCatchup = { _, _ -> }, onOpenGame = {}, onOpenLeague = {})

    @Before fun setup() {
        mockkObject(LiveTvPreferences, SportsRepository, SportsPlayerRepository)
        every { LiveTvPreferences.activeProfile } returns profile
        every { SportsRepository.follows } returns MutableStateFlow(SportsFollows())
        every { SportsRepository.settings } returns MutableStateFlow(SportsSettings())
        coEvery { SportsRepository.teamGames(team) } returns emptyList()
        coEvery { SportsPlayerRepository.roster(team, 1) } returns roster
    }
    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        unmockkObject(SportsPlayerRepository, SportsRepository, LiveTvPreferences)
    }

    private fun systemBack() {
        compose.runOnIdle {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog())
            assertTrue(dialog.isShowing)
            (dialog as OnBackPressedDispatcherOwner).onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
    }

    @Test fun systemBackNavigatesProfileThenRosterWithoutHidingTheDialogAndFinallyDismissesTheTeam() {
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) TeamSheet(team, actions) { mounted.value = false }
        } } }
        compose.onNodeWithText("Players").performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Alex Example").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Alex Example").performClick()
        compose.onNodeWithText("Player biography.").assertExists()
        systemBack()
        compose.onNodeWithText("Case Example").assertExists()
        compose.runOnIdle { assertTrue(mounted.value); assertTrue(ShadowDialog.getLatestDialog().isShowing) }
        systemBack()
        compose.onNodeWithText("Players").assertExists()
        compose.runOnIdle { assertTrue(mounted.value); assertTrue(ShadowDialog.getLatestDialog().isShowing) }
        systemBack()
        compose.runOnIdle { assertFalse(mounted.value) }
    }

    @Test fun scrimDismissalRemovesTheWholeOwnerAndCancelsItsLoadingRosterWaiter() {
        val started = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        coEvery { SportsPlayerRepository.roster(team, 1) } coAnswers {
            started.set(true)
            try { awaitCancellation() } finally { cancelled.set(true) }
        }
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) TeamSheet(team, actions) { mounted.value = false }
        } } }
        compose.onNodeWithText("Players").performClick()
        compose.waitUntil(3_000) {
            // Query actual dialog composition to flush the lifecycle-started roster effect.
            compose.onAllNodesWithText("Example Team").fetchSemanticsNodes().isNotEmpty() && started.get()
        }
        compose.onNodeWithContentDescription("Close sheet").performClick()
        compose.waitUntil(3_000) {
            val removed = compose.onAllNodesWithText("Example Team").fetchSemanticsNodes().isEmpty()
            removed && !mounted.value && cancelled.get()
        }
        compose.onNodeWithText("Example Team").assertDoesNotExist()
        compose.runOnIdle { assertFalse(mounted.value); assertTrue(cancelled.get()) }
    }

    @Test fun sameTeamProfileSwitchCancelsTheOldRosterWithoutAcquiringItForTheNewProfile() {
        val started = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        coEvery { SportsPlayerRepository.roster(team, 1) } coAnswers {
            started.set(true)
            try { awaitCancellation() } finally { cancelled.set(true) }
        }
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) TeamSheet(team, actions) { mounted.value = false }
        } } }
        compose.onNodeWithText("Players").performClick()
        compose.waitUntil(3_000) {
            compose.onAllNodesWithText("Example Team").fetchSemanticsNodes().isNotEmpty() && started.get()
        }
        compose.runOnIdle { profile.value = 2 }
        compose.waitUntil(3_000) {
            compose.onAllNodesWithText("Players").fetchSemanticsNodes().isNotEmpty() && cancelled.get()
        }
        compose.onNodeWithText("Player biography.").assertDoesNotExist()
        coVerify(exactly = 1) { SportsPlayerRepository.roster(team, 1) }
        coVerify(exactly = 0) { SportsPlayerRepository.roster(team, 2) }
        compose.runOnIdle { assertEquals(2, profile.value); assertTrue(cancelled.get()) }
    }

    @Test fun retainedTeamRosterCannotRebindItsCapturedOwnerBeforeItsParentDisposes() {
        val started = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        coEvery { SportsPlayerRepository.roster(team, 1) } coAnswers {
            started.set(true)
            try { awaitCancellation() } finally { cancelled.set(true) }
        }
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) SportsTeamPlayers(team, null, onPick = {}, onBack = {})
        } } }
        compose.waitUntil(3_000) {
            compose.onAllNodesWithText("Example Team").fetchSemanticsNodes().isNotEmpty() && started.get()
        }
        compose.runOnIdle { profile.value = 2 }
        compose.waitUntil(3_000) {
            compose.onAllNodesWithText("Example Team").fetchSemanticsNodes().isNotEmpty() && cancelled.get()
        }
        compose.onNodeWithText("Player biography.").assertDoesNotExist()
        coVerify(exactly = 1) { SportsPlayerRepository.roster(team, 1) }
        coVerify(exactly = 0) { SportsPlayerRepository.roster(team, 2) }
    }
}
