package com.nuvio.app.connect

import com.nuvio.app.features.livetv.model.LiveChannel
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private data class SeenCall(val method: String, val path: String, val body: String)

private class ConnectTestServer {
    val calls = mutableListOf<SeenCall>()
    var responder: (SeenCall) -> Pair<HttpStatusCode, String> = { HttpStatusCode.NotFound to "{}" }
    val engine = MockEngine { request ->
        val call = SeenCall(
            method = request.method.value,
            path = request.url.encodedPath,
            body = (request.body as? TextContent)?.text.orEmpty(),
        )
        calls += call
        val (status, text) = responder(call)
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    fun json(call: SeenCall): JsonObject = ConnectJson.parse(call.body) as JsonObject
    fun countPath(suffix: String): Int = calls.count { it.path.endsWith(suffix) }
}

private fun okEnvelope(result: String): String =
    """{"v":1,"ok":true,"requestId":"rq","serverTimeMs":1800000000000,"result":$result}"""

private fun errorEnvelope(code: String, message: String): String =
    """{"v":1,"ok":false,"requestId":"rq","serverTimeMs":1800000000000,"error":{"code":"$code","message":"$message","retryable":false,"retryAfterMs":null,"operationId":"rq"}}"""

private const val TV_ID = "rcv_couch"
private const val ACCOUNT = "account-token-12345678901234567890"
private const val VIEWER_GENERATION = 7L

private fun viewer() = ConnectViewerContext("user-1", 2, "profile-uuid-2", VIEWER_GENERATION)

private fun newController(
    server: ConnectTestServer,
    token: String? = ACCOUNT,
    gate: ConnectLocalCutoverGate = ConnectLocalCutoverGate(),
): ConnectController {
    val api = ConnectClient(HttpClient(server.engine), "https://api.roostertv.app", Random(77))
    return ConnectController(
        api = api,
        installations = ConnectInstallationStore(MemoryConnectKeyValueStore(), Random(78)),
        tokenProvider = { token },
        clock = { 1_800_000_000_000L },
        localPlaybackGate = gate,
    )
}

private const val PLAYING_SNAPSHOT =
    """{"snapshot":{"revision":12,"occupancyRevision":3,"generation":"gen_1","availability":"playing","guestGate":false,"current":{"sessionId":"s_1","itemId":"itm_1","mode":"handoff","state":"playing","watchConfirmed":true,"positionMs":65000,"durationMs":2700000,"seekable":true,"trackRevision":4,"audioTrackId":"a-2","subtitleTrackId":"s-1","nextOffered":true,"content":{"kind":"episode","catalogId":"series-9","videoId":"ep-4","season":1,"episode":4},"tracks":{"audio":[{"id":"a-1","label":"English 5.1","language":"en","selected":false},{"id":"a-2","label":"English Stereo","language":"en","selected":true}],"subtitles":[{"id":"s-1","label":"English","language":"en","selected":true},{"id":"s-2","label":"Spanish","language":"es","selected":false}]},"preview":{"title":"Episode 4"}},"pending":null},"full":true,"serverTimeMs":1800000000000}"""

class ConnectIntegrationTest {
    @Test
    fun snapshotTracksAndRemoteCommandsUseSnapshotIdentity() = runTest {
        val server = ConnectTestServer()
        var acquired = false
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$TV_ID") -> HttpStatusCode.OK to okEnvelope(PLAYING_SNAPSHOT)
                call.path.endsWith("/control/acquire") -> {
                    acquired = true
                    HttpStatusCode.OK to okEnvelope(
                        """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                    )
                }
                call.path.endsWith("/commands") -> HttpStatusCode.OK to okEnvelope(
                    """{"accepted":true,"status":"accepted","commandId":"cmd-x","seq":1,"expiresAtMs":1800000005000,"expectedSessionId":"s_1","expectedItemId":"itm_1","stateRevision":13}""",
                )
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newController(server)
        controller.selectReceiver(TV_ID)
        val context = viewer()
        controller.requestControl(context)
        assertTrue(acquired)
        assertTrue(controller.state.value.hasRemote)
        val current = controller.state.value.snapshot?.current
        assertNotNull(current)
        assertEquals("a-2", current.audioTrackId)
        assertEquals("s-1", current.subtitleTrackId)
        assertEquals(4L, current.trackRevision)
        assertEquals("episode", current.contentKind)
        assertTrue(current.nextOffered)
        assertEquals("English Stereo", current.tracks?.audio?.firstOrNull { it.id == "a-2" }?.displayName)
        assertEquals(listOf("a-1", "a-2"), current.tracks?.audio?.map { it.id })
        assertEquals(listOf("s-1", "s-2"), current.tracks?.subtitles?.map { it.id })

        controller.setAudioTrack("a-1", context)
        controller.setSubtitleTrack(null, context)
        controller.setSubtitleTrack("s-2", context)
        controller.showInfo(context)
        controller.dismissInfo(context)
        controller.cancelNext(context)
        controller.setQuality("1080p", context)
        controller.setRate(1.5, context)

        val commands = server.calls.filter { it.path.endsWith("/commands") }
        assertEquals(
            listOf("setAudioTrack", "setSubtitleTrack", "setSubtitleTrack", "showInfo", "dismissInfo", "cancelNext", "setQuality", "setRate"),
            commands.map { server.json(it)["action"]?.jsonPrimitive?.content },
        )
        val bodies = commands.map { server.json(it) }
        assertEquals("a-1", bodies[0]["args"]?.jsonObject?.get("trackId")?.jsonPrimitive?.content)
        assertTrue(bodies[1]["args"]?.jsonObject?.get("trackId") is kotlinx.serialization.json.JsonNull)
        assertEquals("s-2", bodies[2]["args"]?.jsonObject?.get("trackId")?.jsonPrimitive?.content)
        assertEquals("1080p", bodies[6]["args"]?.jsonObject?.get("qualityId")?.jsonPrimitive?.content)
        assertEquals("1.5", bodies[7]["args"]?.jsonObject?.get("rate")?.jsonPrimitive?.content)
        bodies.forEach { body ->
            assertEquals("s_1", body["expectedSessionId"]?.jsonPrimitive?.content)
            assertEquals("itm_1", body["expectedItemId"]?.jsonPrimitive?.content)
            assertEquals("ls_1", body["leaseId"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun transferControlNeedsTvApprovalThenAcquiresTheLeaseOnce() = runTest {
        val server = ConnectTestServer()
        var approved = false
        var acquireCalls = 0
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$TV_ID") -> {
                    val pending = if (approved) {
                        """{"pendingId":"pnd_ctrl","status":"prepared","approvalNeeded":false,"expiresAtMs":1800000120000,"decisionDeadlineMs":1800000030000,"preparedExpiresAtMs":1800000030000}"""
                    } else {
                        """{"pendingId":"pnd_ctrl","status":"awaiting_consent","approvalNeeded":true,"expiresAtMs":1800000120000,"decisionDeadlineMs":1800000030000,"preparedExpiresAtMs":null}"""
                    }
                    HttpStatusCode.OK to okEnvelope(
                        """{"snapshot":{"revision":${if (approved) 15 else 13},"occupancyRevision":4,"generation":"gen_2","availability":"playing","guestGate":false,"current":{"sessionId":"s_1","itemId":"itm_1","mode":"handoff","state":"playing","watchConfirmed":true,"positionMs":2000,"durationMs":2600000,"seekable":true},"pending":$pending},"full":true,"serverTimeMs":1800000000000}""",
                    )
                }
                call.path.endsWith("/control/acquire") -> {
                    acquireCalls += 1
                    if (acquireCalls == 1) {
                        HttpStatusCode.OK to okEnvelope(
                            """{"status":"pending_local_decision","pendingId":"pnd_ctrl","requiredApprovals":["transferControl"],"expiresAtMs":1800000120000,"occupancyRevision":4,"stateRevision":13}""",
                        )
                    } else {
                        HttpStatusCode.OK to okEnvelope(
                            """{"status":"granted","lease":{"leaseId":"ls_ctrl","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":4,"stateRevision":15}""",
                        )
                    }
                }
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newController(server)
        controller.selectReceiver(TV_ID)
        val context = viewer()
        controller.requestControl(context)
        val waiting = controller.state.value.phase
        assertTrue(waiting is ConnectPhase.WaitingForApproval)
        assertEquals(listOf("transferControl"), waiting.approvals)
        assertEquals("pnd_ctrl", controller.state.value.pendingId)
        assertEquals("transferControl", controller.state.value.pendingPurpose)
        assertFalse(controller.state.value.hasRemote)
        assertEquals(1, acquireCalls)

        // Still waiting: no second acquire and no lease.
        controller.refreshPending()
        assertEquals(1, acquireCalls)
        assertFalse(controller.state.value.hasRemote)

        // TV approved: the next check consumes the prepared approval and grants the remote.
        approved = true
        controller.refreshPending()
        assertEquals(2, acquireCalls)
        assertEquals(ConnectPhase.Playing, controller.state.value.phase)
        assertNull(controller.state.value.pendingId)
        assertNull(controller.state.value.pendingPurpose)
        assertTrue(controller.state.value.hasRemote)
        assertEquals("ls_ctrl", controller.state.value.remote.leaseId)
        assertEquals(context, controller.activeViewerOrNull())
    }

    @Test
    fun staleCommandClearsLeaseAndRefreshesInsteadOfRetrying() = runTest {
        val server = ConnectTestServer()
        var commandCalls = 0
        var stateCalls = 0
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$TV_ID") -> {
                    stateCalls += 1
                    HttpStatusCode.OK to okEnvelope(PLAYING_SNAPSHOT)
                }
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to okEnvelope(
                    """{"status":"granted","lease":{"leaseId":"ls_old","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                call.path.endsWith("/commands") -> {
                    commandCalls += 1
                    HttpStatusCode.Conflict to errorEnvelope("STALE_STATE", "The TV state changed.")
                }
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newController(server)
        controller.selectReceiver(TV_ID)
        val context = viewer()
        controller.requestControl(context)
        val beforeStateCalls = stateCalls
        val result = controller.setPlaying(false, context)
        assertNull(result)
        assertEquals(1, commandCalls)
        assertEquals(beforeStateCalls + 1, stateCalls)
        assertNull(controller.state.value.remote.leaseId)
        assertEquals("STALE_STATE", controller.state.value.errorCode)
    }

    @Test
    fun stagingItemsUsesSafeOpaqueRefsAndGuestAwareViewer() = runTest {
        val movie = connectTransferItemForMeta(
            type = "movie",
            videoId = "movie:42/unsafe id",
            parentMetaId = "movie:42",
            title = "Example Movie",
            positionMs = 9000,
        )
        assertNotNull(movie)
        assertEquals("movie", movie.content.kind)
        assertEquals("movie:42", movie.content.catalogId)
        assertEquals(9000L, movie.positionMs)
        assertEquals("Example Movie", movie.previewTitle)
        assertNull(movie.mediaRef)
        assertNull(movie.mediaSource)
        val sourced = connectTransferItemForMeta(
            type = "movie",
            videoId = "movie:42",
            parentMetaId = "movie:42",
            title = "Example Movie",
            mediaSource = ConnectMediaSource("https://cdn.example.test/master.m3u8", mapOf("X-Playback" to "1"), "hls"),
        )
        assertNotNull(sourced?.mediaSource)
        assertFalse(sourced.toString().contains("cdn.example.test"))
        assertFalse(sourced.toString().contains("X-Playback"))

        val episode = connectTransferItemForMeta(
            type = "series",
            videoId = "ep-4",
            parentMetaId = "series-9",
            title = "Example Show",
            seasonNumber = 1,
            episodeNumber = 4,
            episodeTitle = "Pilot",
            positionMs = 1200,
        )
        assertNotNull(episode)
        assertEquals("episode", episode.content.kind)
        assertEquals(1, episode.content.season)
        assertEquals(4, episode.content.episode)
        assertEquals("Example Show · Pilot", episode.previewTitle)

        val channel = LiveChannel(
            key = "channel 12/HD",
            sourceId = "src",
            sourceName = "Source",
            name = "News",
            tvgId = null,
            tvgName = null,
            logo = null,
            groupId = "g",
            group = "News",
            number = 12,
            url = "https://secret.example/stream",
        )
        val live = connectTransferItemForLive(channel, "Evening News")
        assertEquals("live", live.content.kind)
        assertEquals("channel_12_HD", live.content.stationId)
        assertNull(live.mediaRef)
        assertFalse(live.toString().contains("secret.example"))
        assertFalse(live.previewTitle.orEmpty().contains("http"))

        val grant = ConnectGuestGrant(
            grantToken = "gg_memory",
            grantId = "grt_1",
            receiverId = TV_ID,
            generation = "gen_1",
            receiverName = "TV",
            guestLabel = "Guest",
            allowedActions = listOf("local"),
            idleExpiresAtMs = null,
            maxExpiresAtMs = null,
        )
        val guestViewer = ConnectViewerContext(null, null, null, generation = 3, guest = grant)
        assertTrue(guestViewer.valid)
        assertFalse(ConnectViewerContext(null, null, null, generation = 3).valid)

        val server = ConnectTestServer()
        server.responder = { call ->
            when {
                call.path.endsWith("/receivers") -> HttpStatusCode.OK to okEnvelope(
                    """{"receivers":[{"receiverId":"$TV_ID","name":"Living Room","platform":"tvos","product":"tvos","edition":"full","presence":"online","status":"available","blocked":false,"capabilitiesRevision":1}],"serverTimeMs":1800000000000}""",
                )
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newController(server)
        controller.stageTransfer(viewer(), episode)
        val staged = controller.state.value
        assertTrue(staged.hostOpen)
        assertTrue(staged.hasStagedTransfer)
        assertFalse(staged.stagedCanHandoff)
        assertEquals("Example Show · Pilot", staged.stagedTitle)
        assertEquals(1, staged.devices.size)
        controller.clearStaged()
        assertFalse(controller.state.value.hasStagedTransfer)
        assertFalse(controller.state.value.stagedCanHandoff)
    }

    @Test
    fun handoffRegistersScopedMediaReferenceBeforePrepare() = runTest {
        val server = ConnectTestServer()
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$TV_ID") -> HttpStatusCode.OK to okEnvelope(PLAYING_SNAPSHOT)
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to okEnvelope(
                    """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                call.path.endsWith("/media/reference") -> HttpStatusCode.OK to okEnvelope(
                    """{"mediaRef":"mref_live_1","expiresAtMs":1800000600000,"serverTimeMs":1800000000000}""",
                )
                call.path.endsWith("/sessions/prepare") -> HttpStatusCode.OK to okEnvelope(
                    """{"pendingId":"pnd_1","status":"prepared","requiredApprovals":[],"expiresAtMs":1800000120000,"decisionDeadlineMs":null,"preparedExpiresAtMs":1800000030000,"occupancyRevision":3,"stateRevision":13,"viewerRef":"vr_1","leaseKind":"interactive"}""",
                )
                call.path.endsWith("/sessions/commit") -> HttpStatusCode.OK to okEnvelope(
                    """{"status":"committed","sessionId":"s_1","itemId":"itm_1","mode":"handoff","state":"opening","revision":1,"occupancyRevision":3,"stateRevision":14,"transferExpiresAtMs":1800000060000,"guestGate":false}""",
                )
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newController(server)
        controller.selectReceiver(TV_ID)
        controller.sendHandoff(
            viewer = viewer(),
            item = ConnectTransferItem(
                content = ConnectTransferContent(kind = "movie", catalogId = "movie:1", videoId = "movie:1"),
                mediaSource = ConnectMediaSource(
                    url = "https://cdn.example.test/master.m3u8",
                    headers = mapOf(
                        "Authorization" to "Bearer provider-secret",
                        "X-Playback" to "1",
                        "Cookie" to "drop-me",
                    ),
                    kind = "hls",
                ),
                positionMs = 5000,
                previewTitle = "Movie One",
            ),
        )
        assertEquals(ConnectPhase.Playing, controller.state.value.phase)
        val registerCall = server.calls.first { it.path.endsWith("/media/reference") }
        val registerBody = server.json(registerCall)
        assertEquals("https://cdn.example.test/master.m3u8", registerBody["descriptor"]?.jsonObject?.get("url")?.jsonPrimitive?.content)
        assertEquals("hls", registerBody["descriptor"]?.jsonObject?.get("kind")?.jsonPrimitive?.content)
        val headers = registerBody["descriptor"]?.jsonObject?.get("headers")?.jsonObject
        assertEquals("Bearer provider-secret", headers?.get("Authorization")?.jsonPrimitive?.content)
        assertEquals("1", headers?.get("X-Playback")?.jsonPrimitive?.content)
        assertNull(headers?.get("Cookie"))
        assertEquals("movie:1", registerBody["content"]?.jsonObject?.get("videoId")?.jsonPrimitive?.content)

        val prepareCall = server.calls.first { it.path.endsWith("/sessions/prepare") }
        val prepareBody = server.json(prepareCall)
        assertEquals("mref_live_1", prepareBody["mediaRef"]?.jsonPrimitive?.content)
        assertFalse(prepareCall.body.contains("cdn.example.test"))
        assertFalse(prepareCall.body.contains("provider-secret"))
    }

    @Test
    fun mediaSourceSanitizerRejectsUnsafeLinksAndGuestCredentials() {
        val guestHeader = runCatching {
            sanitizeConnectMediaSource(
                ConnectMediaSource("https://cdn.example.test/master.m3u8", mapOf("Authorization" to "Bearer x")),
                isGuest = true,
            )
        }.exceptionOrNull()
        assertTrue(guestHeader is ConnectException)
        assertEquals("UNSUPPORTED_MEDIA", guestHeader.code)

        val safeGuest = sanitizeConnectMediaSource(
            ConnectMediaSource(
                "https://cdn.example.test/master.m3u8",
                mapOf("X-Playback" to "1", "Authorization" to ""),
            ),
            isGuest = true,
        )
        assertEquals("hls", safeGuest.kind)
        assertEquals(mapOf("X-Playback" to "1"), safeGuest.headers)

        val insecure = runCatching {
            sanitizeConnectMediaSource(ConnectMediaSource("http://cdn.example.test/movie.mp4"), isGuest = false)
        }.exceptionOrNull()
        assertTrue(insecure is ConnectException)
        val userInfo = runCatching {
            sanitizeConnectMediaSource(ConnectMediaSource("https://user:pass@cdn.example.test/movie.mp4"), isGuest = false)
        }.exceptionOrNull()
        assertTrue(userInfo is ConnectException)

        val redacted = ConnectMediaSource(
            "https://secret.example/path?token=secret-value",
            mapOf("Authorization" to "Bearer secret-value"),
        )
        assertFalse(redacted.toString().contains("secret.example"))
        assertFalse(redacted.toString().contains("secret-value"))
    }

    @Test
    fun headerNamesAreCaseInsensitiveAndCanonicalized() {
        val member = sanitizeConnectMediaSource(
            ConnectMediaSource(
                "https://cdn.example.test/master.m3u8",
                linkedMapOf(
                    "authorization" to "Bearer x",
                    "referer" to "https://ref.example.test/",
                    "user-agent" to "RoosterTV/1.0",
                    "x-playback" to "1",
                    "cookie" to "drop-me",
                ),
            ),
            isGuest = false,
        )
        assertEquals(
            linkedMapOf(
                "Authorization" to "Bearer x",
                "Referer" to "https://ref.example.test/",
                "User-Agent" to "RoosterTV/1.0",
                "X-playback" to "1",
            ),
            member.headers,
        )

        val guestAuth = runCatching {
            sanitizeConnectMediaSource(
                ConnectMediaSource("https://cdn.example.test/master.m3u8", mapOf("authorization" to "Bearer x")),
                isGuest = true,
            )
        }.exceptionOrNull()
        assertTrue(guestAuth is ConnectException)
        assertEquals("UNSUPPORTED_MEDIA", guestAuth.code)

        val guestReferer = runCatching {
            sanitizeConnectMediaSource(
                ConnectMediaSource("https://cdn.example.test/master.m3u8", mapOf("referer" to "https://ref.example.test/")),
                isGuest = true,
            )
        }.exceptionOrNull()
        assertTrue(guestReferer is ConnectException)

        val guestX = sanitizeConnectMediaSource(
            ConnectMediaSource("https://cdn.example.test/master.m3u8", mapOf("x-playback" to "1")),
            isGuest = true,
        )
        assertEquals(mapOf("X-playback" to "1"), guestX.headers)
    }

    @Test
    fun failedCommitRestoresLocalPlayback() = runTest {
        val server = ConnectTestServer()
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$TV_ID") -> HttpStatusCode.OK to okEnvelope(PLAYING_SNAPSHOT)
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to okEnvelope(
                    """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                call.path.endsWith("/media/reference") -> HttpStatusCode.OK to okEnvelope(
                    """{"mediaRef":"mref_1","expiresAtMs":1800000600000,"serverTimeMs":1800000000000}""",
                )
                call.path.endsWith("/sessions/prepare") -> HttpStatusCode.OK to okEnvelope(
                    """{"pendingId":"pnd_1","status":"prepared","requiredApprovals":[],"expiresAtMs":1800000120000,"decisionDeadlineMs":null,"preparedExpiresAtMs":1800000030000,"occupancyRevision":3,"stateRevision":13,"viewerRef":"vr_1","leaseKind":"interactive"}""",
                )
                call.path.endsWith("/sessions/commit") -> HttpStatusCode.Forbidden to errorEnvelope("NOT_ALLOWED", "The TV declined the request.")
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val events = mutableListOf<String>()
        val gate = ConnectLocalCutoverGate()
        gate.register(Any(), ConnectCutoverHooks(release = { events += "release" }, restore = { events += "restore" }))
        val controller = newController(server, gate = gate)
        controller.selectReceiver(TV_ID)
        controller.sendHandoff(
            viewer = viewer(),
            item = ConnectTransferItem(
                content = ConnectTransferContent(kind = "movie", catalogId = "movie:1", videoId = "movie:1"),
                mediaSource = ConnectMediaSource(url = "https://cdn.example.test/master.m3u8", kind = "hls"),
                positionMs = 5000,
            ),
        )
        assertEquals(listOf("release", "restore"), events)
        assertTrue(controller.state.value.phase is ConnectPhase.Failed)
        assertFalse(controller.state.value.localCutoverActive)
    }

    @Test
    fun tvFailureAfterCommitRestoresLocalPlayback() = runTest {
        val server = ConnectTestServer()
        var committed = false
        var ended = false
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$TV_ID") -> {
                    val snapshot = when {
                        ended -> """{"snapshot":{"revision":16,"occupancyRevision":3,"generation":"gen_1","availability":"ready","guestGate":false,"current":null,"pending":null},"full":true,"serverTimeMs":1800000000000}"""
                        committed -> """{"snapshot":{"revision":14,"occupancyRevision":3,"generation":"gen_1","availability":"playing","guestGate":false,"current":{"sessionId":"s_cut","itemId":"itm_cut","mode":"handoff","state":"opening","watchConfirmed":false,"positionMs":0,"durationMs":null,"seekable":true},"pending":null},"full":true,"serverTimeMs":1800000000000}"""
                        else -> PLAYING_SNAPSHOT
                    }
                    HttpStatusCode.OK to okEnvelope(snapshot)
                }
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to okEnvelope(
                    """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                call.path.endsWith("/media/reference") -> HttpStatusCode.OK to okEnvelope(
                    """{"mediaRef":"mref_1","expiresAtMs":1800000600000,"serverTimeMs":1800000000000}""",
                )
                call.path.endsWith("/sessions/prepare") -> HttpStatusCode.OK to okEnvelope(
                    """{"pendingId":"pnd_1","status":"prepared","requiredApprovals":[],"expiresAtMs":1800000120000,"decisionDeadlineMs":null,"preparedExpiresAtMs":1800000030000,"occupancyRevision":3,"stateRevision":13,"viewerRef":"vr_1","leaseKind":"interactive"}""",
                )
                call.path.endsWith("/sessions/commit") -> {
                    committed = true
                    HttpStatusCode.OK to okEnvelope(
                        """{"status":"committed","sessionId":"s_cut","itemId":"itm_cut","mode":"handoff","state":"opening","revision":14,"occupancyRevision":3,"stateRevision":14,"transferExpiresAtMs":1800000060000,"guestGate":false}""",
                    )
                }
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val events = mutableListOf<String>()
        val gate = ConnectLocalCutoverGate()
        gate.register(Any(), ConnectCutoverHooks(release = { events += "release" }, restore = { events += "restore" }))
        val controller = newController(server, gate = gate)
        controller.selectReceiver(TV_ID)
        controller.sendHandoff(
            viewer = viewer(),
            item = ConnectTransferItem(
                content = ConnectTransferContent(kind = "movie", catalogId = "movie:1", videoId = "movie:1"),
                mediaSource = ConnectMediaSource(url = "https://cdn.example.test/master.m3u8", kind = "hls"),
                positionMs = 5000,
            ),
        )
        assertEquals(listOf("release"), events)
        assertTrue(controller.state.value.localCutoverActive)

        ended = true
        controller.refreshActiveSnapshot()
        assertEquals(listOf("release", "restore"), events)
        assertFalse(controller.state.value.localCutoverActive)
        val phase = controller.state.value.phase
        assertTrue(phase is ConnectPhase.Failed)
        assertTrue(phase.message.contains("restored"))
    }

    @Test
    fun olderSnapshotDoesNotReplaceNewerState() = runTest {
        val server = ConnectTestServer()
        var staleSnapshot = false
        val olderSnapshot = PLAYING_SNAPSHOT.replace("\"revision\":12", "\"revision\":10")
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$TV_ID") ->
                    HttpStatusCode.OK to okEnvelope(if (staleSnapshot) olderSnapshot else PLAYING_SNAPSHOT)
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to okEnvelope(
                    """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newController(server)
        controller.selectReceiver(TV_ID)
        val context = viewer()
        controller.requestControl(context)
        assertEquals(12L, controller.state.value.snapshot?.revision)

        staleSnapshot = true
        controller.refreshSnapshot(context, TV_ID)
        assertEquals(12L, controller.state.value.snapshot?.revision)
        assertEquals("s_1", controller.state.value.snapshot?.current?.sessionId)
    }

    @Test
    fun staleCommitRetriesPrepareWithFreshSnapshot() = runTest {
        val server = ConnectTestServer()
        var commits = 0
        server.responder = { call ->
            when {
                call.method == "GET" && call.path.endsWith("/state/$TV_ID") -> HttpStatusCode.OK to okEnvelope(PLAYING_SNAPSHOT)
                call.path.endsWith("/control/acquire") -> HttpStatusCode.OK to okEnvelope(
                    """{"status":"granted","lease":{"leaseId":"ls_1","kind":"interactive","issuedAtMs":1800000000000,"expiresAtMs":1800000045000,"renewAfterMs":15000},"occupancyRevision":3,"stateRevision":12}""",
                )
                call.path.endsWith("/media/reference") -> HttpStatusCode.OK to okEnvelope(
                    """{"mediaRef":"mref_1","expiresAtMs":1800000600000,"serverTimeMs":1800000000000}""",
                )
                call.path.endsWith("/sessions/prepare") -> HttpStatusCode.OK to okEnvelope(
                    """{"pendingId":"pnd_1","status":"prepared","requiredApprovals":[],"expiresAtMs":1800000120000,"decisionDeadlineMs":null,"preparedExpiresAtMs":1800000030000,"occupancyRevision":3,"stateRevision":13,"viewerRef":"vr_1","leaseKind":"interactive"}""",
                )
                call.path.endsWith("/sessions/commit") -> {
                    commits += 1
                    if (commits == 1) {
                        HttpStatusCode.Conflict to errorEnvelope("STALE_STATE", "The TV state changed. Ask again.")
                    } else {
                        HttpStatusCode.OK to okEnvelope(
                            """{"status":"committed","sessionId":"s_1","itemId":"itm_1","mode":"handoff","state":"opening","revision":14,"occupancyRevision":3,"stateRevision":14,"transferExpiresAtMs":1800000060000,"guestGate":false}""",
                        )
                    }
                }
                call.path.endsWith("/sessions/cancel") -> HttpStatusCode.OK to okEnvelope("{}")
                else -> HttpStatusCode.NotFound to "{}"
            }
        }
        val controller = newController(server)
        controller.selectReceiver(TV_ID)
        controller.sendHandoff(
            viewer = viewer(),
            item = ConnectTransferItem(
                content = ConnectTransferContent(kind = "movie", catalogId = "movie:1", videoId = "movie:1"),
                mediaSource = ConnectMediaSource(url = "https://cdn.example.test/master.m3u8", kind = "hls"),
                positionMs = 5000,
            ),
        )
        assertEquals(2, server.countPath("/sessions/prepare"))
        assertEquals(2, server.countPath("/sessions/commit"))
        assertEquals(1, server.countPath("/sessions/cancel"))
        assertEquals(ConnectPhase.Playing, controller.state.value.phase)
        assertNull(controller.state.value.errorCode)
    }
}
