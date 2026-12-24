package com.nuvio.app.connect

import io.ktor.client.HttpClient
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun connectBackoffMs(attempt: Int): Long {
    val shift = (attempt - 1).coerceIn(0, 5)
    return (1_000L shl shift).coerceAtMost(30_000L)
}

/**
 * One HTTP boundary for the Connect v1 API. Credentials only travel in the Authorization header.
 * Mutations are retried with the same requestId and body so the server can deduplicate them.
 */
class ConnectHttp(
    private val http: HttpClient,
    private val baseUrl: String = "https://api.roostertv.app",
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val maxAttempts: Int = 3,
) {
    suspend fun <T> call(
        method: HttpMethod,
        path: String,
        bearer: String?,
        body: JsonObject? = null,
        requestId: String? = null,
        parse: (JsonElement) -> T,
    ): T {
        var attempt = 0
        var last: ConnectException? = null
        while (attempt < maxAttempts) {
            attempt += 1
            val url = baseUrl.trimEnd('/') + ConnectLimits.BASE_PATH + "/" + path.trimStart('/')
            val response = try {
                http.request(url) {
                    this.method = method
                    headers.append(HttpHeaders.Accept, "application/json")
                    if (!bearer.isNullOrBlank()) headers.append(HttpHeaders.Authorization, "Bearer $bearer")
                    if (body != null) {
                        contentType(ContentType.Application.Json)
                        setBody(body.toString())
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                val error = ConnectException("UNAVAILABLE", "The TV did not answer. Check the TV and try again.", 0, retryable = true)
                last = error
                if (attempt >= maxAttempts) throw error
                sleep(connectBackoffMs(attempt))
                continue
            }
            val status = response.status.value
            val text = try {
                response.bodyAsText()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                ""
            }
            val retryAfterHeader = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()?.times(1000L)
            val envelope: JsonObject? = try {
                ConnectJson.parse(text) as? JsonObject
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
            if (status in 200..299 && envelope?.boolean("ok") == true) {
                return parse(ConnectJson.resultOf(envelope, requestId))
            }
            val baseError = if (envelope != null) {
                ConnectJson.errorFromEnvelope(envelope, requestId)
            } else {
                val code = when (status) {
                    401 -> "AUTH_REQUIRED"
                    403 -> "NOT_ALLOWED"
                    404 -> "NO_EXACT_MATCH"
                    409 -> "OCCUPIED"
                    410 -> "EXPIRED"
                    422 -> "UNSUPPORTED_MEDIA"
                    426 -> "UPDATE_REQUIRED"
                    429 -> "RATE_LIMITED"
                    503 -> "UNAVAILABLE"
                    else -> "UNAVAILABLE"
                }
                ConnectException(code, ConnectJson.errorMessage(code), status)
            }
            val error = ConnectException(
                code = baseError.code,
                message = baseError.message ?: ConnectJson.errorMessage(baseError.code),
                httpStatus = status,
                retryable = baseError.retryable || status == 429 || status == 503,
                retryAfterMs = baseError.retryAfterMs ?: retryAfterHeader,
                operationId = baseError.operationId,
            )
            last = error
            if (error.code == "UPDATE_REQUIRED" || !error.retryable || attempt >= maxAttempts) throw error
            val waitMs = (error.retryAfterMs?.takeIf { it > 0 } ?: connectBackoffMs(attempt)).coerceAtMost(30_000L)
            sleep(waitMs)
        }
        throw last ?: ConnectException("UNAVAILABLE", "The service is not available. Try again.", 0, retryable = true)
    }
}

class ConnectClient(
    private val http: ConnectHttp,
    private val random: kotlin.random.Random = kotlin.random.Random.Default,
) {
    constructor(client: HttpClient, baseUrl: String = "https://api.roostertv.app") : this(ConnectHttp(client, baseUrl))
    constructor(client: HttpClient, baseUrl: String, random: kotlin.random.Random) : this(ConnectHttp(client, baseUrl), random)

    private fun requestId(prefix: String): String = newConnectRequestId(prefix, random)

    // ---- Phone / controller routes --------------------------------------

    suspend fun listReceivers(accessToken: String, controllerId: String): List<ConnectDevice> {
        val path = "receivers" + (if (controllerId.isNotBlank()) "?controllerId=${encodeQuery(controllerId)}" else "")
        return http.call(HttpMethod.Get, path, accessToken) { result ->
            val root = result as? JsonObject ?: return@call emptyList()
            (root["receivers"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                ConnectDevice(
                    receiverId = obj.string("receiverId") ?: return@mapNotNull null,
                    name = obj.string("name") ?: "Rooster TV",
                    platform = obj.string("platform") ?: "",
                    product = obj.string("product") ?: "",
                    edition = obj.string("edition") ?: "",
                    presence = obj.string("presence") ?: "offline",
                    status = obj.string("status") ?: "offline",
                    blocked = obj.boolean("blocked") == true,
                    capabilitiesRevision = obj.int("capabilitiesRevision") ?: 0,
                    capabilities = obj.obj("capabilities"),
                )
            }
        }
    }

    suspend fun claimGuestCode(accessToken: String?, installation: ConnectInstallation, rawCode: String): ConnectGuestGrant {
        val code = normalizeGuestCode(rawCode)
            ?: throw ConnectException("EXPIRED", CONNECT_GENERIC_CODE_ERROR, 410)
        val rid = requestId("claim")
        val body = buildConnectBody(rid) {
            put("controllerId", installation.controllerId)
            put("installationSecret", installation.installationSecret)
            put("code", code)
        }
        return http.call(HttpMethod.Post, "challenges/claim", accessToken, body, rid) { result ->
            val obj = result as? JsonObject ?: throw ConnectException("UNAVAILABLE", "Invalid response.")
            ConnectGuestGrant(
                grantToken = obj.string("grantToken") ?: throw ConnectException("UNAVAILABLE", "Invalid response."),
                grantId = obj.string("grantId") ?: "",
                receiverId = obj.string("receiverId") ?: "",
                generation = obj.string("generation") ?: "",
                receiverName = obj.string("receiverName") ?: "Rooster TV",
                guestLabel = obj.string("guestLabel") ?: "Guest",
                allowedActions = obj.stringList("allowedActions"),
                idleExpiresAtMs = obj.long("idleExpiresAtMs"),
                maxExpiresAtMs = obj.long("maxExpiresAtMs"),
            )
        }
    }

    suspend fun acquireControl(
        token: String,
        receiverId: String,
        generation: String,
        controllerId: String,
        purpose: String = "interactive",
    ): ConnectAcquireResult {
        val rid = requestId("acq")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId)
            put("generation", generation)
            put("controllerId", controllerId)
            if (purpose != "interactive") put("purpose", purpose)
        }
        return http.call(HttpMethod.Post, "control/acquire", token, body, rid) { result ->
            parseAcquire(result)
        }
    }

    suspend fun renewControl(token: String, receiverId: String, generation: String, controllerId: String, leaseId: String): ConnectAcquireResult {
        val rid = requestId("renew")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("controllerId", controllerId); put("leaseId", leaseId)
        }
        return http.call(HttpMethod.Post, "control/renew", token, body, rid) { parseAcquire(it) }
    }

    suspend fun releaseControl(token: String, receiverId: String, generation: String, controllerId: String, leaseId: String) {
        val rid = requestId("release")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("controllerId", controllerId); put("leaseId", leaseId)
        }
        http.call(HttpMethod.Post, "control/release", token, body, rid) { }
    }

    suspend fun registerMediaReference(
        token: String,
        receiverId: String,
        generation: String,
        controllerId: String,
        content: ConnectTransferContent,
        source: ConnectMediaSource,
        isGuest: Boolean,
    ): ConnectMediaReference {
        val safe = sanitizeConnectMediaSource(source, isGuest)
        val rid = requestId("mref")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("controllerId", controllerId)
            put("content", connectContentJson(content))
            put("descriptor", buildJsonObject {
                put("kind", safe.kind ?: "file")
                put("url", safe.url)
                if (safe.headers.isNotEmpty()) {
                    put("headers", buildJsonObject {
                        safe.headers.forEach { (key, value) -> put(key, value) }
                    })
                }
            })
        }
        return http.call(HttpMethod.Post, "media/reference", token, body, rid) { result ->
            val obj = result as? JsonObject ?: throw ConnectException("UNAVAILABLE", "Invalid response.")
            ConnectMediaReference(
                mediaRef = obj.string("mediaRef") ?: throw ConnectException("UNAVAILABLE", "Invalid response."),
                expiresAtMs = obj.long("expiresAtMs"),
            )
        }
    }

    suspend fun prepareHandoff(
        token: String,
        receiverId: String,
        generation: String,
        controllerId: String,
        leaseId: String,
        viewer: ConnectViewerContext,
        occupancyRevision: Long,
        item: ConnectTransferItem,
        viewerRef: String? = null,
    ): ConnectPrepareResult {
        if (!viewer.valid) throw ConnectException("NOT_ALLOWED", "Profile is not verified.")
        val rid = requestId("prep")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("controllerId", controllerId); put("leaseId", leaseId)
            put("mode", "handoff"); put("occupancyRevision", occupancyRevision)
            if (viewer.isGuest) {
                if (!viewerRef.isNullOrBlank()) put("viewerRef", viewerRef)
                viewer.profileId?.let { put("profileId", it) }
            } else {
                put("profileId", viewer.profileId ?: 0)
                if (!viewerRef.isNullOrBlank()) put("viewerRef", viewerRef)
            }
            put("content", connectContentJson(item.content))
            item.mediaRef?.takeIf { it.isNotBlank() }?.let { put("mediaRef", it.take(200)) }
            put("positionMs", item.positionMs.coerceAtLeast(0))
            item.audioLanguage?.takeIf { it.isNotBlank() }?.let { put("audioLanguage", it) }
            item.captions?.let { put("captions", it) }
            connectPreviewJson(item.previewTitle)?.let { put("preview", it) }
            item.next?.let { next ->
                put("next", buildJsonObject {
                    put("ref", next.ref)
                    put("content", connectContentJson(next.content))
                    next.mediaRef?.takeIf { it.isNotBlank() }?.let { put("mediaRef", it.take(200)) }
                    connectPreviewJson(next.previewTitle)?.let { put("preview", it) }
                })
            }
        }
        return http.call(HttpMethod.Post, "sessions/prepare", token, body, rid) { parsePrepare(it) }
    }

    suspend fun prepareLocal(
        token: String,
        receiverId: String,
        generation: String,
        controllerId: String,
        leaseId: String,
        viewer: ConnectViewerContext,
        occupancyRevision: Long,
        content: ConnectTransferContent,
        previewTitle: String? = null,
        viewerRef: String? = null,
    ): ConnectPrepareResult {
        if (!viewer.valid) throw ConnectException("NOT_ALLOWED", "Profile is not verified.")
        val rid = requestId("prep")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("controllerId", controllerId); put("leaseId", leaseId)
            put("mode", "local"); put("occupancyRevision", occupancyRevision)
            if (viewer.isGuest) {
                if (!viewerRef.isNullOrBlank()) put("viewerRef", viewerRef)
                viewer.profileId?.let { put("profileId", it) }
            } else {
                // Play using TV keeps the TV profile; no profileId or viewerRef are sent.
            }
            put("content", connectContentJson(content))
            connectPreviewJson(previewTitle)?.let { put("preview", it) }
        }
        return http.call(HttpMethod.Post, "sessions/prepare", token, body, rid) { parsePrepare(it) }
    }

    suspend fun commitSession(
        token: String,
        receiverId: String,
        generation: String,
        controllerId: String,
        leaseId: String,
        pendingId: String,
        stateRevision: Long,
        positionMs: Long? = null,
    ): JsonObject {
        val rid = requestId("commit")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("controllerId", controllerId); put("leaseId", leaseId)
            put("pendingId", pendingId); put("stateRevision", stateRevision)
            positionMs?.let { put("positionMs", it.coerceAtLeast(0)) }
        }
        return http.call(HttpMethod.Post, "sessions/commit", token, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun cancelSession(token: String, receiverId: String, generation: String, controllerId: String, leaseId: String, pendingId: String) {
        val rid = requestId("cancel")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("controllerId", controllerId); put("leaseId", leaseId); put("pendingId", pendingId)
        }
        http.call(HttpMethod.Post, "sessions/cancel", token, body, rid) { }
    }

    suspend fun getState(token: String, receiverId: String, controllerId: String? = null): ConnectStateSnapshot {
        val query = when {
            controllerId.isNullOrBlank() -> ""
            else -> "?controllerId=${encodeQuery(controllerId)}"
        }
        return http.call(HttpMethod.Get, "state/${encodePath(receiverId)}$query", token) { result ->
            parseSnapshot(result)
        }
    }

    /** Waits up to [waitMs] for the TV state to change after [lastRevision]. */
    suspend fun waitState(
        token: String,
        receiverId: String,
        lastRevision: Long,
        waitMs: Long,
        controllerId: String? = null,
    ): ConnectStateSnapshot {
        val rid = requestId("statewait")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId)
            put("lastRevision", lastRevision)
            put("waitMs", waitMs.coerceIn(0L, 20_000L))
            if (!controllerId.isNullOrBlank()) put("controllerId", controllerId)
        }
        return http.call(HttpMethod.Post, "state/wait", token, body, rid) { result -> parseSnapshot(result) }
    }

    suspend fun getOperation(token: String, requestId: String, controllerId: String? = null): ConnectOperation {
        val query = if (controllerId.isNullOrBlank()) "" else "?controllerId=${encodeQuery(controllerId)}"
        return http.call(HttpMethod.Get, "operations/${encodePath(requestId)}$query", token) { result ->
            val obj = result as? JsonObject ?: throw ConnectException("UNAVAILABLE", "Invalid response.")
            ConnectOperation(
                requestId = obj.string("requestId") ?: requestId,
                status = obj.string("status") ?: "pending",
                httpStatus = obj.int("httpStatus") ?: 200,
                errorCode = obj.obj("error")?.string("code"),
                errorMessage = obj.obj("error")?.string("message"),
                raw = obj,
            )
        }
    }

    suspend fun sendCommand(
        token: String,
        receiverId: String,
        generation: String,
        controllerId: String,
        leaseId: String,
        action: String,
        args: JsonObject,
        expectedSessionId: String?,
        expectedItemId: String?,
        commandId: String = newConnectRequestId("cmd", random),
    ): ConnectCommandReceipt {
        if (action !in ConnectNavigationActions && action !in ConnectPlaybackActions) {
            throw ConnectException("INVALID_REQUEST", "This action is not supported.", 400)
        }
        val rid = requestId("cmdreq")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("controllerId", controllerId); put("leaseId", leaseId)
            put("commandId", commandId); put("action", action); put("args", args)
            expectedSessionId?.let { put("expectedSessionId", it) }
            expectedItemId?.let { put("expectedItemId", it) }
        }
        return http.call(HttpMethod.Post, "commands", token, body, rid) { result ->
            val obj = result as? JsonObject ?: throw ConnectException("UNAVAILABLE", "Invalid response.")
            ConnectCommandReceipt(
                accepted = obj.boolean("accepted") == true,
                commandId = obj.string("commandId") ?: commandId,
                seq = obj.long("seq"),
                expiresAtMs = obj.long("expiresAtMs"),
                stateRevision = obj.long("stateRevision"),
                raw = obj,
            )
        }
    }

    suspend fun revokeAccess(
        token: String,
        receiverId: String,
        controllerId: String? = null,
        generation: String? = null,
        scope: String,
        targetControllerId: String? = null,
    ) {
        val rid = requestId("revoke")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId)
            controllerId?.let { put("controllerId", it) }
            generation?.let { put("generation", it) }
            put("scope", scope)
            targetControllerId?.let { put("targetControllerId", it) }
        }
        http.call(HttpMethod.Post, "access/revoke", token, body, rid) { }
    }

    // ---- Receiver routes -------------------------------------------------

    suspend fun openReceiver(
        accessToken: String?,
        installation: ConnectInstallation,
        buildId: String,
        platform: String,
        product: String,
        edition: String,
        name: String,
        foreground: Boolean = true,
    ): JsonObject {
        val rid = requestId("open")
        val body = buildConnectBody(rid) {
            put("installationId", installation.installationId)
            put("installationSecret", installation.installationSecret)
            put("buildId", buildId)
            put("platform", platform); put("product", product); put("edition", edition)
            put("name", name.take(64))
            put("capabilities", buildJsonObject {
                put("actions", jsonArrayOfStrings(ConnectPlaybackActions.toList()))
                put("navigation", jsonArrayOfStrings(ConnectNavigationActions.toList()))
            })
            put("foreground", foreground)
        }
        return http.call(HttpMethod.Post, "receivers/open", accessToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun heartbeatReceiver(receiverToken: String, receiverId: String, generation: String, foreground: Boolean = true): JsonObject {
        val rid = requestId("hb")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation); put("foreground", foreground)
        }
        return http.call(HttpMethod.Post, "receivers/heartbeat", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun closeReceiver(receiverToken: String, receiverId: String, generation: String) {
        val rid = requestId("close")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
        }
        http.call(HttpMethod.Post, "receivers/close", receiverToken, body, rid) { }
    }

    suspend fun issueGuestChallenge(receiverToken: String, receiverId: String, generation: String): JsonObject {
        val rid = requestId("ch")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
        }
        return http.call(HttpMethod.Post, "challenges", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun cancelGuestChallenge(receiverToken: String, receiverId: String, generation: String) {
        val rid = requestId("chcancel")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
        }
        http.call(HttpMethod.Post, "challenges/cancel", receiverToken, body, rid) { }
    }

    suspend fun decide(
        receiverToken: String,
        receiverId: String,
        generation: String,
        pendingId: String,
        purpose: String,
        approve: Boolean,
        occupancyRevision: Long,
        promptNonce: String,
    ): JsonObject {
        val rid = requestId("dec")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("pendingId", pendingId); put("purpose", purpose)
            put("decision", if (approve) "approve" else "decline")
            put("occupancyRevision", occupancyRevision); put("promptNonce", promptNonce)
        }
        return http.call(HttpMethod.Post, "decisions", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun inboxWait(receiverToken: String, receiverId: String, generation: String, cursor: Long, waitMs: Long): JsonObject {
        val rid = requestId("inbox")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("cursor", cursor); put("waitMs", waitMs.coerceIn(0, ConnectLimits.LONG_POLL_MS))
        }
        return http.call(HttpMethod.Post, "inbox/wait", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun inboxAck(receiverToken: String, receiverId: String, generation: String, cursor: Long, results: List<JsonObject>): JsonObject {
        val rid = requestId("ack")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation); put("cursor", cursor)
            put("results", kotlinx.serialization.json.JsonArray(results))
        }
        return http.call(HttpMethod.Post, "inbox/ack", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun postEvent(receiverToken: String, body: JsonObject): JsonObject {
        val rid = body.string("requestId") ?: requestId("ev")
        return http.call(HttpMethod.Post, "events", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun redeemMedia(receiverToken: String, receiverId: String, generation: String, sessionId: String, itemId: String, transferRef: String): JsonObject {
        val rid = requestId("redeem")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("sessionId", sessionId); put("itemId", itemId); put("transferRef", transferRef)
        }
        return http.call(HttpMethod.Post, "media/redeem", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun refreshMedia(receiverToken: String, receiverId: String, generation: String, sessionId: String, itemId: String, mediaAccessId: String): JsonObject {
        val rid = requestId("refresh")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            put("sessionId", sessionId); put("itemId", itemId); put("mediaAccessId", mediaAccessId)
        }
        return http.call(HttpMethod.Post, "media/refresh", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }

    suspend fun endSession(
        receiverToken: String,
        receiverId: String,
        generation: String,
        reason: String,
        sessionId: String? = null,
        itemId: String? = null,
        finalPositionMs: Long? = null,
        finalObservedAtMs: Long? = null,
    ): JsonObject {
        val rid = requestId("end")
        val body = buildConnectBody(rid) {
            put("receiverId", receiverId); put("generation", generation)
            sessionId?.let { put("sessionId", it) }
            itemId?.let { put("itemId", it) }
            put("reason", reason)
            if (finalPositionMs != null && finalObservedAtMs != null) {
                put("final", buildJsonObject {
                    put("positionMs", finalPositionMs.coerceAtLeast(0))
                    put("observedAtMs", finalObservedAtMs)
                })
            }
        }
        return http.call(HttpMethod.Post, "sessions/end", receiverToken, body, rid) { it as? JsonObject ?: buildJsonObject { } }
    }
}

private fun encodeQuery(value: String): String = buildString {
    for (ch in value) {
        if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.' || ch == '~') append(ch)
        else {
            val bytes = ch.toString().encodeToByteArray()
            for (b in bytes) {
                append('%')
                append("0123456789ABCDEF"[((b.toInt() ushr 4) and 0x0f)])
                append("0123456789ABCDEF"[b.toInt() and 0x0f])
            }
        }
    }
}

private fun encodePath(value: String): String = encodeQuery(value)

private fun parseLease(obj: JsonObject): ConnectLease? {
    val lease = obj.obj("lease") ?: return null
    return ConnectLease(
        leaseId = lease.string("leaseId") ?: return null,
        kind = lease.string("kind") ?: "interactive",
        issuedAtMs = lease.long("issuedAtMs") ?: 0L,
        expiresAtMs = lease.long("expiresAtMs") ?: 0L,
        renewAfterMs = lease.long("renewAfterMs") ?: ConnectLimits.LEASE_RENEW_AFTER_MS,
    )
}

private fun parseAcquire(result: JsonElement): ConnectAcquireResult {
    val obj = result as? JsonObject ?: throw ConnectException("UNAVAILABLE", "Invalid response.")
    return ConnectAcquireResult(
        status = obj.string("status") ?: "unknown",
        lease = parseLease(obj),
        pendingId = obj.string("pendingId"),
        requiredApprovals = obj.stringList("requiredApprovals"),
        expiresAtMs = obj.long("expiresAtMs"),
        decisionDeadlineMs = obj.long("decisionDeadlineMs"),
        occupancyRevision = obj.long("occupancyRevision") ?: 0L,
        stateRevision = obj.long("stateRevision") ?: 0L,
    )
}

private fun parsePrepare(result: JsonElement): ConnectPrepareResult {
    val obj = result as? JsonObject ?: throw ConnectException("UNAVAILABLE", "Invalid response.")
    return ConnectPrepareResult(
        pendingId = obj.string("pendingId") ?: throw ConnectException("UNAVAILABLE", "Invalid response."),
        status = obj.string("status") ?: "prepared",
        requiredApprovals = obj.stringList("requiredApprovals"),
        expiresAtMs = obj.long("expiresAtMs") ?: 0L,
        decisionDeadlineMs = obj.long("decisionDeadlineMs"),
        preparedExpiresAtMs = obj.long("preparedExpiresAtMs"),
        occupancyRevision = obj.long("occupancyRevision") ?: 0L,
        stateRevision = obj.long("stateRevision") ?: 0L,
        viewerRef = obj.string("viewerRef"),
        leaseKind = obj.string("leaseKind"),
    )
}

private fun parseConnectTracks(obj: JsonObject): ConnectTracks? {
    fun list(key: String): List<ConnectTrack> = obj.array(key).mapNotNull { entry ->
        val item = entry as? JsonObject ?: return@mapNotNull null
        val id = item.string("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        ConnectTrack(
            id = id,
            label = item.string("label"),
            language = item.string("language"),
            selected = item.boolean("selected") == true,
        )
    }
    val tracks = ConnectTracks(audio = list("audio"), subtitles = list("subtitles"))
    return tracks.takeUnless { it.isEmpty }
}

private fun parseSnapshot(result: JsonElement): ConnectStateSnapshot {
    val wrapper = result as? JsonObject ?: throw ConnectException("UNAVAILABLE", "Invalid response.")
    val snap = wrapper.obj("snapshot") ?: wrapper
    val currentObj = snap.obj("current")
    val current = currentObj?.let { cur ->
        val preview = cur.obj("preview")
        ConnectSession(
            sessionId = cur.string("sessionId") ?: "",
            itemId = cur.string("itemId") ?: "",
            state = cur.string("state") ?: "opening",
            watchConfirmed = cur.boolean("watchConfirmed") == true,
            positionMs = cur.long("positionMs") ?: 0L,
            durationMs = cur.long("durationMs"),
            seekable = cur.boolean("seekable") == true,
            audioTrackId = cur.string("audioTrackId"),
            subtitleTrackId = cur.string("subtitleTrackId"),
            title = preview?.string("title") ?: cur.obj("content")?.let { c ->
                c.string("title")
            },
            trackRevision = cur.long("trackRevision") ?: 0L,
            tracks = cur.obj("tracks")?.let(::parseConnectTracks),
            nextOffered = cur.boolean("nextOffered") == true,
            contentKind = cur.obj("content")?.string("kind"),
        )
    }
    val pendingObj = snap.obj("pending")
    return ConnectStateSnapshot(
        revision = snap.long("revision") ?: snap.long("stateRevision") ?: 0L,
        occupancyRevision = snap.long("occupancyRevision") ?: 0L,
        generation = snap.string("generation") ?: "",
        availability = snap.string("availability") ?: "ready",
        guestGate = snap.boolean("guestGate") == true,
        occupiedBy = snap.string("occupiedBy"),
        current = current,
        pendingStatus = pendingObj?.string("status"),
        pendingId = pendingObj?.string("pendingId"),
        raw = snap,
    )
}
