package com.nuvio.app.connect

import kotlin.random.Random

/** Minimal persistent key/value boundary. Production iOS uses NSUserDefaults; tests use memory. */
interface ConnectKeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

class MemoryConnectKeyValueStore : ConnectKeyValueStore {
    private val values = linkedMapOf<String, String>()
    override fun get(key: String): String? = values[key]
    override fun put(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

data class ConnectInstallation(
    val installationId: String,
    val installationSecret: String,
    val controllerId: String,
) {
    /** Never print the secret through logs or error reports. */
    override fun toString(): String = "ConnectInstallation(installationId=$installationId, controllerId=$controllerId)"
}

class ConnectInstallationStore(
    private val store: ConnectKeyValueStore,
    private val random: Random = Random.Default,
) {
    private val lock = kotlinx.atomicfu.locks.SynchronizedObject()
    private var cached: ConnectInstallation? = null

    fun loadOrCreate(): ConnectInstallation = kotlinx.atomicfu.locks.synchronized(lock) {
        cached?.let { return it }
        val existingId = store.get(KEY_INSTALLATION_ID)
        val existingSecret = store.get(KEY_INSTALLATION_SECRET)
        val existingController = store.get(KEY_CONTROLLER_ID)
        val installation = if (!existingId.isNullOrBlank() && !existingSecret.isNullOrBlank() && !existingController.isNullOrBlank()) {
            ConnectInstallation(existingId, existingSecret, existingController)
        } else {
            val created = newInstallation() ?: newInstallation() ?: error("Secure random unavailable")
            store.put(KEY_INSTALLATION_ID, created.installationId)
            store.put(KEY_INSTALLATION_SECRET, created.installationSecret)
            store.put(KEY_CONTROLLER_ID, created.controllerId)
            created
        }
        cached = installation
        installation
    }

    fun reset(): ConnectInstallation = kotlinx.atomicfu.locks.synchronized(lock) {
        cached = null
        store.put(KEY_INSTALLATION_ID, null)
        store.put(KEY_INSTALLATION_SECRET, null)
        store.put(KEY_CONTROLLER_ID, null)
        loadOrCreate()
    }

    private fun newInstallation(): ConnectInstallation? {
        return try {
            val idBytes = ByteArray(16).also { random.nextBytes(it) }
            val secretBytes = ByteArray(32).also { random.nextBytes(it) }
            val controllerBytes = ByteArray(8).also { random.nextBytes(it) }
            val id = "install-" + idBytes.toHex()
            val secret = "secret-" + secretBytes.toHex()
            val controllerId = "phone-" + controllerBytes.toHex()
            if (id.length < 16 || secret.length < 32) return null
            ConnectInstallation(id, secret, controllerId)
        } catch (_: Throwable) {
            null
        }
    }

    private companion object {
        const val KEY_INSTALLATION_ID = "connect.installation.id"
        const val KEY_INSTALLATION_SECRET = "connect.installation.secret"
        const val KEY_CONTROLLER_ID = "connect.controller.id"
    }
}

internal fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val value = this[i].toInt() and 0xff
        out[i * 2] = digits[value ushr 4]
        out[i * 2 + 1] = digits[value and 0x0f]
    }
    return out.concatToString()
}

internal fun randomHex(bytes: Int, random: Random = Random.Default): String {
    val data = ByteArray(bytes)
    random.nextBytes(data)
    return data.toHex()
}

internal fun newConnectRequestId(prefix: String = "rq", random: Random = Random.Default): String =
    "$prefix-${randomHex(12, random)}"

internal fun normalizeGuestCode(raw: String): String? {
    val digits = raw.filter { it in '0'..'9' }
    return digits.takeIf { it.length == ConnectLimits.PAIR_CODE_DIGITS }
}
