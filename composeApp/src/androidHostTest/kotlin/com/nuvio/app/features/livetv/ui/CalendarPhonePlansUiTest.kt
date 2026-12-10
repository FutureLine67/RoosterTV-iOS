package com.nuvio.app.features.livetv.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Column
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
import com.nuvio.app.features.livetv.calendar.*
import io.mockk.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import com.nuvio.app.features.livetv.model.EpgProgram
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalendarPhonePlansUiTest {
    @get:Rule val compose = createComposeRule()
    private val owner = CalendarPhonePlanOwner.of("user", "profile", 1)!!
    private var currentOwner: CalendarPhonePlanOwner? = owner
    private val active = mutableStateOf(true)
    private val mounted = mutableStateOf(true)
    private var permit = true
    private var disk: String? = null
    private var deferredReason = CalendarPlanRejection.UNAVAILABLE
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private val entry = CalendarEntry("ep|tt123|1|1", CalendarKind.EPISODE, "tt123", "series", "A show", null, null,
        season = 1, episode = 1, airMs = Long.MAX_VALUE - 1, dayMs = 1)
    private val ledger = CalendarPhonePlanLedger({ disk }, { disk != null }, { text, current ->
        if (permit && current()) { disk = text; true } else false
    }, object : CalendarPhonePlanEffects {
        override suspend fun ensure(owner: CalendarPhonePlanOwner, plan: CalendarPhonePlan, entry: CalendarEntry, hit: CalendarGuideHit, current: () -> Boolean) =
            CalendarPlanCommitResult.Rejected(deferredReason)
        override suspend fun cancelRecordings(token: String, current: () -> Boolean) = current()
    }, { "unique-token" })

    @Before fun setup() {
        mockkObject(CalendarPhonePlans, CalendarGuideSessions)
        every { CalendarPhonePlans.available } returns true
        every { CalendarPhonePlans.owner() } answers { currentOwner }
        every { CalendarPhonePlans.ledger } returns ledger
        every { CalendarPhonePlans.state } returns ledger.state
        coEvery { CalendarPhonePlans.add(any(), any(), any(), any()) } coAnswers {
            ledger.add(arg(0), arg(1), arg(2), 1_800_000_000_000L, arg(3))
        }
        coEvery { CalendarPhonePlans.remove(any(), any(), any()) } coAnswers { ledger.remove(arg(0), arg(1), arg(2)) }
    }
    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }; compose.waitForIdle()
        unmockkObject(CalendarGuideSessions, CalendarPhonePlans)
    }
    private fun showActions() = compose.setContent { NuvioTheme {
        CompositionLocalProvider(LocalScreenActive provides active.value, LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) Column { CalendarPhonePlansContent(entry, 1, emptyList()) }
        }
    } }

    @Test fun actualPlanActionsShowOnlyAcknowledgedWaitingAndCanRemoveIt() {
        showActions()
        compose.onNodeWithText("Record when listed").performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Record when listed · Waiting for the guide").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Remove this plan · Record when listed").performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Remove this plan · Record when listed").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Record when listed").assertExists()
        compose.runOnIdle { assertTrue(CalendarPhonePlanCodec.decode(disk!!)!!.isEmpty()) }
    }

    @Test fun failedSaveAndQueuedOldOwnerActionCannotClaimSuccess() {
        permit = false; showActions()
        compose.onNodeWithText("Record when listed").performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Could not save this change. Try again.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Record when listed · Waiting for the guide").assertDoesNotExist()
        val action = compose.onNodeWithText("Remind when listed").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        // Invoke before the attached semantic node is retired, reaching the product owner guard.
        compose.runOnIdle { currentOwner = CalendarPhonePlanOwner.of("other", "profile", 1); action() }
        coVerify(exactly = 0) { CalendarPhonePlans.add(any(), any(), CalendarPhonePlanKind.REMIND, any()) }
        compose.runOnIdle { assertNull(disk) }
    }

    @Test fun matchedGuideWithMissingPermissionShowsTheActualDeferredReason() {
        deferredReason = CalendarPlanRejection.PERMISSION
        showActions()
        compose.onNodeWithText("Remind when listed").performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Remind when listed · Waiting for the guide").fetchSemanticsNodes().isNotEmpty() }
        val hit = CalendarGuideHit("ch", "Channel", null, EpgProgram(Long.MAX_VALUE - 2, Long.MAX_VALUE - 1, "A show"),
            guideStartMs = Long.MAX_VALUE - 2, ownerProfile = 1)
        runBlocking { ledger.process(owner, listOf(entry), mapOf(entry.key to listOf(hit)), 1_800_000_000_000L) { true } }
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Remind when listed · Waiting for alarm or notification permission").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Remind when listed · Waiting for the guide").assertDoesNotExist()
        compose.runOnIdle { assertTrue(CalendarPhonePlanCodec.decode(disk!!)!!.single().done.isEmpty()) }
    }

    @Test fun retainedInactiveConsumerCancelsPlanWorkAndReleasesGuideLeaseThenResumes() {
        val starts = AtomicInteger(); val cancels = AtomicInteger(); val releases = AtomicInteger()
        every { CalendarGuideSessions.acquire() } answers { CalendarGuideLease { releases.incrementAndGet() } }
        coEvery { CalendarPhonePlans.runVisible() } coAnswers {
            starts.incrementAndGet(); try { awaitCancellation() } finally { cancels.incrementAndGet() }
        }
        compose.setContent { NuvioTheme { CompositionLocalProvider(LocalScreenActive provides active.value, LocalLifecycleOwner provides lifecycleOwner) {
            if (mounted.value) CalendarGuideConsumer()
        } } }
        compose.waitUntil(3_000) { compose.runOnIdle { starts.get() == 1 } }
        compose.runOnIdle { active.value = false }
        compose.waitUntil(3_000) { compose.runOnIdle { cancels.get() == 1 && releases.get() == 1 } }
        compose.runOnIdle { active.value = true }
        compose.waitUntil(3_000) { compose.runOnIdle { starts.get() == 2 } }
    }

    @Test fun unsupportedPlatformExposesNoProspectiveActions() {
        every { CalendarPhonePlans.available } returns false
        showActions()
        compose.onNodeWithText("Plans on this phone").assertDoesNotExist()
        coVerify(exactly = 0) { CalendarPhonePlans.add(any(), any(), any(), any()) }
    }
}
