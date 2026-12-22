package com.nuvio.app.connect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Strict-enough envelope helpers. Unknown optional result fields are ignored; unknown request fields are never produced. */
internal object ConnectJson {
    val parser = Json { ignoreUnknownKeys = true; isLenient = false }

    fun parse(text: String): JsonElement = try {
        parser.parseToJsonElement(text)
    } catch (_: Throwable) {
        throw ConnectException("UNAVAILABLE", "The service sent an invalid response.", 0, retryable = false)
    }

    fun resultOf(envelope: JsonElement, requestId: String?): JsonElement {
        val obj = envelope as? JsonObject
            ?: throw ConnectException("UNAVAILABLE", "The service sent an invalid response.")
        val version = obj.long("v")
        if (version != null && version != ConnectLimits.PROTOCOL_VERSION.toLong()) {
            throw ConnectException("UPDATE_REQUIRED", CONNECT_UPDATE_REQUIRED_MESSAGE, 426)
        }
        if (obj.boolean("ok") != true) throw errorFromEnvelope(obj, requestId)
        return obj["result"] ?: JsonNull
    }

    fun errorFromEnvelope(obj: JsonObject, requestId: String?): ConnectException {
        val error = obj["error"] as? JsonObject
        val code = error?.string("code") ?: "UNAVAILABLE"
        val message = error?.string("message") ?: connectDefaultMessage(code)
        return ConnectException(
            code = code,
            message = message,
            httpStatus = 0,
            retryable = error?.boolean("retryable") == true,
            retryAfterMs = error?.long("retryAfterMs"),
            operationId = obj["requestId"]?.jsonPrimitiveContent() ?: requestId,
        )
    }

    fun errorMessage(code: String): String = connectDefaultMessage(code)
}

private fun connectDefaultMessage(code: String): String = when (code) {
    "INVALID_REQUEST" -> "The request is not valid."
    "UPDATE_REQUIRED" -> CONNECT_UPDATE_REQUIRED_MESSAGE
    "AUTH_REQUIRED" -> CONNECT_AUTH_REQUIRED_MESSAGE
    "NOT_ALLOWED" -> "This action is not allowed."
    "LOCAL_DECISION_REQUIRED" -> "Someone on the TV must decide."
    "NO_EXACT_MATCH" -> "That item is not available here."
    "OCCUPIED" -> "That TV is busy. Try again."
    "STALE_STATE" -> "The TV state changed. Refresh and try again."
    "ID_CONFLICT" -> "This request ID was already used for a different request."
    "EXPIRED" -> CONNECT_GENERIC_CODE_ERROR
    "UNSUPPORTED_MEDIA" -> "This TV cannot play that stream. Choose another stream or play on the phone."
    "RATE_LIMITED" -> "Too many attempts. Wait and try again."
    else -> "The service is not available. Try again."
}

internal fun JsonElement?.jsonPrimitiveContent(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> if (isString) content else contentOrNull
    else -> null
}

internal fun JsonObject.string(key: String): String? {
    val value = this[key] as? JsonPrimitive ?: return null
    return if (value is JsonNull) null else value.contentOrNull
}

internal fun JsonObject.long(key: String): Long? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value is JsonNull) return null
    return value.longOrNull ?: value.doubleOrNull?.toLong()
}

internal fun JsonObject.int(key: String): Int? = long(key)?.toInt()

internal fun JsonObject.boolean(key: String): Boolean? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value is JsonNull) return null
    return value.booleanOrNull
}

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.array(key: String): List<JsonElement> = (this[key] as? JsonArray)?.toList() ?: emptyList()

internal fun JsonObject.stringList(key: String): List<String> = array(key).mapNotNull { it.jsonPrimitiveContent() }

internal fun JsonObject.longList(key: String): List<Long> = emptyList()

internal fun buildConnectBody(requestId: String? = null, block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
    buildJsonObject {
        put("v", ConnectLimits.PROTOCOL_VERSION)
        if (requestId != null) put("requestId", requestId)
        block()
    }

internal fun connectContentJson(content: ConnectTransferContent): JsonObject = buildJsonObject {
    put("kind", content.kind)
    when (content.kind) {
        "live" -> {
            content.stationId?.let { put("stationId", it) }
            content.region?.let { put("region", it) }
            content.feed?.let { put("feed", it) }
        }
        "episode" -> {
            content.catalogId?.let { put("catalogId", it) }
            content.videoId?.let { put("videoId", it) }
            content.season?.let { put("season", it) }
            content.episode?.let { put("episode", it) }
        }
        else -> {
            content.catalogId?.let { put("catalogId", it) }
            content.videoId?.let { put("videoId", it) }
        }
    }
}

internal fun connectPreviewJson(title: String?): JsonObject? = title?.takeIf { it.isNotBlank() }?.let {
    buildJsonObject { put("title", it.take(256)) }
}

internal fun jsonArrayOfStrings(values: List<String>): JsonArray = buildJsonArray {
    values.forEach { add(JsonPrimitive(it)) }
}
