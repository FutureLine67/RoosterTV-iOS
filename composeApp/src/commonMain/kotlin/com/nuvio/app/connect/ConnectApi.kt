package com.nuvio.app.connect

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Typed view of the Rooster TV Connect v1 HTTP API. Tokens are passed by the controller on every
 * call and are only placed in the Authorization header. No token is ever added to a URL.
 */
interface ConnectApi {
    suspend fun directory(accountToken: String, controllerId: String? = null): DirectoryResult
    suspend fun liveHistory(accountToken: String, profileId: Int): ConnectLiveHistoryPage {
        throw UnsupportedOperationException("Live TV history is unavailable")
    }
    suspend fun claimGuest(accountToken: String?, body: JsonObject): GuestGrantResult
    suspend fun anonymousReceipts(receiptToken: String, controllerId: String, installationSecret: String, afterId: Long = 0): ConnectReceiptPage {
        throw UnsupportedOperationException("Guest history receipts are unavailable")
    }
    suspend fun acknowledgeAnonymousReceipts(receiptToken: String, controllerId: String, installationSecret: String, receiptIds: List<Long>): ConnectReceiptAckResult {
        throw UnsupportedOperationException("Guest history receipts are unavailable")
    }
    suspend fun acquire(token: String, body: JsonObject): LeaseResult
    suspend fun renew(token: String, body: JsonObject): LeaseResult
    suspend fun registerNext(token: String, body: JsonObject) {
        throw UnsupportedOperationException("Successor registration is unavailable")
    }
    suspend fun confirmAdvance(token: String, body: JsonObject) {
        throw UnsupportedOperationException("Automatic advancement confirmation is unavailable")
    }
    suspend fun release(token: String, body: JsonObject)
    suspend fun registerMediaReference(token: String, body: JsonObject): MediaReferenceResult
    suspend fun prepare(token: String, body: JsonObject): PrepareResult
    suspend fun commit(token: String, body: JsonObject): CommitResult
    suspend fun cancel(token: String, body: JsonObject)
    suspend fun command(token: String, body: JsonObject): CommandResult
    suspend fun state(token: String, receiverId: String, controllerId: String?): ConnectSnapshot
    suspend fun waitState(token: String, body: JsonObject): StateResult
    suspend fun operation(token: String, requestId: String, controllerId: String?): OperationResult
    suspend fun revoke(token: String, body: JsonObject): RevokeResult
}

