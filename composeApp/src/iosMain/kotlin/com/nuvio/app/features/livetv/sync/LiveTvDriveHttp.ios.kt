package com.nuvio.app.features.livetv.sync

import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256_DIGEST_LENGTH
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSUserDefaults
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

private const val STORE_PREFIX = "livetv_drive_sync."

internal actual object LiveTvDriveHttp {
    private val http by lazy { createApiHttpClient() }
    private val defaults get() = NSUserDefaults.standardUserDefaults

    actual suspend fun postForm(url: String, fields: Map<String, String>): DriveHttpResponse {
        val form = fields.entries.joinToString("&") { (key, value) ->
            "${key.encodeURLParameter(spaceToPlus = true)}=${value.encodeURLParameter(spaceToPlus = true)}"
        }
        val response = http.post(url) {
            contentType(ContentType.parse("application/x-www-form-urlencoded"))
            setBody(form)
        }
        return DriveHttpResponse(response.status.value, response.bodyAsText())
    }

    actual suspend fun request(
        method: String,
        url: String,
        token: String,
        contentType: String?,
        body: String?,
    ): DriveHttpResponse {
        val requestMethod = when (method.uppercase()) {
            "POST" -> HttpMethod.Post
            "PATCH" -> HttpMethod.Patch
            "DELETE" -> HttpMethod.Delete
            else -> HttpMethod.Get
        }
        val response = http.request(url) {
            this.method = requestMethod
            header(HttpHeaders.Authorization, "Bearer $token")
            if (body != null) {
                contentType(ContentType.parse(contentType ?: "application/json; charset=UTF-8"))
                setBody(body)
            }
        }
        return DriveHttpResponse(response.status.value, response.bodyAsText())
    }

    actual fun getString(key: String): String? = if (isTokenKey(key)) {
        LiveTvDriveKeychain.read(key)
    } else {
        defaults.stringForKey(storageKey(key))
    }

    actual fun putString(key: String, value: String?) {
        if (isTokenKey(key)) {
            LiveTvDriveKeychain.write(key, value)
        } else if (value == null) {
            defaults.removeObjectForKey(storageKey(key))
        } else {
            defaults.setObject(value, forKey = storageKey(key))
        }
    }

    actual fun putStringCommitted(key: String, value: String?): Boolean {
        putString(key, value)
        return defaults.synchronize()
    }

    actual fun getLong(key: String): Long = defaults.integerForKey(storageKey(key))

    actual fun putLong(key: String, value: Long) {
        defaults.setInteger(value, forKey = storageKey(key))
    }

    actual fun getBoolean(key: String, default: Boolean): Boolean {
        val storedKey = storageKey(key)
        return if (defaults.objectForKey(storedKey) == null) default else defaults.boolForKey(storedKey)
    }

    actual fun putBoolean(key: String, value: Boolean) {
        defaults.setBool(value, forKey = storageKey(key))
    }

    actual fun decodeBase64Url(text: String): String? = decodeBase64UrlText(text)

    @OptIn(ExperimentalForeignApi::class)
    actual fun sha256(text: String): String {
        val input = text.encodeToByteArray()
        val safeInput = if (input.isEmpty()) byteArrayOf(0) else input
        val digest = UByteArray(CC_SHA256_DIGEST_LENGTH.toInt())
        CC_SHA256(safeInput.refTo(0), input.size.toUInt(), digest.refTo(0))
        return digest.joinToString("") { it.toString(16).padStart(2, '0') }
    }

    private fun isTokenKey(key: String): Boolean = key.endsWith("_token")

    private fun storageKey(key: String): String = STORE_PREFIX + key
}

