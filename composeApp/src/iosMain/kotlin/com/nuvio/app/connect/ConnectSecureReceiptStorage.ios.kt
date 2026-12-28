package com.nuvio.app.connect

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreFoundation.*
import platform.Security.*

/** This-device-only Keychain item for the anonymous receipt capability. */
@OptIn(ExperimentalForeignApi::class)
internal object ConnectSecureReceiptStorage {
    private const val SERVICE = "com.roostertv.connect.receipts"
    private const val ACCOUNT = "receipt_capabilities"

    fun read(): String? = query { item ->
        CFDictionarySetValue(item, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(item, kSecMatchLimit, kSecMatchLimitOne)
        memScoped {
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(item, result.ptr)
            if (status == errSecItemNotFound) return@memScoped null
            check(status == errSecSuccess) { "Unable to read Connect receipt capability (OSStatus $status)" }
            val data: CFDataRef = result.value?.reinterpret() ?: return@memScoped null
            try {
                val bytes = CFDataGetBytePtr(data) ?: return@memScoped null
                ByteArray(CFDataGetLength(data).toInt()) { bytes[it].toByte() }.decodeToString()
            } finally {
                CFRelease(data)
            }
        }
    }

    fun write(payload: String): Boolean = query { item ->
        val bytes = payload.encodeToByteArray().toUByteArray()
        require(bytes.isNotEmpty())
        val data = CFDataCreate(null, bytes.refTo(0), bytes.size.toLong())
            ?: error("Unable to encode Connect receipt capability")
        val attributes = dictionary()
        try {
            CFDictionarySetValue(attributes, kSecValueData, data)
            val updated = SecItemUpdate(item, attributes)
            if (updated == errSecItemNotFound) {
                CFDictionarySetValue(item, kSecValueData, data)
                CFDictionarySetValue(item, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                check(SecItemAdd(item, null) == errSecSuccess) { "Unable to save Connect receipt capability" }
            } else {
                check(updated == errSecSuccess) { "Unable to update Connect receipt capability" }
            }
            true
        } finally {
            CFRelease(attributes)
            CFRelease(data)
        }
    }

    private fun dictionary(): CFMutableDictionaryRef =
        CFDictionaryCreateMutable(null, 0L, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            ?: error("Unable to create Connect Keychain query")

    private inline fun <T> query(block: (CFMutableDictionaryRef) -> T): T {
        val service = CFStringCreateWithCString(null, SERVICE, kCFStringEncodingUTF8)
            ?: error("Unable to encode Connect Keychain service")
        val account = CFStringCreateWithCString(null, ACCOUNT, kCFStringEncodingUTF8)
            ?: error("Unable to encode Connect Keychain account")
        val item = dictionary()
        try {
            CFDictionarySetValue(item, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(item, kSecAttrService, service)
            CFDictionarySetValue(item, kSecAttrAccount, account)
            return block(item)
        } finally {
            CFRelease(item)
            CFRelease(account)
            CFRelease(service)
        }
    }
}
