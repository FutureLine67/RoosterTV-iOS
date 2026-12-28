package com.nuvio.app.connect

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** App-private ciphertext; the AES key cannot be exported from Android Keystore. */
internal object ConnectSecureReceiptStorage {
    private const val ALIAS = "com.roostertv.connect.receipts.v1"
    private const val KEY = "receipt_capabilities"
    private val lock = Any()
    private var context: Context? = null

    fun initialize(appContext: Context) { context = appContext.applicationContext }

    fun read(): String? = synchronized(lock) {
        val prefs = context?.getSharedPreferences("roostertv_connect_secure", Context.MODE_PRIVATE)
            ?: error("Connect secure storage is not initialized")
        val stored = prefs.getString(KEY, null) ?: return@synchronized null
        val parts = stored.split('.', limit = 2)
        require(parts.size == 2) { "Invalid Connect receipt ciphertext" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, decode(parts[0])))
        cipher.updateAAD("$ALIAS:$KEY".toByteArray(Charsets.UTF_8))
        cipher.doFinal(decode(parts[1])).toString(Charsets.UTF_8)
    }

    fun write(payload: String): Boolean = synchronized(lock) {
        val prefs = context?.getSharedPreferences("roostertv_connect_secure", Context.MODE_PRIVATE)
            ?: error("Connect secure storage is not initialized")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD("$ALIAS:$KEY".toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(KEY, "${encode(cipher.iv)}.${encode(encrypted)}").commit()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(value: String) = Base64.decode(value, Base64.NO_WRAP)
}
