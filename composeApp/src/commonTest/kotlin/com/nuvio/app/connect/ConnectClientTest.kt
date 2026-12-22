package com.nuvio.app.connect

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

private data class SeenRequest(
    val method: String,
    val path: String,
    val query: String,
    val auth: String?,
    val body: String,
)

private class FakeServer {
    val requests = mutableListOf<SeenRequest>()
    var responder: (SeenRequest) -> Pair<HttpStatusCode, String> = { HttpStatusCode.NotFound to "{}" }

    val engine = MockEngine { request ->
        val seen = SeenRequest(
            method = request.method.value,
            path = request.url.encodedPath,
            query = request.url.encodedQuery,
            auth = request.headers[HttpHeaders.Authorization],
            body = (request.body as? TextContent)?.text.orEmpty(),
        )
        requests += seen
        val (status, text) = responder(seen)
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    fun json(request: SeenRequest): JsonObject =
        ConnectJson.parse(request.body) as JsonObject

    fun countPath(suffix: String): Int = requests.count { it.path.endsWith(suffix) }
}

private fun ok(result: String, requestId: String = "rq"): String =
    """{"v":1,"ok":true,"requestId":"$requestId","serverTimeMs":1800000000000,"result":$result}"""

private fun errorEnvelope(code: String, message: String, requestId: String = "rq", retryable: Boolean = false, retryAfterMs: Long? = null): String {
    val retry = retryAfterMs?.let { "$it" } ?: "null"
    return """{"v":1,"ok":false,"requestId":"$requestId","serverTimeMs":1800000000000,"error":{"code":"$code","message":"$message","retryable":$retryable,"retryAfterMs":$retry,"operationId":"$requestId"}}"""
}

private fun testClient(server: FakeServer): HttpClient = HttpClient(server.engine)

private class RecordingStore : ConnectKeyValueStore {
    val values = linkedMapOf<String, String>()
    val writes = mutableListOf<Pair<String, String?>>()
    override fun get(key: String): String? = values[key]
    override fun put(key: String, value: String?) {
        writes += key to value
        if (value == null) values.remove(key) else values[key] = value
        }
}

class ConnectClientTest {
    @Test
    fun directoryUsesBearerHeaderAndParsesDevices() = runTest {
        val server = FakeServer()
        server.responder = {
            HttpStatusCode.OK to ok(
                """{"receivers":[{"receiverId":"rcv_1","name":"Living Room","platform":"androidtv","product":"androidtv","edition":"full","presence":"online","status":"available","blocked":false,"capabilitiesRevision":2,"capabilities":{"actions":["setPlaying"]}}],"serverTimeMs":1800000000000}"""
            )
        }
        val client = testClient(server)
        try {
            val api = ConnectClient(client, "https://api.roostertv.app")
            val devices = api.listReceivers("account-token-12345678901234567890", "phone-a b")
            val seen = server.requests.single()
            assertEquals("/api/connect/v1/receivers", seen.path)
            assertEquals("controllerId=phone-a%20b", seen.query)
            assertEquals("Bearer account-token-12345678901234567890", seen.auth)
            assertFalse(seen.path.contains("account-token") || seen.query.contains("account-token"))
            assertEquals(1, devices.size)
            assertEquals("rcv_1", devices[0].receiverId)
            assertEquals("Living Room", devices[0].name)
            assertTrue(devices[0].available)
            assertEquals(2, devices[0].capabilitiesRevision)
            assertEquals("setPlaying", devices[0].capabilities?.get("actions")?.jsonArrayFirst())
        } finally {
            client.close()
        }
    }

