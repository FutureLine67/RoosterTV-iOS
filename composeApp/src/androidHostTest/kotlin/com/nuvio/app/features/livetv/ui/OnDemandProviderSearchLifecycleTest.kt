package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.ui.PosterCardStyleUiState
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.VodCategory
import com.nuvio.app.features.livetv.ondemand.VodItem
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.stalker.StalkerConfig
import com.nuvio.stalker.StalkerContentKind
import com.nuvio.stalker.StalkerStreamRef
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
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Real shared provider widget, newly reachable from Guide, with controlled catalog queries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OnDemandProviderSearchLifecycleTest {
    @get:Rule val compose = createComposeRule()
    private val profile = MutableStateFlow(1)
    private val settings = MutableStateFlow(LiveTvSettings(parentalPin = "1234", lockAdultContent = false))
    private val user = MutableStateFlow(LiveUserState())
    private val provider = PlaylistSource("provider", "Provider", "https://example.invalid/playlist")
    private val playlists = MutableStateFlow(listOf(provider))
    private val version = MutableStateFlow(1)
    private val active = mutableStateOf(true)
    private val mounted = mutableStateOf(true)
    private val query = mutableStateOf("film")
    private val category = VodCategory(provider.id, VodKind.MOVIE, "group", "Adult films", 1)
    private val item = VodItem(provider.id, VodKind.MOVIE, "one", "Provider film", null, category.id, "mp4", null, null, null, 0L)
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private val actions = OnDemandActions(onPlay = {}, onOpenDetails = { _, _, _ -> }, onSeeAll = { _, _, _ -> }, onOpenStreams = {}, onOpenCatalog = {})
    private val events = CopyOnWriteArrayList<String>()

    @Before fun setup() {
        mockkObject(LiveTvPreferences, ProfileRepository, OnDemandRepository, PosterCardStyleRepository)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.settings } returns settings
        every { LiveTvPreferences.userState } returns user
        every { LiveTvPreferences.playlists } returns playlists
        every { LiveTvPreferences.currentSettings() } answers { settings.value }
        every { LiveTvPreferences.currentUserState() } answers { user.value }
        every { LiveTvPreferences.currentPlaylists() } answers { playlists.value }
        every { LiveTvPreferences.titleMatchFixes } returns MutableStateFlow("")
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { OnDemandRepository.version } returns version
        coEvery { OnDemandRepository.categories(any()) } answers { if (firstArg<VodKind>() == VodKind.MOVIE) listOf(category) else emptyList() }
        coEvery { OnDemandRepository.search(any(), any(), any(), any(), any(), any()) } answers {
            if (firstArg<VodKind>() == VodKind.MOVIE) listOf(item) else emptyList()
        }
        coEvery { OnDemandRepository.match(any()) } returns null
        coEvery { OnDemandRepository.info(any()) } returns null
        every { PosterCardStyleRepository.ensureLoaded() } just Runs
        every { PosterCardStyleRepository.uiState } returns MutableStateFlow(PosterCardStyleUiState())
        ParentalControls.relock()
        OnDemandSearchBridge.actions = actions
    }

    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        OnDemandSearchBridge.actions = null
        ParentalControls.relock()
        unmockkObject(PosterCardStyleRepository, OnDemandRepository, ProfileRepository, LiveTvPreferences)
    }

    private fun show() {
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner, LocalScreenActive provides active.value) {
                    SideEffect { events += "composed active=${active.value} mounted=${mounted.value} profile=${profile.value} version=${version.value} lifecycle=${lifecycleOwner.lifecycle.currentState}" }
                    if (mounted.value) OnDemandSearchRows(query.value)
                }
            }
        }
    }

    private fun awaitPoster() {
        compose.waitUntil(3_000) { compose.onAllNodesWithText(item.name).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun posterCallback(): () -> Boolean = compose.onNode(hasText(item.name) and hasClickAction())
        .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!

    @Test fun onDemandResultsRemainAvailableWithTheLiveTvMenuHiddenAndStopWhenOnDemandIsDisabled() {
        settings.value = settings.value.copy(showInSidebar = false, onDemandEnabled = true)
        show(); awaitPoster()
        val beforeDisable = posterCallback()
        compose.runOnIdle { settings.value = settings.value.copy(onDemandEnabled = false); beforeDisable() }
        compose.waitForIdle()
        compose.onNodeWithText(item.name).assertDoesNotExist()
        coVerify(exactly = 0) { OnDemandRepository.info(any()) }
    }

    @Test fun sameQueryParentalPolicyChangesRemoveResultsAndRejectQueuedPostersBeforeRecomposition() {
        show(); awaitPoster()
        val beforeManualLock = posterCallback()
        compose.runOnIdle { user.value = user.value.copy(lockedGroups = setOf("vod:${category.uid}")); beforeManualLock() }
        compose.waitForIdle()
        compose.onNodeWithText(item.name).assertDoesNotExist()
        compose.waitUntil(3_000) {
            runCatching { coVerify { OnDemandRepository.search(VodKind.MOVIE, "film", match { category.uid in it }, 40, any(), true) }; true }.getOrDefault(false)
        }
        compose.runOnIdle { user.value = LiveUserState() }
        awaitPoster()
        val beforeAdultLock = posterCallback()
        compose.runOnIdle { settings.value = settings.value.copy(lockAdultContent = true); beforeAdultLock() }
        compose.waitForIdle()
        compose.onNodeWithText(item.name).assertDoesNotExist()
        coVerify(exactly = 0) { OnDemandRepository.info(any()) }
    }

    @Test fun hiddenOrReplacedProvidersCannotBeOpenedThroughAnOldPoster() {
        show(); awaitPoster()
        val beforeHidden = posterCallback()
        compose.runOnIdle { user.value = user.value.copy(hiddenPlaylists = setOf(provider.id)); beforeHidden() }
        compose.waitForIdle()
        compose.onNodeWithText(item.name).assertDoesNotExist()
        compose.runOnIdle { user.value = LiveUserState() }
        awaitPoster()
        val beforeReplacement = posterCallback()
        compose.runOnIdle { playlists.value = listOf(provider.copy(enabled = false)); beforeReplacement() }
        compose.waitForIdle()
        compose.onNodeWithText(item.name).assertDoesNotExist()
        coVerify(exactly = 0) { OnDemandRepository.info(any()) }
    }

    @Test fun cachedPortalItemsAreRejectedAfterSameIdPortalOrProviderTypeReplacement() {
        val portal = provider.copy(providerKind = "stalker", stalker = StalkerConfig("https://old.example.invalid/c/", "00:1A:79:00:00:01"))
        val oldItem = item.copy(stalker = StalkerStreamRef(StalkerContentKind.VOD, item.id, "synthetic command",
            sourceIdentity = StalkerGateway.sourceIdentity(portal)))
        playlists.value = listOf(portal)
        coEvery { OnDemandRepository.search(any(), any(), any(), any(), any(), any()) } answers {
            if (firstArg<VodKind>() == VodKind.MOVIE) listOf(oldItem) else emptyList()
        }
        show(); awaitPoster()
        val beforeReplacement = posterCallback()
        compose.runOnIdle {
            playlists.value = listOf(portal.copy(stalker = portal.stalker!!.copy(portalUrl = "https://new.example.invalid/c/")))
            beforeReplacement()
        }
        compose.waitForIdle()
        compose.waitUntil(3_000) {
            runCatching { coVerify(atLeast = 2) { OnDemandRepository.search(VodKind.MOVIE, any(), any(), any(), any(), any()) }; true }.getOrDefault(false)
        }
        compose.onNodeWithText(item.name).assertDoesNotExist()
        compose.runOnIdle { playlists.value = listOf(provider) }
        compose.waitForIdle()
        compose.waitUntil(3_000) {
            runCatching { coVerify(atLeast = 3) { OnDemandRepository.search(VodKind.MOVIE, any(), any(), any(), any(), any()) }; true }.getOrDefault(false)
        }
        compose.onNodeWithText(item.name).assertDoesNotExist()
        coVerify(exactly = 0) { OnDemandRepository.info(any()) }
    }

    @Test fun queryReplacementProfileAdmissionAndFullRemovalRetireOldProviderCards() {
        show(); awaitPoster()
        compose.runOnIdle { query.value = "new film" }
        compose.waitForIdle()
        awaitPoster()
        val oldProfile = posterCallback()
        compose.runOnIdle { profile.value = 2; oldProfile() }
        compose.waitForIdle()
        awaitPoster()
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        compose.onNodeWithText(item.name).assertDoesNotExist()
        coVerify(exactly = 0) { OnDemandRepository.info(any()) }
    }

    @Test fun retainedTabBackgroundLifecycleAndOwnerRemovalCancelBothActualQueryEffects() {
        val started = AtomicInteger()
        val stopped = AtomicInteger()
        coEvery { OnDemandRepository.search(any(), any(), any(), any(), any(), any()) } coAnswers {
            val kind = firstArg<VodKind>()
            started.incrementAndGet()
            events += "start kind=$kind active=${active.value} lifecycle=${lifecycleOwner.lifecycle.currentState}"
            try { awaitCancellation() } finally {
                stopped.incrementAndGet()
                events += "stop kind=$kind active=${active.value} lifecycle=${lifecycleOwner.lifecycle.currentState}"
            }
        }
        fun awaitCount(counter: AtomicInteger, expected: Int, phase: String) {
            try {
                // Advance pending real recomposition, then await both owned query effects.
                compose.waitForIdle()
                compose.waitUntil(3_000) { ShadowLooper.idleMainLooper(); counter.get() == expected }
            } finally {
                println("Provider $phase: starts=${started.get()} stops=${stopped.get()} expected=$expected events=${events.joinToString(" | ")}")
            }
        }
        show()
        awaitCount(started, 2, "initial start")
        compose.runOnIdle { active.value = false }
        awaitCount(stopped, 2, "inactive retirement")
        compose.runOnIdle { active.value = true }
        awaitCount(started, 4, "retained-tab restart")
        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.CREATED }
        awaitCount(stopped, 4, "background retirement")
        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.RESUMED }
        awaitCount(started, 6, "foreground restart")
        compose.runOnIdle { mounted.value = false }
        awaitCount(stopped, 6, "owner removal")
        assertEquals(6, started.get())
        assertTrue(stopped.get() == started.get())
    }
}
