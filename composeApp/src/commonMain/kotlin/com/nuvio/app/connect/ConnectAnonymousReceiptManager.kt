package com.nuvio.app.connect

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class ReceiptCapability(
    val grantId: String,
    val profileId: Int,
    val profileKey: String = "",
    val token: String,
    val expiresAtMs: Long,
)

/**
 * Receipt capabilities outlive the interactive guest grant. Keep one token per
 * claim, bound to the phone profile active at pairing, and never acknowledge a
 * fact unless its profile history writer reports a durable save.
 */
internal class ConnectAnonymousReceiptManager(
    private val api: ConnectApi,
    private val controllerId: String,
    private val installationSecret: String,
    private val activeProfileId: () -> Int,
    private val activeProfileKey: () -> String,
    private val anonymousContext: () -> Boolean,
    private val apply: suspend (Int, ConnectAnonymousReceipt) -> Boolean,
    private val nowMs: () -> Long = ::connectNowMs,
) {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var pendingClaims: List<ReceiptCapability> = emptyList()

    private fun load(): List<ReceiptCapability>? =
        runCatching {
            json.decodeFromString<List<ReceiptCapability>>(
                ConnectInstallationStorage.loadReceiptPayload() ?: "[]"
            )
        }.getOrNull()

    private fun save(records: List<ReceiptCapability>): Boolean =
        runCatching {
            ConnectInstallationStorage.saveReceiptPayload(json.encodeToString(records))
        }.getOrDefault(false)

    suspend fun rememberClaim(grant: GuestGrantResult, profileId: Int): Boolean = lock.withLock {
        val token = grant.receiptToken ?: return@withLock true
        if (profileId < 0 || !token.startsWith("rcpt_")) return@withLock false
        val profileKey = activeProfileKey().takeIf { it.isNotBlank() } ?: return@withLock false
        val existing = load() ?: return@withLock false
        val records = existing.filter { it.expiresAtMs > nowMs() && it.grantId != grant.grantId }
        val claim = ReceiptCapability(
            grantId = grant.grantId, profileId = profileId, profileKey = profileKey, token = token,
            expiresAtMs = grant.maxExpiresAtMs + 24 * 60 * 60_000,
        )
        pendingClaims = pendingClaims.filter { it.expiresAtMs > nowMs() && it.grantId != claim.grantId } + claim
        val pendingIds = pendingClaims.mapTo(mutableSetOf()) { it.grantId }
        save(records.filterNot { it.grantId in pendingIds } + pendingClaims).also {
            if (it) pendingClaims = emptyList()
        }
    }

    /** Retry a failed protected-storage write while this process still holds the token. */
    suspend fun retryPendingClaim(): Boolean? = lock.withLock {
        if (pendingClaims.isEmpty()) return@withLock null
        pendingClaims = pendingClaims.filter { it.expiresAtMs > nowMs() }
        if (pendingClaims.isEmpty()) return@withLock false
        val existing = load() ?: return@withLock false
        val pendingIds = pendingClaims.mapTo(mutableSetOf()) { it.grantId }
        val records = existing.filter { it.expiresAtMs > nowMs() && it.grantId !in pendingIds }
        save(records + pendingClaims).also { if (it) pendingClaims = emptyList() }
    }

    suspend fun reconcile() = lock.withLock {
        val now = nowMs()
        val stored = load() ?: return@withLock
        val records = stored.filter { it.expiresAtMs > now }
        if (records.size != stored.size && !save(records)) return@withLock
        for (capability in records) {
            if (!anonymousContext()) continue
            if (capability.profileId != activeProfileId()) continue
            if (capability.profileKey.isBlank() || capability.profileKey != activeProfileKey()) continue
            var cursor = 0L
            try {
                while (true) {
                    val page = api.anonymousReceipts(capability.token, controllerId, installationSecret, cursor)
                    if (page.receipts.isEmpty()) break
                    val applied = mutableListOf<Long>()
                    for (receipt in page.receipts) {
                        if (capability.profileId != activeProfileId()) break
                        if (capability.profileKey != activeProfileKey()) break
                        if (!apply(capability.profileId, receipt)) break
                        applied += receipt.receiptId
                    }
                    if (applied.isNotEmpty()) {
                        api.acknowledgeAnonymousReceipts(capability.token, controllerId, installationSecret, applied)
                    }
                    if (applied.size != page.receipts.size) break
                    cursor = page.nextCursor
                    if (page.receipts.size < 50) break
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Failure leaves both the token and unapplied facts for retry.
            }
        }
    }
}