class HttpConnectApi(
    private val client: HttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : ConnectApi {
    companion object {
        const val DEFAULT_BASE_URL = "https://api.roostertv.app/api/connect/v1"
    }

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
        isLenient = false
    }

    private suspend fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        body: JsonObject? = null,
    ): JsonElement {
        val url = if (path.startsWith("http")) path else "$baseUrl/${path.trimStart('/')}"
        val response = try {
            client.request(url) {
                this.method = method
                if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                if (body != null) {
                    header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    setBody(TextContent(json.encodeToString(JsonObject.serializer(), body), ContentType.Application.Json))
                }
            }
        } catch (error: Throwable) {
            throw ConnectApiException(
                code = "UNAVAILABLE",
                message = "The Connect service cannot be reached. Check your connection.",
                retryable = true,
                retryAfterMs = 2_000,
            )
        }
        val text = response.bodyAsText()
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (_: Throwable) {
            throw ConnectApiException(
                code = "UNAVAILABLE",
                message = "The Connect service returned an invalid response.",
                retryable = response.status.value >= 500,
                httpStatus = response.status.value,
            )
        }
        if (root["ok"]?.jsonPrimitive?.booleanOrNull != true) {
            val error = root["error"] as? JsonObject
            val code = error?.get("code")?.jsonPrimitive?.contentOrNull ?: "UNAVAILABLE"
            val message = error?.get("message")?.jsonPrimitive?.contentOrNull
                ?: "The service is not available. Try again."
            val retryable = error?.get("retryable")?.jsonPrimitive?.booleanOrNull == true
            val retryAfter = error?.get("retryAfterMs")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            val operationId = error?.get("operationId")?.jsonPrimitive?.contentOrNull
            throw ConnectApiException(
                code = code,
                message = message,
                retryable = retryable,
                retryAfterMs = retryAfter,
                httpStatus = response.status.value,
                operationId = operationId,
            )
        }
        return root["result"] ?: JsonNull
    }

    private suspend fun <T> post(token: String?, path: String, body: JsonObject, deserializer: kotlinx.serialization.DeserializationStrategy<T>): T =
        json.decodeFromJsonElement(deserializer, call(HttpMethod.Post, path, token, body))

    private suspend fun postUnit(token: String?, path: String, body: JsonObject) {
        call(HttpMethod.Post, path, token, body)
    }

    override suspend fun directory(accountToken: String, controllerId: String?): DirectoryResult {
        // The service only reports block state for this controller when it is named in the query.
        val query = if (controllerId.isNullOrBlank()) "" else "?controllerId=${encodeURIComponent(controllerId)}"
        return json.decodeFromJsonElement(
            DirectoryResult.serializer(),
            call(HttpMethod.Get, "receivers$query", accountToken),
        )
    }

    override suspend fun liveHistory(accountToken: String, profileId: Int): ConnectLiveHistoryPage =
        json.decodeFromJsonElement(
            ConnectLiveHistoryPage.serializer(),
            call(HttpMethod.Get, "history/live?profileId=$profileId", accountToken),
        )

    override suspend fun claimGuest(accountToken: String?, body: JsonObject): GuestGrantResult =
        post(accountToken, "challenges/claim", body, GuestGrantResult.serializer())

    override suspend fun anonymousReceipts(receiptToken: String, controllerId: String, installationSecret: String, afterId: Long): ConnectReceiptPage =
        post(
            receiptToken, "receipts/read",
            buildJsonObject {
                put("v", 1)
                put("requestId", connectRequestId("receipt-read"))
                put("controllerId", controllerId)
                put("installationSecret", installationSecret)
                put("afterId", afterId.coerceAtLeast(0))
            },
            ConnectReceiptPage.serializer(),
        )

    override suspend fun acknowledgeAnonymousReceipts(receiptToken: String, controllerId: String, installationSecret: String, receiptIds: List<Long>): ConnectReceiptAckResult =
        post(
            receiptToken, "receipts/ack",
            buildJsonObject {
                put("v", 1)
                put("requestId", connectRequestId("receipt"))
                put("controllerId", controllerId)
                put("installationSecret", installationSecret)
                put("receiptIds", kotlinx.serialization.json.JsonArray(receiptIds.map { JsonPrimitive(it) }))
            },
            ConnectReceiptAckResult.serializer(),
        )

    override suspend fun acquire(token: String, body: JsonObject): LeaseResult =
        post(token, "control/acquire", body, LeaseResult.serializer())

    override suspend fun renew(token: String, body: JsonObject): LeaseResult =
        post(token, "control/renew", body, LeaseResult.serializer())

    override suspend fun registerNext(token: String, body: JsonObject) =
        postUnit(token, "sessions/next", body)

    override suspend fun confirmAdvance(token: String, body: JsonObject) =
        postUnit(token, "sessions/advance-confirm", body)

    override suspend fun release(token: String, body: JsonObject) =
        postUnit(token, "control/release", body)

    override suspend fun registerMediaReference(token: String, body: JsonObject): MediaReferenceResult =
        post(token, "media/reference", body, MediaReferenceResult.serializer())

    override suspend fun prepare(token: String, body: JsonObject): PrepareResult =
        post(token, "sessions/prepare", body, PrepareResult.serializer())

    override suspend fun commit(token: String, body: JsonObject): CommitResult =
        post(token, "sessions/commit", body, CommitResult.serializer())

    override suspend fun cancel(token: String, body: JsonObject) =
        postUnit(token, "sessions/cancel", body)

    override suspend fun command(token: String, body: JsonObject): CommandResult =
        post(token, "commands", body, CommandResult.serializer())

    override suspend fun state(token: String, receiverId: String, controllerId: String?): ConnectSnapshot {
        val query = if (controllerId.isNullOrBlank()) "" else "?controllerId=${encodeURIComponent(controllerId)}"
        return decodeConnectSnapshot(call(HttpMethod.Get, "state/${encodeURIComponent(receiverId)}$query", token))
    }

    override suspend fun waitState(token: String, body: JsonObject): StateResult =
        post(token, "state/wait", body, StateResult.serializer())

    override suspend fun operation(token: String, requestId: String, controllerId: String?): OperationResult {
        val query = if (controllerId.isNullOrBlank()) "" else "?controllerId=${encodeURIComponent(controllerId)}"
        return json.decodeFromJsonElement(
            OperationResult.serializer(),
            call(HttpMethod.Get, "operations/${encodeURIComponent(requestId)}$query", token),
        )
    }

    override suspend fun revoke(token: String, body: JsonObject): RevokeResult =
        post(token, "access/revoke", body, RevokeResult.serializer())

    private fun encodeURIComponent(value: String): String = buildString {
        for (char in value) {
            if (char.isLetterOrDigit() || char in "-_.~") append(char)
            else {
                val bytes = char.toString().encodeToByteArray()
                for (byte in bytes) {
                    append('%')
                    append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
                }
            }
        }
    }
}