    @Test
    fun guestClaimPreservesLeadingZerosAndUsesInstallationProof() = runTest {
        val server = FakeServer()
        server.responder = {
            HttpStatusCode.OK to ok(
                """{"grantToken":"gg_guest_secret","grantId":"grt_1","receiverId":"rcv_1","generation":"gen_1","receiverName":"Living Room","guestLabel":"Guest","allowedActions":["handoff","local","control","state"],"issuedAtMs":1800000000000,"idleExpiresAtMs":1800000900000,"maxExpiresAtMs":1800028800000}"""
            )
        }
        val client = testClient(server)
        try {
            val api = ConnectClient(client, "https://api.roostertv.app", Random(7))
            val installation = ConnectInstallation(
                installationId = "install-0123456789abcdef",
                installationSecret = "secret-0123456789abcdef0123456789abcdef",
                controllerId = "phone-tester",
            )
            val grant = api.claimGuestCode(null, installation, "0048 2913")
            val seen = server.requests.single()
            assertEquals("POST", seen.method)
            assertEquals(null, seen.auth)
            val body = server.json(seen)
            assertEquals("00482913", body["code"]?.jsonPrimitive?.content)
            assertEquals("phone-tester", body["controllerId"]?.jsonPrimitive?.content)
            assertEquals(installation.installationSecret, body["installationSecret"]?.jsonPrimitive?.content)
            assertEquals(1L, body["v"]?.jsonPrimitive?.long)
            assertNotNull(body["requestId"]?.jsonPrimitive?.content)
            assertEquals("gg_guest_secret", grant.grantToken)
            assertEquals("Living Room", grant.receiverName)
            assertTrue(grant.allowedActions.contains("local"))

            val bad = runCatching { api.claimGuestCode(null, installation, "1234") }.exceptionOrNull()
            assertTrue(bad is ConnectException)
            assertEquals("EXPIRED", bad.code)
            assertEquals(CONNECT_GENERIC_CODE_ERROR, bad.message)
            assertEquals(1, server.requests.size)
        } finally {
            client.close()
        }
    }

    @Test
    fun retryableFailureReusesSameRequestIdAndBody() = runTest {
        val server = FakeServer()
        var calls = 0
        server.responder = {
            calls += 1
            if (calls == 1) HttpStatusCode.ServiceUnavailable to errorEnvelope("UNAVAILABLE", "Try again.", retryable = true, retryAfterMs = 1500)
            else HttpStatusCode.OK to ok("""{"accepted":true,"commandId":"cmd-1","seq":1,"stateRevision":3}""")
        }
        val sleeps = mutableListOf<Long>()
        val client = testClient(server)
        try {
            val http = ConnectHttp(client, "https://api.roostertv.app", sleep = { sleeps += it }, maxAttempts = 3)
            val body = buildConnectBody("rq-stable") { put("action", "setPlaying") }
            val result = http.call(HttpMethod.Post, "commands", "tok", body, "rq-stable") { it as JsonObject }
            assertEquals(true, result["accepted"]?.jsonPrimitive?.boolean)
            assertEquals(2, server.requests.size)
            assertEquals(server.requests[0].body, server.requests[1].body)
            assertEquals(server.requests[0].path, server.requests[1].path)
            assertEquals("rq-stable", server.json(server.requests[0])["requestId"]?.jsonPrimitive?.content)
            assertEquals(listOf(1500L), sleeps)
        } finally {
            client.close()
        }
    }

    @Test
    fun protocolVersionMismatchMapsToUpdateRequired() = runTest {
        val server = FakeServer()
        server.responder = {
            HttpStatusCode.fromValue(426) to """{"v":1,"ok":false,"requestId":"rq","serverTimeMs":1,"error":{"code":"UPDATE_REQUIRED","message":"Update Rooster TV to use this TV.","retryable":false,"retryAfterMs":null,"operationId":"rq"}}"""
        }
        val client = testClient(server)
        try {
            val api = ConnectClient(client, "https://api.roostertv.app")
            val error = runCatching { api.listReceivers("acct-token-12345678901234567890", "phone-a") }.exceptionOrNull()
            assertTrue(error is ConnectException)
            assertEquals("UPDATE_REQUIRED", error.code)
            assertEquals(426, error.httpStatus)
            assertEquals(CONNECT_UPDATE_REQUIRED_MESSAGE, error.message)
        } finally {
            client.close()
        }
    }

