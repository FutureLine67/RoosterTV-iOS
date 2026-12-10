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
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonsUiState
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.ondemand.OnDemandCatalogResults
import com.nuvio.app.features.livetv.ondemand.OnDemandCatalogRow
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.onDemandCatalogSearch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.ServersUiState
import io.mockk.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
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

/** Actual catalog widget lifetime and poster callbacks; requests are controlled test flows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OnDemandCatalogSearchLifecycleTest {
    @get:Rule val compose = createComposeRule()
    private val profile = MutableStateFlow(1)
    private val settings = MutableStateFlow(LiveTvSettings())
    private val active = mutableStateOf(true)
    private val mounted = mutableStateOf(true)
    private val query = mutableStateOf("film")
    private val opened = ArrayList<MetaPreview>()
    private val starts = AtomicInteger()
    private val stops = AtomicInteger()
    private val events = CopyOnWriteArrayList<String>()
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private val actions = OnDemandActions(onPlay = {}, onOpenDetails = { _, _, _ -> }, onSeeAll = { _, _, _ -> }, onOpenStreams = {}, onOpenCatalog = { opened += it })

    @Before fun setup() {
        mockkObject(LiveTvPreferences, ProfileRepository, AddonRepository, ServerRepository, PosterCardStyleRepository)
        mockkStatic("com.nuvio.app.features.livetv.ondemand.OnDemandSearchKt")
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.settings } returns settings
        every { LiveTvPreferences.currentSettings() } answers { settings.value }
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { AddonRepository.uiState } returns MutableStateFlow(AddonsUiState())
        every { ServerRepository.uiState } returns MutableStateFlow(ServersUiState())
        every { PosterCardStyleRepository.ensureLoaded() } just Runs
        every { PosterCardStyleRepository.uiState } returns MutableStateFlow(PosterCardStyleUiState())
        every { onDemandCatalogSearch(any(), VodKind.MOVIE, emptyList(), any(), false) } answers {
            val text = firstArg<String>()
            val requestProfile = arg<Int>(3)
            flow {
                starts.incrementAndGet()
                events += "start query=$text profile=$requestProfile active=${active.value} lifecycle=${owner.lifecycle.currentState}"
                try {
                    emit(OnDemandCatalogResults(listOf(OnDemandCatalogRow("result:$text", "Source $text", listOf(MetaPreview("id:$text", "movie", "Result $text"))))))
                    awaitCancellation()
                } finally {
                    stops.incrementAndGet()
                    events += "stop query=$text profile=$requestProfile active=${active.value} lifecycle=${owner.lifecycle.currentState}"
                }
            }
        }
    }
    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        unmockkStatic("com.nuvio.app.features.livetv.ondemand.OnDemandSearchKt")
        unmockkObject(PosterCardStyleRepository, ServerRepository, AddonRepository, ProfileRepository, LiveTvPreferences)
    }

    private fun show() {
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalScreenActive provides active.value) {
                    SideEffect { events += "composed active=${active.value} mounted=${mounted.value} profile=${profile.value} lifecycle=${owner.lifecycle.currentState}" }
                    if (mounted.value) OnDemandCatalogSearchRows(query.value, VodKind.MOVIE, actions)
                }
            }
        }
    }

    private fun awaitCount(counter: AtomicInteger, expected: Int, phase: String) {
        // State mutation is queued by runOnIdle. Complete its real recomposition before
        // waiting for the repeatOnLifecycle request, rather than polling a raw JVM counter.
        try {
            compose.waitForIdle()
            compose.waitUntil(3_000) { ShadowLooper.idleMainLooper(); counter.get() == expected }
        } finally {
            println("Catalog $phase: starts=${starts.get()} stops=${stops.get()} expected=$expected events=${events.joinToString(" | ")}")
        }
    }

    @Test fun backgroundAndInactiveScreensCancelTheirRequestAndResumeOnlyWhenVisible() {
        owner.lifecycle.currentState = Lifecycle.State.CREATED
        show()
        compose.waitForIdle()
        assertEquals(0, starts.get())
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        awaitCount(starts, 1, "foreground start")
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        awaitCount(stops, 1, "background retirement")
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        awaitCount(starts, 2, "foreground restart")
        compose.runOnIdle { active.value = false }
        awaitCount(stops, 2, "inactive retirement")
        compose.onNode(hasText("Result film") and hasClickAction()).assertDoesNotExist()
        compose.runOnIdle { active.value = true }
        awaitCount(starts, 3, "retained-tab restart")
        compose.onNode(hasText("Result film") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf("id:film"), opened.map { it.id }) }
    }

    @Test fun queryReplacementRemovesOldCardsAndAttachedQueuedProfileActionsCannotNavigate() {
        show()
        compose.waitUntil(3_000) { compose.onAllNodes(hasText("Result film") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { query.value = "second" }
        compose.waitForIdle()
        compose.onNode(hasText("Result film") and hasClickAction()).assertDoesNotExist()
        compose.waitUntil(3_000) { compose.onAllNodes(hasText("Result second") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        val current = compose.onNode(hasText("Result second") and hasClickAction()).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { profile.value = 2; current() }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
    }

    @Test fun removingTheSourceSectionCancelsItsOwnerAndRemovesEveryNavigablePoster() {
        show()
        compose.waitUntil(3_000) { compose.onAllNodes(hasText("Result film") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
        awaitCount(stops, 1, "owner removal")
        compose.onNode(hasText("Result film") and hasClickAction()).assertDoesNotExist()
    }
}