/** Helpers shared by the controller and tests for safe Connect JSON request bodies. */
object ConnectBodies {
    fun guestClaim(controllerId: String, installationSecret: String, code: String? = null, qrHandle: String? = null, requestId: String = connectRequestId("claim"), profileName: String? = null): JsonObject =
        buildJsonObject {
            put("v", 1)
            put("requestId", requestId)
            put("controllerId", controllerId)
            put("installationSecret", installationSecret)
            if (code != null) put("code", code)
            if (qrHandle != null) put("qrHandle", qrHandle)
            ConnectIds.text(profileName)?.let { put("profileName", it) }
        }

    fun acquire(
        receiverId: String,
        generation: String,
        controllerId: String,
        purpose: String? = null,
        requestId: String = connectRequestId("acq"),
    ): JsonObject = buildJsonObject {
        put("v", 1)
        put("requestId", requestId)
        put("receiverId", receiverId)
        put("generation", generation)
        put("controllerId", controllerId)
        if (purpose != null) put("purpose", purpose)
    }

    fun renew(receiverId: String, generation: String, controllerId: String, leaseId: String, requestId: String = connectRequestId("renew")): JsonObject =
        buildJsonObject {
            put("v", 1)
            put("requestId", requestId)
            put("receiverId", receiverId)
            put("generation", generation)
            put("controllerId", controllerId)
            put("leaseId", leaseId)
        }

    fun release(receiverId: String, generation: String, controllerId: String, leaseId: String, requestId: String = connectRequestId("rel")): JsonObject =
        buildJsonObject {
            put("v", 1)
            put("requestId", requestId)
            put("receiverId", receiverId)
            put("generation", generation)
            put("controllerId", controllerId)
            put("leaseId", leaseId)
        }

    fun mediaReference(
        receiverId: String,
        generation: String,
        controllerId: String,
        content: ConnectContent,
        descriptor: ConnectMediaDescriptor,
        requestId: String = connectRequestId("mref"),
        json: Json = ConnectJson,
    ): JsonObject = buildJsonObject {
        put("v", 1)
        put("requestId", requestId)
        put("receiverId", receiverId)
        put("generation", generation)
        put("controllerId", controllerId)
        put("content", json.encodeToJsonElement(ConnectContent.serializer(), content.sanitized()))
        putJsonObject("descriptor") {
            put("kind", descriptor.kind)
            put("url", descriptor.url)
            if (descriptor.headers.isNotEmpty()) {
                putJsonObject("headers") {
                    descriptor.headers.forEach { (key, value) -> put(key, value) }
                }
            }
            if (descriptor.expiresAtMs != null) put("expiresAtMs", descriptor.expiresAtMs)
        }
    }