private fun decodeBase64UrlText(text: String): String? = runCatching {
    val compact = text.filterNot { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
    val paddingAt = compact.indexOf('=')
    val encoded = if (paddingAt < 0) compact else compact.substring(0, paddingAt)
    val padding = if (paddingAt < 0) 0 else compact.length - paddingAt
    require(padding in 0..2 && compact.drop(encoded.length).all { it == '=' })
    require(encoded.length % 4 != 1)
    val expectedPadding = when (encoded.length % 4) {
        2 -> 2
        3 -> 1
        else -> 0
    }
    require(padding == 0 || padding == expectedPadding)

    val bytes = ByteArray(encoded.length * 6 / 8)
    var buffer = 0
    var bitCount = 0
    var outputIndex = 0
    for (char in encoded) {
        val value = when (char) {
            in 'A'..'Z' -> char.code - 'A'.code
            in 'a'..'z' -> char.code - 'a'.code + 26
            in '0'..'9' -> char.code - '0'.code + 52
            '-' -> 62
            '_' -> 63
            else -> error("Invalid base64url character")
        }
        buffer = (buffer shl 6) or value
        bitCount += 6
        if (bitCount >= 8) {
            bitCount -= 8
            bytes[outputIndex++] = (buffer shr bitCount).toByte()
        }
        buffer = buffer and ((1 shl bitCount) - 1)
    }
    bytes.decodeToString()
}.getOrNull()

@OptIn(ExperimentalForeignApi::class)
private object LiveTvDriveKeychain {
    private const val SERVICE = "com.nuvio.media.livetv.drive-sync"

    fun read(key: String): String? = withQuery(key) { query ->
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
        memScoped {
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, result.ptr)
            if (status == errSecItemNotFound) return@memScoped null
            check(status == errSecSuccess) { "Unable to read protected Drive credentials (OSStatus $status)" }
            val data: CFDataRef = result.value?.reinterpret() ?: return@memScoped null
            try {
                val bytes = CFDataGetBytePtr(data) ?: return@memScoped null
                ByteArray(CFDataGetLength(data).toInt()) { bytes[it].toByte() }.decodeToString()
            } finally {
                CFRelease(data)
            }
        }
    }

    fun write(key: String, value: String?) = withQuery(key) { query ->
        if (value == null || value.isEmpty()) {
            val status = SecItemDelete(query)
            check(status == errSecSuccess || status == errSecItemNotFound) {
                "Unable to clear protected Drive credentials (OSStatus $status)"
            }
        } else {
            val bytes = value.encodeToByteArray().toUByteArray()
            val data = CFDataCreate(null, bytes.refTo(0), bytes.size.toLong())
                ?: error("Unable to encode protected Drive credentials")
            val attributes = dictionary()
            try {
                CFDictionarySetValue(attributes, kSecValueData, data)
                val update = SecItemUpdate(query, attributes)
                if (update == errSecItemNotFound) {
                    CFDictionarySetValue(query, kSecValueData, data)
                    CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                    val added = SecItemAdd(query, null)
                    check(added == errSecSuccess) { "Unable to save protected Drive credentials (OSStatus $added)" }
                } else {
                    check(update == errSecSuccess) { "Unable to update protected Drive credentials (OSStatus $update)" }
                }
            } finally {
                CFRelease(attributes)
                CFRelease(data)
            }
        }
    }

    private inline fun <T> withQuery(key: String, block: (CFMutableDictionaryRef) -> T): T {
        val service = CFStringCreateWithCString(null, SERVICE, kCFStringEncodingUTF8)
            ?: error("Unable to encode Drive credential service")
        val account = CFStringCreateWithCString(null, STORE_PREFIX + key, kCFStringEncodingUTF8)
            ?: error("Unable to encode Drive credential key")
        val query = dictionary()
        try {
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, service)
            CFDictionarySetValue(query, kSecAttrAccount, account)
            return block(query)
        } finally {
            CFRelease(query)
            CFRelease(account)
            CFRelease(service)
        }
    }

    private fun dictionary(): CFMutableDictionaryRef =
        CFDictionaryCreateMutable(
            null,
            0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        ) ?: error("Unable to create Drive credential query")
}
