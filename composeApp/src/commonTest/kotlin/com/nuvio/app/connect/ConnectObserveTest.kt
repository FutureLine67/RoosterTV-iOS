package com.nuvio.app.connect

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private data class ObservedCall(val method: String, val path: String, val body: String)

private class ObserveTestServer {
    private val recorded = MutableStateFlow<List<ObservedCall>>(emptyList())
    val calls: List<ObservedCall> get() = recorded.value
    var responder: (ObservedCall) -> Pair<HttpStatusCode, String> = { HttpStatusCode.NotFound to "{}" }
    val engine = MockEngine { request ->
        val call = ObservedCall(
            method = request.method.value,
            path = request.url.encodedPath,
            body = (request.body as? TextContent)?.text.orEmpty(),
        )
        recorded.value = recorded.value + call
        val (status, text) = responder(call)
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    fun countPath(suffix: String): Int = recorded.value.count { it.path.endsWith(suffix) }
}

private fun observeOk(result: String): String =
    """{"v":1,"ok":true,"requestId":"rq","serverTimeMs":1800000000000,"result":$result}"""

private fun observeError(code: String, message: String): String =
    """{"v":1,"ok":false,"requestId":"rq","serverTimeMs":1800000000000,"error":{"code":"$code","message":"$message","retryable":false,"retryAfterMs":null,"operationId":"rq"}}"""

private const val OBSERVE_TV_ID = "rcv_couch"
private const val OBSERVE_ACCOUNT_TOKEN = "account-token-12345678901234567890"

private const val OBSERVE_PLAYING_SNAPSHOT =
    """{"snapshot":{"revision":12,"occupancyRevision":3,"generation":"gen_1","availability":"playing","guestGate":false,"current":{"sessionId":"s_1","itemId":"itm_1","mode":"handoff","state":"playing","watchConfirmed":true,"positionMs":65000,"durationMs":2700000,"seekable":true,"trackRevision":4,"audioTrackId":"a-2","subtitleTrackId":"s-1","nextOffered":true,"content":{"kind":"episode","catalogId":"series-9","videoId":"ep-4","season":1,"episode":4},"preview":{"title":"Episode 4"}},"pending":null},"full":true,"serverTimeMs":1800000000000}"""

private fun observeViewer() = ConnectViewerContext("user-1", 2, "profile-uuid-2", 7L)

private class TestConnectClock(startMs: Long) {
    private val ticks = MutableStateFlow(startMs)
    val now: Long get() = ticks.value
    fun set(value: Long) { ticks.value = value }
    fun advance(deltaMs: Long) { ticks.value = ticks.value + deltaMs }
}

private fun newObservedController(
    server: ObserveTestServer,
    clock: TestConnectClock = TestConnectClock(1_800_000_000_000L),
    observeIntervalMs: Long = 25L,
    confirmTimeoutMs: Long = 45_000L,
): ConnectController {
    val api = ConnectClient(HttpClient(server.engine), "https://api.roostertv.app", Random(77))
    return ConnectController(
        api = api,
        installations = ConnectInstallationStore(MemoryConnectKeyValueStore(), Random(78)),
        tokenProvider = { OBSERVE_ACCOUNT_TOKEN },
        clock = { clock.now },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        confirmTimeoutMs = confirmTimeoutMs,
        observeIntervalMs = observeIntervalMs,
    )
}

/** Real-time wait for work done on the controller's own coroutine scope. */
private suspend fun awaitConnect(timeoutMs: Long = 8_000L, condition: () -> Boolean) {
    withContext(Dispatchers.Default) {
        withTimeout(timeoutMs) {
            while (!condition()) yield()
        }
    }
}

class ConnectObserveTest {
    @Test
    fun observingRenewsLeaseAndPollsStateWhileSheetOpen() = runTest {
        val server = ObserveTestServer()
        val clock = TestConnectClock(1_800_000_000_000L)
        val renewCalls = MutableStateFlow(0)
        val stateCalls = MutableStateFlow(0)
        server.responder = { call ->
            val now = clock.now
            when {
                call.method == "GET" && call.path.endsWith("/state/$OBSERVE_TV_ID") -> {
                    stateCalls.value += 1
                    HttpStatusCode.OK to observeOk(OBSERVE_PLAYING_SNAPSHOT)
                }
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to observeOk(
                    """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":$now,"expiresAtMs":${now + 45_000L},"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                call.path.endsWith("/control/renew") -> {
                    renewCalls.value += 1
                    HttpStatusCode.OK to observeOk(
                        """{"status":"active","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":$now,"expiresAtMs":${now + 45_000L},"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                    )
                }
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newObservedController(server, clock = clock)
        controller.selectReceiver(OBSERVE_TV_ID)
        controller.requestControl(observeViewer())
        assertTrue(controller.state.value.hasRemote)
        assertEquals(1_800_000_045_000L, controller.state.value.remote.leaseExpiresAtMs)

        controller.openHost()
        awaitConnect { stateCalls.value >= 1 }
        assertEquals(0, renewCalls.value)

        // Inside the renew window (15 s before expiry) the observer renews the lease by itself.
        clock.advance(31_000L)
        awaitConnect { renewCalls.value >= 1 }
        awaitConnect { controller.state.value.remote.leaseExpiresAtMs == 1_800_000_076_000L }
        assertTrue(controller.state.value.hasRemote)
        controller.closeHost()
    }

    @Test
    fun observingCommitsWhenTvApprovesWithoutManualTap() = runTest {
        val server = ObserveTestServer()
        val approved = MutableStateFlow(false)
        val acquireCalls = MutableStateFlow(0)
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$OBSERVE_TV_ID") -> {
                    val nowApproved = approved.value
                    val pending = if (nowApproved) {
                        """{"pendingId":"pnd_ctrl","status":"prepared","approvalNeeded":false,"expiresAtMs":1800000120000,"decisionDeadlineMs":1800000030000,"preparedExpiresAtMs":1800000030000}"""
                    } else {
                        """{"pendingId":"pnd_ctrl","status":"awaiting_consent","approvalNeeded":true,"expiresAtMs":1800000120000,"decisionDeadlineMs":1800000030000,"preparedExpiresAtMs":null}"""
                    }
                    HttpStatusCode.OK to observeOk(
                        """{"snapshot":{"revision":${if (nowApproved) 15 else 13},"occupancyRevision":4,"generation":"gen_2","availability":"playing","guestGate":false,"current":{"sessionId":"s_1","itemId":"itm_1","mode":"handoff","state":"playing","watchConfirmed":true,"positionMs":2000,"durationMs":2600000,"seekable":true},"pending":$pending},"full":true,"serverTimeMs":1800000000000}""",
                    )
                }
                call.path.endsWith("/control/acquire") -> {
                    acquireCalls.value += 1
                    if (acquireCalls.value == 1) {
                        HttpStatusCode.OK to observeOk(
                            """{"status":"pending_local_decision","pendingId":"pnd_ctrl","requiredApprovals":["transferControl"],"expiresAtMs":1800000120000,"occupancyRevision":4,"stateRevision":13}""",
                        )
                    } else {
                        HttpStatusCode.OK to observeOk(
                            """{"status":"granted","lease":{"leaseId":"ls_ctrl","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":4,"stateRevision":15}""",
                        )
                    }
                }
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newObservedController(server)
        controller.selectReceiver(OBSERVE_TV_ID)
        controller.requestControl(observeViewer())
        assertTrue(controller.state.value.phase is ConnectPhase.WaitingForApproval)
        assertEquals("pnd_ctrl", controller.state.value.pendingId)

        controller.openHost()
        // The TV accepts the prompt while the phone sheet is open; the observer picks it up.
        approved.value = true
        awaitConnect { acquireCalls.value == 2 && controller.state.value.pendingId == null }
        assertEquals(ConnectPhase.Playing, controller.state.value.phase)
        assertTrue(controller.state.value.hasRemote)
        controller.closeHost()
    }

    @Test
    fun expiredGuestLeaseRenewalKeepsGrantAndObserver() = runTest {
        val server = ObserveTestServer()
        val clock = TestConnectClock(1_800_000_000_000L)
        val renewCalls = MutableStateFlow(0)
        val stateCalls = MutableStateFlow(0)
        server.responder = { call ->
            val now = clock.now
            when {
                call.path.endsWith("/challenges/claim") -> HttpStatusCode.OK to observeOk(
                    """{"grantToken":"gg_test","grantId":"grt_1","receiverId":"$OBSERVE_TV_ID","generation":"gen_guest","receiverName":"Living Room","guestLabel":"Guest","allowedActions":["control","local","handoff"],"idleExpiresAtMs":1800000900000,"maxExpiresAtMs":1800028800000}""",
                )
                call.method == "GET" && call.path.endsWith("/state/$OBSERVE_TV_ID") -> {
                    stateCalls.value += 1
                    HttpStatusCode.OK to observeOk(OBSERVE_PLAYING_SNAPSHOT)
                }
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to observeOk(
                    """{"status":"granted","lease":{"leaseId":"ls_guest","kind":"interactive","issuedAtMs":$now,"expiresAtMs":${now + 45_000L},"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                call.path.endsWith("/control/renew") -> {
                    renewCalls.value += 1
                    HttpStatusCode.Gone to observeError("EXPIRED", "The remote connection expired. Reconnect.")
                }
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newObservedController(server, clock = clock)
        controller.pairAsGuest("12345678")
        val guest = controller.state.value.guest
        assertNotNull(guest)
        val guestViewer = ConnectViewerContext(null, null, null, generation = 3L, guest = guest)
        controller.requestControl(guestViewer)
        assertTrue(controller.state.value.hasRemote)

        controller.openHost()
        awaitConnect { stateCalls.value >= 1 }
        clock.advance(31_000L)
        awaitConnect { renewCalls.value >= 1 && !controller.state.value.hasRemote }

        // A lapsed lease drops only the lease: the guest grant stays and the observer keeps polling.
        assertNotNull(controller.state.value.guest)
        assertTrue(controller.state.value.isGuest)
        assertNull(controller.state.value.error)
        val before = stateCalls.value
        awaitConnect { stateCalls.value > before }
        controller.closeHost()
    }

    @Test
    fun failedReacquireKeepsWorkingRemoteSession() = runTest {
        val server = ObserveTestServer()
        val failAcquire = MutableStateFlow(false)
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$OBSERVE_TV_ID") ->
                    HttpStatusCode.OK to observeOk(OBSERVE_PLAYING_SNAPSHOT)
                call.path.endsWith("/control/acquire") ->
                    if (failAcquire.value) {
                        HttpStatusCode.Forbidden to observeError("NOT_ALLOWED", "This action is not allowed.")
                    } else {
                        HttpStatusCode.OK to observeOk(
                            """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                        )
                    }
                call.path.endsWith("/commands") -> HttpStatusCode.OK to observeOk(
                    """{"accepted":true,"status":"accepted","commandId":"cmd-x","seq":1,"expiresAtMs":1800000005000,"expectedSessionId":"s_1","expectedItemId":"itm_1","stateRevision":13}""",
                )
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newObservedController(server)
        controller.selectReceiver(OBSERVE_TV_ID)
        val context = observeViewer()
        controller.requestControl(context)
        assertTrue(controller.state.value.hasRemote)

        failAcquire.value = true
        controller.requestControl(context)
        assertNotNull(controller.activeViewerOrNull())
        assertTrue(controller.state.value.hasRemote)
        assertNotNull(controller.setPlaying(false, context))
    }

    @Test
    fun unconfirmedHandoffDoesNotStopWhenTvStateCannotBeRead() = runTest {
        val server = ObserveTestServer()
        val committed = MutableStateFlow(false)
        val stateFails = MutableStateFlow(false)
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$OBSERVE_TV_ID") -> when {
                    stateFails.value -> HttpStatusCode.NotFound to observeError("NO_EXACT_MATCH", "That TV was not found.")
                    committed.value -> HttpStatusCode.OK to observeOk(
                        """{"snapshot":{"revision":14,"occupancyRevision":3,"generation":"gen_1","availability":"playing","guestGate":false,"current":{"sessionId":"s_cut","itemId":"itm_cut","mode":"handoff","state":"opening","watchConfirmed":false,"positionMs":0,"durationMs":null,"seekable":true},"pending":null},"full":true,"serverTimeMs":1800000000000}""",
                    )
                    else -> HttpStatusCode.OK to observeOk(OBSERVE_PLAYING_SNAPSHOT)
                }
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to observeOk(
                    """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                call.path.endsWith("/media/reference") -> HttpStatusCode.OK to observeOk(
                    """{"mediaRef":"mref_1","expiresAtMs":1800000600000,"serverTimeMs":1800000000000}""",
                )
                call.path.endsWith("/sessions/prepare") -> HttpStatusCode.OK to observeOk(
                    """{"pendingId":"pnd_1","status":"prepared","requiredApprovals":[],"expiresAtMs":1800000120000,"decisionDeadlineMs":null,"preparedExpiresAtMs":1800000030000,"occupancyRevision":3,"stateRevision":13,"viewerRef":"vr_1","leaseKind":"interactive"}""",
                )
                call.path.endsWith("/sessions/commit") -> {
                    committed.value = true
                    HttpStatusCode.OK to observeOk(
                        """{"status":"committed","sessionId":"s_cut","itemId":"itm_cut","mode":"handoff","state":"opening","revision":14,"occupancyRevision":3,"stateRevision":14,"transferExpiresAtMs":1800000060000,"guestGate":false}""",
                    )
                }
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newObservedController(server, confirmTimeoutMs = 600L)
        controller.selectReceiver(OBSERVE_TV_ID)
        controller.sendHandoff(
            viewer = observeViewer(),
            item = ConnectTransferItem(
                content = ConnectTransferContent(kind = "movie", catalogId = "movie:1", videoId = "movie:1"),
                mediaSource = ConnectMediaSource(url = "https://cdn.example.test/master.m3u8", kind = "hls"),
                positionMs = 5000,
            ),
        )
        assertEquals(ConnectPhase.Playing, controller.state.value.phase)
        stateFails.value = true
        awaitConnect {
            (controller.state.value.phase as? ConnectPhase.Failed)?.message?.contains("Could not check") == true
        }
        // The state could not be read, so the phone must not stop a session the TV may be playing.
        assertEquals(0, server.countPath("/commands"))
        assertEquals(0, server.countPath("/sessions/end"))
    }
}
