@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.nuvio.app.connect

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectReachabilityTest {
    private val livingRoom = ReceiverSummary("living-room", "Living Room", presence = "online", status = "available")
    private val bedroom = livingRoom.copy(receiverId = "bedroom", name = "Bedroom")
    private val ready = ConnectSnapshot(generation = "generation-1", availability = "ready")
    private val api = mockk<ConnectApi>()

    private fun TestScope.controller() = ConnectController(
        api = api,
        scope = backgroundScope,
        accountToken = { "account" },
        signedIn = { true },
        activeProfileId = { 1 },
        controllerId = "phone",
        installationId = "install",
        installationSecret = "secret",
        nowMs = { 1_000L + currentTime },
    )

    @Test
    fun directoryHidesUnavailableTvsAndConnectionRechecksBeforeSwitching() = runTest {
        val stale = bedroom.copy(receiverId = "unreachable", name = "Unreachable")
        var receivers = listOf(
            livingRoom,
            bedroom,
            stale,
            bedroom.copy(receiverId = "offline", presence = "offline"),
            bedroom.copy(receiverId = "missing", presence = ""),
            bedroom.copy(receiverId = "blocked", blocked = true),
            bedroom.copy(receiverId = "background", status = "background"),
        )
        coEvery { api.directory("account", "phone") } coAnswers { DirectoryResult(receivers) }
        coEvery { api.state("account", livingRoom.receiverId, "phone") } returns ready
        coEvery { api.state("account", stale.receiverId, "phone") } returns ready.copy(availability = "offline")
        coEvery { api.state("account", bedroom.receiverId, "phone") } returnsMany listOf(
            ready, ready.copy(availability = "offline"),
        )

        val controller = controller()
        controller.refreshDirectory()
        assertEquals(listOf(livingRoom, bedroom), controller.snapshot().directory)
        controller.selectReceiver(livingRoom)

        assertFailsWith<ConnectApiException> { controller.selectReceiver(bedroom) }
        assertEquals(listOf(livingRoom), controller.snapshot().directory)
        assertEquals(livingRoom, controller.snapshot().selectedReceiver)
        assertTrue(controller.snapshot().handoffActive)

        receivers = listOf(livingRoom)
        assertFailsWith<ConnectApiException> { controller.selectReceiver(bedroom) }
        coVerify(exactly = 2) { api.state("account", bedroom.receiverId, "phone") }
    }

    @Test
    fun selectedTvRecoversAfterAnInterruptionWithTheSheetClosed() = runTest {
        coEvery { api.directory("account", "phone") } returns DirectoryResult(listOf(livingRoom))
        var temporarilyUnavailable = false
        coEvery { api.state("account", livingRoom.receiverId, "phone") } coAnswers {
            if (temporarilyUnavailable) throw ConnectApiException("AUTH_REQUIRED", "Temporary auth failure.")
            ready
        }

        val controller = controller()
        controller.openSheet()
        controller.selectReceiver(livingRoom)
        controller.closeSheet()
        runCurrent()

        temporarilyUnavailable = true
        advanceTimeBy(12_000)
        runCurrent()
        assertEquals(livingRoom, controller.snapshot().selectedReceiver)
        assertTrue(controller.snapshot().receiverReconnecting)
        assertTrue(controller.snapshot().handoffEnabled)
        assertFalse(controller.snapshot().handoffActive)

        temporarilyUnavailable = false
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(livingRoom, controller.snapshot().selectedReceiver)
        assertFalse(controller.snapshot().receiverReconnecting)
        assertTrue(controller.snapshot().handoffActive)
    }

    @Test
    fun finishedEpisodeRefreshesHistoryAndOnlyItsOriginatingProfileConfirmsAutoplay() = runTest {
        var tvState = ready
        var profileId = 1
        var autoplay = false
        val completedProfiles = mutableListOf<Int>()
        val confirmation = slot<JsonObject>()
        val playing = ConnectCurrentState(
            sessionId = "session-1",
            itemId = "item-1",
            mode = "handoff",
            state = "playing",
            watchConfirmed = true,
            content = buildJsonObject { put("kind", "episode") },
        )
        coEvery { api.directory("account", "phone") } returns DirectoryResult(listOf(livingRoom))
        coEvery { api.state("account", livingRoom.receiverId, "phone") } coAnswers { tvState }
        coEvery { api.waitState("account", any()) } coAnswers { StateResult(snapshot = tvState) }
        coEvery { api.acquire("account", any()) } returns LeaseResult(
            status = "granted",
            lease = LeaseInfo("lease-1", expiresAtMs = 60_000L),
        )
        coEvery { api.prepare("account", any()) } returns PrepareResult("pending-1", status = "prepared")
        coEvery { api.commit("account", any()) } coAnswers {
            tvState = ready.copy(revision = 1, current = playing)
            CommitResult(sessionId = "session-1", itemId = "item-1")
        }
        coEvery { api.confirmAdvance("account", capture(confirmation)) } returns Unit

        val controller = ConnectController(
            api = api,
            scope = backgroundScope,
            accountToken = { "account" },
            signedIn = { true },
            activeProfileId = { profileId },
            controllerId = "phone",
            installationId = "install",
            installationSecret = "secret",
            nowMs = { 1_000L + currentTime },
            autoplayNextEpisodeEnabled = { autoplay },
            onHandoffEpisodeCompleted = { completedProfiles += it },
        )
        controller.selectReceiver(livingRoom)
        controller.sendCurrentStream(
            ConnectTransferIntent(
                mode = "handoff",
                content = ConnectContent("episode", catalogId = "tt2193021", videoId = "tt2193021:5:19", season = 5, episode = 19),
                positionMs = 0L,
                playing = false,
                mediaRef = "media-1",
            ),
        )
        runCurrent()

        val intent = ConnectAdvanceIntent("intent-1", "item-1", "lease-1", expiresAtMs = 5_000L)
        tvState = ready.copy(revision = 2, current = playing.copy(state = "ended", naturalEnded = true, advanceIntent = intent))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf(1), completedProfiles)
        coVerify(exactly = 0) { api.confirmAdvance(any(), any()) }

        autoplay = true
        profileId = 2
        advanceTimeBy(100)
        runCurrent()
        coVerify(exactly = 0) { api.confirmAdvance(any(), any()) }

        profileId = 1
        tvState = tvState.copy(revision = 3, current = tvState.current?.copy(advanceIntent = intent.copy(itemId = "old-item")))
        advanceTimeBy(100)
        runCurrent()
        coVerify(exactly = 0) { api.confirmAdvance(any(), any()) }

        tvState = tvState.copy(revision = 4, current = tvState.current?.copy(advanceIntent = intent))
        advanceTimeBy(300)
        runCurrent()
        coVerify(exactly = 1) { api.confirmAdvance("account", any()) }
        val body = confirmation.captured
        assertEquals("session-1", body["sessionId"]?.jsonPrimitive?.content)
        assertEquals("item-1", body["itemId"]?.jsonPrimitive?.content)
        assertEquals("lease-1", body["leaseId"]?.jsonPrimitive?.content)
        assertEquals("intent-1", body["intentId"]?.jsonPrimitive?.content)
        assertEquals(listOf(1), completedProfiles)
    }

    @Test
    fun codePairingRequiresAReachableGuestTvAndKeepsTheGrantDuringRetry() = runTest {
        coEvery { api.claimGuest("account", any()) } returns GuestGrantResult(
            grantId = "grant",
            receiverId = "guest-tv",
            generation = ready.generation,
            grantToken = "guest-token",
            issuedAtMs = 1_000L,
            idleExpiresAtMs = 25_000L,
            maxExpiresAtMs = 45_000L,
        )
        var tvState = ready.copy(availability = "offline")
        var authInterrupted = false
        coEvery { api.state("guest-token", "guest-tv", null) } coAnswers {
            if (authInterrupted) throw ConnectApiException("AUTH_REQUIRED", "Temporary auth failure.")
            tvState
        }

        val controller = controller()
        assertFailsWith<ConnectApiException> { controller.pairGuest("12345678") }
        assertEquals(null, controller.snapshot().selectedReceiver)

        tvState = ready
        controller.pairGuest("12345678")
        runCurrent()
        authInterrupted = true
        advanceTimeBy(12_000)
        runCurrent()
        assertEquals(ConnectMode.Guest, controller.snapshot().mode)
        assertTrue(controller.snapshot().receiverReconnecting)

        authInterrupted = false
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(controller.snapshot().receiverReconnecting)
        assertEquals("guest-tv", controller.snapshot().selectedReceiver?.receiverId)
    }
}