    @Test
    fun handoffPreparesCommitsAndSendsOrderedCommands() = runTest {
        val server = FakeServer()
        var stateCalls = 0
        server.responder = { request ->
            when {
                request.method == "GET" && request.path.endsWith("/state/rcv_1") -> {
                    stateCalls += 1
                    if (stateCalls == 1) {
                        HttpStatusCode.OK to ok(
                            """{"snapshot":{"revision":4,"occupancyRevision":2,"generation":"gen_1","availability":"ready","guestGate":false,"current":null,"pending":null},"full":true,"serverTimeMs":1800000000000}"""
                        )
                    } else {
                        HttpStatusCode.OK to ok(
                            """{"snapshot":{"revision":8,"occupancyRevision":3,"generation":"gen_1","availability":"playing","guestGate":false,"current":{"sessionId":"s_1","itemId":"itm_1","mode":"handoff","state":"playing","watchConfirmed":false,"positionMs":1122000,"durationMs":2700000,"seekable":true,"audioTrackId":null,"subtitleTrackId":null,"preview":{"title":"Episode 4"}},"pending":null},"full":true,"serverTimeMs":1800000000000}"""
                        )
                    }
                }
                request.path.endsWith("/control/acquire") -> HttpStatusCode.OK to ok(
                    """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":2,"stateRevision":2}"""
                )
                request.path.endsWith("/sessions/prepare") -> HttpStatusCode.OK to ok(
                    """{"pendingId":"pnd_1","status":"prepared","requiredApprovals":[],"expiresAtMs":1800000120000,"decisionDeadlineMs":null,"preparedExpiresAtMs":1800000030000,"occupancyRevision":2,"stateRevision":7,"viewerRef":"vr_1","leaseKind":"interactive"}"""
                )
                request.path.endsWith("/sessions/commit") -> HttpStatusCode.OK to ok(
                    """{"status":"committed","sessionId":"s_1","itemId":"itm_1","mode":"handoff","state":"opening","revision":1,"occupancyRevision":3,"stateRevision":8,"transferExpiresAtMs":1800000060000,"guestGate":false}"""
                )
                request.path.endsWith("/commands") -> HttpStatusCode.OK to ok(
                    """{"accepted":true,"status":"accepted","commandId":"cmd-x","seq":1,"expiresAtMs":1800000005000,"expectedSessionId":"s_1","expectedItemId":"itm_1","stateRevision":9}"""
                )
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val client = testClient(server)
        try {
            val api = ConnectClient(client, "https://api.roostertv.app", Random(11))
            val store = MemoryConnectKeyValueStore()
            val controller = ConnectController(
                api = api,
                installations = ConnectInstallationStore(store, Random(12)),
                tokenProvider = { "member-token-123456789012345678901234" },
                clock = { 1_800_000_000_000L },
            )
            controller.selectReceiver("rcv_1")
            val viewer = ConnectViewerContext("user-1", 2, "profile-uuid-2", generation = 5)
            controller.sendHandoff(
                viewer = viewer,
                item = ConnectTransferItem(
                    content = ConnectTransferContent(kind = "episode", catalogId = "fixture:series-9", videoId = "fixture:series-9:s1e4", season = 1, episode = 4),
                    mediaRef = "item-ref-4",
                    positionMs = 1122000,
                    previewTitle = "Episode 4",
                    next = ConnectTransferNext(
                        ref = "next-ref-5",
                        content = ConnectTransferContent(kind = "episode", catalogId = "fixture:series-9", videoId = "fixture:series-9:s1e5", season = 1, episode = 5),
                        mediaRef = "item-ref-5",
                    ),
                ),
            )
            assertEquals(ConnectPhase.Playing, controller.state.value.phase)
            assertEquals("ls_1", controller.state.value.remote.leaseId)
            assertEquals("s_1", controller.state.value.snapshot?.current?.sessionId)
            val prepareReq = server.requests.first { it.path.endsWith("/sessions/prepare") }
            assertEquals("Bearer member-token-123456789012345678901234", prepareReq.auth)
            val prepareBody = server.json(prepareReq)
            assertEquals("handoff", prepareBody["mode"]?.jsonPrimitive?.content)
            assertEquals("item-ref-4", prepareBody["mediaRef"]?.jsonPrimitive?.content)
            assertEquals(1122000L, prepareBody["positionMs"]?.jsonPrimitive?.long)
            assertEquals(2L, prepareBody["profileId"]?.jsonPrimitive?.long)
            assertFalse(prepareReq.body.contains("pin", ignoreCase = true))
            assertFalse(prepareReq.body.contains("http://") || prepareReq.body.contains("https://"))

            val commitReq = server.requests.first { it.path.endsWith("/sessions/commit") }
            val commitBody = server.json(commitReq)
            assertEquals("pnd_1", commitBody["pendingId"]?.jsonPrimitive?.content)
            assertEquals(7L, commitBody["stateRevision"]?.jsonPrimitive?.long)

            val receipt = controller.setPlaying(true, viewer)
            assertNotNull(receipt)
            val commandReq = server.requests.first { it.path.endsWith("/commands") }
            val commandBody = server.json(commandReq)
            assertEquals("setPlaying", commandBody["action"]?.jsonPrimitive?.content)
            assertEquals("s_1", commandBody["expectedSessionId"]?.jsonPrimitive?.content)
            assertEquals("itm_1", commandBody["expectedItemId"]?.jsonPrimitive?.content)
            assertEquals("ls_1", commandBody["leaseId"]?.jsonPrimitive?.content)
            assertEquals(true, commandBody["args"]?.jsonObject?.get("playing")?.jsonPrimitive?.boolean)
            assertNotNull(commandBody["commandId"]?.jsonPrimitive?.content)

            // A stale profile generation cannot reuse the lease for a command.
            val before = server.requests.size
            val stale = controller.setPlaying(false, viewer.copy(generation = 6))
            assertNull(stale)
            assertEquals("NOT_ALLOWED", controller.state.value.errorCode)
            assertEquals(before, server.requests.size)
            assertEquals(1, server.requests.count { it.path.endsWith("/sessions/commit") })
        } finally {
            client.close()
        }
    }

    @Test
    fun approvalWaitingCommitsOnlyAfterFreshPreparedSnapshot() = runTest {
        val server = FakeServer()
        var prepared = false
        var committed = false
        server.responder = { request ->
            when {
                request.method == "GET" && request.path.endsWith("/state/rcv_2") -> {
                    if (committed) {
                        HttpStatusCode.OK to ok(
                            """{"snapshot":{"revision":10,"occupancyRevision":5,"generation":"gen_2","availability":"opening","guestGate":false,"current":{"sessionId":"s_2","itemId":"itm_2","mode":"handoff","state":"opening","watchConfirmed":false,"positionMs":0,"durationMs":null,"seekable":true},"pending":null},"full":true,"serverTimeMs":1800000000000}"""
                        )
                    } else {
                        val pendingStatus = if (prepared) "prepared" else "awaiting_consent"
                        val revision = if (prepared) 9 else 5
                        HttpStatusCode.OK to ok(
                            """{"snapshot":{"revision":$revision,"occupancyRevision":4,"generation":"gen_2","availability":"${if (prepared) "ready" else "approval_needed"}","guestGate":false,"current":null,"pending":{"pendingId":"pnd_2","status":"$pendingStatus","approvalNeeded":${!prepared},"expiresAtMs":1800000120000,"decisionDeadlineMs":1800000030000,"preparedExpiresAtMs":${if (prepared) "1800000035000" else "null"}}},"full":true,"serverTimeMs":1800000000000}"""
                        )
                    }
                }
                request.path.endsWith("/control/acquire") -> HttpStatusCode.OK to ok(
                    """{"status":"granted","lease":{"leaseId":"ls_2","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":4,"stateRevision":4}"""
                )
                request.path.endsWith("/sessions/prepare") -> HttpStatusCode.OK to ok(
                    """{"pendingId":"pnd_2","status":"awaiting_consent","requiredApprovals":["replacePlayback"],"expiresAtMs":1800000120000,"decisionDeadlineMs":1800000030000,"preparedExpiresAtMs":null,"occupancyRevision":4,"stateRevision":5,"viewerRef":"vr_2","leaseKind":"interactive"}"""
                )
                request.path.endsWith("/sessions/commit") -> {
                    committed = true
                    HttpStatusCode.OK to ok(
                        """{"status":"committed","sessionId":"s_2","itemId":"itm_2","mode":"handoff","state":"opening","revision":1,"occupancyRevision":5,"stateRevision":10,"guestState":false}"""
                    )
                }
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val client = testClient(server)
        try {
            val api = ConnectClient(client, "https://api.roostertv.app", Random(21))
            val controller = ConnectController(
                api = api,
                installations = ConnectInstallationStore(MemoryConnectKeyValueStore(), Random(22)),
                tokenProvider = { "member-token-123456789012345678901234" },
                clock = { 1_800_000_000_000L },
            )
            controller.selectReceiver("rcv_2")
            val viewer = ConnectViewerContext("user-1", 1, "profile-uuid-1", generation = 1)
            controller.sendHandoff(
                viewer = viewer,
                item = ConnectTransferItem(
                    content = ConnectTransferContent(kind = "movie", catalogId = "fixture:movie-2", videoId = "fixture:movie-2"),
                    mediaRef = "movie-ref",
                    previewTitle = "Second Movie",
                ),
            )
            val waiting = controller.state.value.phase
            assertTrue(waiting is ConnectPhase.WaitingForApproval)
            assertEquals("pnd_2", controller.state.value.pendingId)
            assertEquals(0, server.countPath("/sessions/commit"))

            prepared = true
            controller.refreshPending(viewer)
            assertEquals(ConnectPhase.Playing, controller.state.value.phase)
            assertNull(controller.state.value.pendingId)
            val commitBody = server.json(server.requests.first { it.path.endsWith("/sessions/commit") })
            assertEquals(9L, commitBody["stateRevision"]?.jsonPrimitive?.long)
            assertEquals("pnd_2", commitBody["pendingId"]?.jsonPrimitive?.content)
        } finally {
            client.close()
        }
    }

    @Test
    fun guestGrantIsMemoryOnlyAndClearedWithGuestState() = runTest {
        val server = FakeServer()
        server.responder = { request ->
            when {
                request.path.endsWith("/challenges/claim") -> HttpStatusCode.OK to ok(
                    """{"grantToken":"gg_guest_memory_only","grantId":"grt_9","receiverId":"rcv_9","generation":"gen_9","receiverName":"Kitchen TV","guestLabel":"Cara","allowedActions":["handoff","local","control"],"issuedAtMs":1800000000000,"idleExpiresAtMs":1800000900000,"maxExpiresAtMs":1800028800000}"""
                )
                request.path.endsWith("/state/rcv_9") -> HttpStatusCode.OK to ok(
                    """{"snapshot":{"revision":1,"occupancyRevision":0,"generation":"gen_9","availability":"ready","current":null,"pending":null},"full":true,"serverTimeMs":1800000000000}"""
                )
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val client = testClient(server)
        try {
            val api = ConnectClient(client, "https://api.roostertv.app", Random(31))
            val store = RecordingStore()
            val controller = ConnectController(
                api = api,
                installations = ConnectInstallationStore(store, Random(32)),
                tokenProvider = { "member-token-123456789012345678901234" },
                clock = { 1_800_000_000_000L },
            )
            controller.pairAsGuest("0048 2913", visitorAccountToken = "visitor-token-1234567890123456789012")
            val state = controller.state.value
            assertEquals("Cara", state.guest?.guestLabel)
            assertEquals("rcv_9", state.selectedReceiverId)
            assertTrue(state.isGuest)
            assertEquals("Bearer visitor-token-1234567890123456789012", server.requests.first().auth)
            val guestWrite = store.writes.firstOrNull { it.second?.contains("gg_guest_memory_only") == true }
            assertNull(guestWrite)
            assertTrue(store.writes.none { it.first.contains("guest") })

            controller.refreshSnapshot(
                viewer = ConnectViewerContext("visitor-1", 2, "visitor-profile-uuid", generation = 1, guest = state.guest),
                receiverId = "rcv_9",
            )
            val stateReq = server.requests.last()
            assertEquals("Bearer gg_guest_memory_only", stateReq.auth)
            assertEquals(0, server.countPath("/receivers"))

            controller.clearGuest()
            assertFalse(controller.state.value.isGuest)
            assertNull(controller.state.value.guest)
            assertNull(controller.state.value.snapshot)
            assertEquals(ConnectPhase.Idle, controller.state.value.phase)
            assertEquals(1, server.countPath("/challenges/claim"))
        } finally {
            client.close()
        }
    }

    @Test
    fun installationIdentityIsStableUntilResetAndBackoffIsBounded() {
        val store = MemoryConnectKeyValueStore()
        val installations = ConnectInstallationStore(store, Random(41))
        val first = installations.loadOrCreate()
        val second = ConnectInstallationStore(store, Random(42)).loadOrCreate()
        assertEquals(first.installationId, second.installationId)
        assertEquals(first.installationSecret, second.installationSecret)
        assertEquals(first.controllerId, second.controllerId)
        assertTrue(first.installationId.startsWith("install-"))
        assertTrue(first.installationSecret.startsWith("secret-"))
        assertTrue(first.controllerId.startsWith("phone-"))
        assertFalse(first.toString().contains(first.installationSecret))
        val reset = installations.reset()
        assertFalse(reset.installationId == first.installationId && reset.installationSecret == first.installationSecret)
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L), (1..7).map { connectBackoffMs(it) })
        assertEquals("00482913", normalizeGuestCode("0048-2913"))
        assertNull(normalizeGuestCode("0048291"))
    }
}

private fun kotlinx.serialization.json.JsonElement.jsonArrayFirst(): String? =
    (this as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.jsonPrimitive?.content