    fun prepare(
        receiverId: String,
        generation: String,
        controllerId: String,
        leaseId: String,
        mode: String,
        occupancyRevision: Int,
        content: ConnectContent,
        positionMs: Long? = null,
        mediaRef: String? = null,
        next: ConnectNext? = null,
        preview: ConnectPreview? = null,
        profileId: Int? = null,
        viewerRef: String? = null,
        audioLanguage: String? = null,
        requestId: String = connectRequestId("prep"),
        json: Json = ConnectJson,
        profileName: String? = null,
    ): JsonObject = buildJsonObject {
        put("v", 1)
        put("requestId", requestId)
        put("receiverId", receiverId)
        put("generation", generation)
        put("controllerId", controllerId)
        put("leaseId", leaseId)
        put("mode", mode)
        put("occupancyRevision", occupancyRevision)
        // Local mode carries no media link and no prepared next item.
        if (mode == "handoff") {
            if (positionMs != null) put("positionMs", positionMs)
            if (mediaRef != null) put("mediaRef", mediaRef)
            if (next != null) {
                // The prepared successor carries the same safe ids as the item itself.
                val safeNext = next.copy(content = next.content.sanitized())
                put("next", json.encodeToJsonElement(ConnectNext.serializer(), safeNext))
            }
        }
        if (profileId != null) put("profileId", profileId)
        if (viewerRef != null) put("viewerRef", viewerRef)
        ConnectIds.text(profileName)?.let { put("profileName", it) }
        ConnectIds.language(audioLanguage)?.let { put("audioLanguage", it) }
        if (preview != null) put("preview", json.encodeToJsonElement(ConnectPreview.serializer(), preview))
        put("content", json.encodeToJsonElement(ConnectContent.serializer(), content.sanitized()))
    }

    fun commit(
        receiverId: String,
        generation: String,
        controllerId: String,
        leaseId: String,
        pendingId: String,
        stateRevision: Int,
        positionMs: Long? = null,
        requestId: String = connectRequestId("commit"),
    ): JsonObject = buildJsonObject {
        put("v", 1)
        put("requestId", requestId)
        put("receiverId", receiverId)
        put("generation", generation)
        put("controllerId", controllerId)
        put("leaseId", leaseId)
        put("pendingId", pendingId)
        put("stateRevision", stateRevision)
        if (positionMs != null) put("positionMs", positionMs)
    }

    fun cancel(receiverId: String, generation: String, controllerId: String, leaseId: String?, pendingId: String, requestId: String = connectRequestId("cancel")): JsonObject =
        buildJsonObject {
            put("v", 1)
            put("requestId", requestId)
            put("receiverId", receiverId)
            put("generation", generation)
            put("controllerId", controllerId)
            if (leaseId != null) put("leaseId", leaseId)
            put("pendingId", pendingId)
        }

    fun command(
        receiverId: String,
        generation: String,
        controllerId: String,
        leaseId: String,
        action: String,
        args: JsonObject,
        commandId: String = connectCommandId(),
        expectedSessionId: String? = null,
        expectedItemId: String? = null,
        requestId: String = connectRequestId("cmd"),
    ): JsonObject = buildJsonObject {
        put("v", 1)
        put("requestId", requestId)
        put("commandId", commandId)
        put("receiverId", receiverId)
        put("generation", generation)
        put("controllerId", controllerId)
        put("leaseId", leaseId)
        if (expectedSessionId != null) put("expectedSessionId", expectedSessionId)
        if (expectedItemId != null) put("expectedItemId", expectedItemId)
        put("action", action)
        put("args", args)
    }

    fun stateWait(receiverId: String, lastRevision: Int, waitMs: Long, controllerId: String? = null): JsonObject =
        buildJsonObject {
            put("v", 1)
            put("receiverId", receiverId)
            put("lastRevision", lastRevision)
            put("waitMs", waitMs)
            if (controllerId != null) put("controllerId", controllerId)
        }

    fun revoke(receiverId: String, scope: String, controllerId: String, targetControllerId: String? = null, requestId: String = connectRequestId("revoke")): JsonObject =
        buildJsonObject {
            put("v", 1)
            put("requestId", requestId)
            put("receiverId", receiverId)
            put("controllerId", controllerId)
            put("scope", scope)
            if (targetControllerId != null) put("targetControllerId", targetControllerId)
        }
}

internal val ConnectJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
}

/**
 * `GET state` returns `{ snapshot, full, serverTimeMs }`, the same envelope as `state/wait`.
 * A payload without a `snapshot` field is decoded as the snapshot itself.
 */
internal fun decodeConnectSnapshot(result: JsonElement): ConnectSnapshot {
    val wrapper = result as? JsonObject
    val snapshot = wrapper?.get("snapshot") ?: result
    return ConnectJson.decodeFromJsonElement(ConnectSnapshot.serializer(), snapshot)
}
