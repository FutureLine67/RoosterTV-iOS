package com.nuvio.app.connect

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFBridgingRelease
import platform.CoreFoundation.CFBridgingRetain
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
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

/**
 * iOS installation proof storage. Secrets live in the Keychain (accessible after first unlock,
 * this device only). If Keychain access is unavailable or fails, secrets stay in process memory
 * instead of being written to NSUserDefaults; non-secret identifiers fall back to NSUserDefaults.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformConnectKeyValueStore(): ConnectKeyValueStore = IosKeychainConnectStore()

internal actual fun platformConnectBaseUrl(): String {
    val environment = NSProcessInfo.processInfo.environment["NUVIO_CONNECT_API_BASE"] as? String
    val plist = NSBundle.mainBundle.objectForInfoDictionaryKey("ConnectApiBaseUrl") as? String
    for (candidate in listOf(environment, plist)) {
        val clean = candidate?.trim()?.trimEnd('/') ?: continue
        if (clean.isNotEmpty()) return clean
    }
    return CONNECT_DEFAULT_BASE_URL
}

@OptIn(ExperimentalForeignApi::class)
private class IosKeychainConnectStore : ConnectKeyValueStore {
    private val serviceRef: CFStringRef? = "app.roostertv.connect.installation".toCFString()
    private val legacyDefaults: NSUserDefaults get() = NSUserDefaults.standardUserDefaults
    private val memoryFallback = linkedMapOf<String, String>()

    override fun get(key: String): String? {
        val value = keychainGet(key)
        if (value != null) return value
        val legacy = legacyDefaults.stringForKey(key)
        if (legacy != null) {
            if (isSecretKey(key)) {
                if (keychainPut(key, legacy)) legacyDefaults.removeObjectForKey(key)
            }
            return legacy
        }
        return if (isSecretKey(key)) memoryFallback[key] else legacyDefaults.stringForKey(key)
    }

    override fun put(key: String, value: String?) {
        if (value == null) {
            keychainDelete(key)
            legacyDefaults.removeObjectForKey(key)
            memoryFallback.remove(key)
            return
        }
        if (keychainPut(key, value)) {
            legacyDefaults.removeObjectForKey(key)
            memoryFallback.remove(key)
            return
        }
        if (isSecretKey(key)) {
            memoryFallback[key] = value
        } else {
            legacyDefaults.setObject(value, forKey = key)
        }
    }

    private fun isSecretKey(key: String): Boolean = key.contains("secret", ignoreCase = true)

    private fun keychainBaseQuery(key: String): CFMutableDictionaryRef? {
        val service = serviceRef ?: return null
        val account = key.toCFString() ?: return null
        val query = CFDictionaryCreateMutable(
            null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr,
        )
        if (query == null) {
            CFRelease(account)
            return null
        }
        CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
        CFDictionarySetValue(query, kSecAttrService, service)
        CFDictionarySetValue(query, kSecAttrAccount, account)
        CFRelease(account)
        return query
    }

    private fun keychainGet(key: String): String? {
        val query = keychainBaseQuery(key) ?: return null
        try {
            CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
            var decoded: String? = null
            memScoped {
                val result = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, result.ptr)
                if (status == errSecSuccess) {
                    val data = CFBridgingRelease(result.value) as? NSData
                    if (data != null) {
                        decoded = NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString()
                    }
                }
            }
            return decoded
        } catch (_: Throwable) {
            return null
        } finally {
            CFRelease(query)
        }
    }

    private fun keychainDelete(key: String) {
        val query = keychainBaseQuery(key) ?: return
        try {
            SecItemDelete(query)
        } catch (_: Throwable) {
            // Fall through to the safe fallback path.
        } finally {
            CFRelease(query)
        }
    }

    private fun keychainPut(key: String, value: String): Boolean {
        val base = keychainBaseQuery(key) ?: return false
        val dataRef = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding)?.let { CFBridgingRetain(it) }
        if (dataRef == null) {
            CFRelease(base)
            return false
        }
        val add = CFDictionaryCreateMutable(
            null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr,
        )
        if (add == null) {
            CFRelease(base)
            CFRelease(dataRef)
            return false
        }
        var ok = false
        try {
            CFDictionarySetValue(add, kSecClass, kSecClassGenericPassword)
            serviceRef?.let { CFDictionarySetValue(add, kSecAttrService, it) }
            key.toCFString()?.let { account ->
                CFDictionarySetValue(add, kSecAttrAccount, account)
                CFRelease(account)
            }
            CFDictionarySetValue(add, kSecValueData, dataRef)
            CFDictionarySetValue(add, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            // Delete first so an existing item is replaced atomically for this device.
            SecItemDelete(base)
            val status = SecItemAdd(add, null)
            ok = status == errSecSuccess
        } catch (_: Throwable) {
            ok = false
        } finally {
            CFRelease(add)
            CFRelease(dataRef)
            CFRelease(base)
        }
        if (!ok) keychainDelete(key)
        return ok
    }

    private fun String.toCFString(): CFStringRef? =
        CFBridgingRetain(this as NSString) as? CFStringRef
}
