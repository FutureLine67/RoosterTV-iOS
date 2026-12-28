package com.nuvio.app.connect

import com.nuvio.app.features.profiles.ProfileRepository

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

@Serializable
data class ConnectGuestHistoryItem(
    val profileId: Int,
    val receipt: ConnectAnonymousReceipt,
    val profileKey: String = "",
)

@Serializable
private data class ConnectGuestDeletion(
    val profileId: Int,
    val profileKey: String,
    val catalogId: String? = null,
    val videoIds: List<String> = emptyList(),
    val season: Int? = null,
    val episode: Int? = null,
    val deletedAtMs: Long,
)

@Serializable
private data class ConnectGuestArchive(
    val items: List<ConnectGuestHistoryItem> = emptyList(),
    val deletions: List<ConnectGuestDeletion> = emptyList(),
)

enum class ConnectGuestReceiptWrite { Applied, Suppressed, Failed }

/**
 * Exact local history for accountless guest viewing. One latest confirmed
 * observation per session item retains catch-up program and event identity
 * even when the guest phone has no copy of the TV's source playlist.
 */
object ConnectAnonymousLocalHistory {
    private val lock = SynchronizedObject()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision

    private fun decode(): ConnectGuestArchive? {
        val payload = ConnectInstallationStorage.loadReceiptHistoryPayload() ?: return ConnectGuestArchive()
        return runCatching {
            if (payload.trimStart().startsWith("[")) {
                ConnectGuestArchive(items = json.decodeFromString<List<ConnectGuestHistoryItem>>(payload))
            } else {
                json.decodeFromString<ConnectGuestArchive>(payload)
            }
        }.getOrNull()
    }

    private fun profileKey(profileId: Int): String = ProfileRepository.state.value.profiles
        .firstOrNull { it.profileIndex == profileId }?.id.orEmpty()

    private fun ConnectGuestDeletion.matches(receipt: ConnectAnonymousReceipt): Boolean {
        val content = receipt.content
        val identityMatches = when {
            catalogId != null -> content.catalogId == catalogId
            else -> content.videoId != null && content.videoId in videoIds
        }
        return identityMatches && (season == null || content.season == season) &&
            (episode == null || content.episode == episode) &&
            receipt.observedAtMs <= deletedAtMs
    }

    fun items(profileId: Int): List<ConnectGuestHistoryItem> = synchronized(lock) {
        val profileKey = profileKey(profileId)
        if (profileKey.isBlank()) return@synchronized emptyList()
        decode()?.items.orEmpty().filter { it.profileId == profileId && it.profileKey == profileKey }
            .sortedByDescending { it.receipt.observedAtMs }
    }

    /** Remove the guest archive when its owning local profile is deleted. */
    fun removeProfile(profileId: Int): Boolean = synchronized(lock) {
        val previous = decode() ?: return@synchronized false
        val remaining = previous.copy(
            items = previous.items.filterNot { it.profileId == profileId },
            deletions = previous.deletions.filterNot { it.profileId == profileId },
        )
        if (remaining == previous) return@synchronized true
        ConnectInstallationStorage.saveReceiptHistoryPayload(json.encodeToString(remaining)).also {
            if (it) _revision.value += 1
        }
    }

    /** Durable marker prevents an older, retried receipt from restoring removed VOD history. */
    fun suppress(
        profileId: Int,
        catalogId: String? = null,
        videoIds: Collection<String> = emptyList(),
        season: Int? = null,
        episode: Int? = null,
    ): Boolean = synchronized(lock) {
        val key = profileKey(profileId)
        if (key.isBlank()) return@synchronized false
        val normalizedCatalog = catalogId?.trim()?.takeIf { it.isNotBlank() }
        val normalizedVideos = videoIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (normalizedCatalog == null && normalizedVideos.isEmpty()) return@synchronized false
        val previous = decode() ?: return@synchronized false
        val deletion = ConnectGuestDeletion(
            profileId, key, normalizedCatalog, normalizedVideos, season, episode, connectNowMs()
        )
        val retained = previous.deletions.filterNot {
            it.profileId == profileId && it.profileKey == key &&
                it.catalogId == normalizedCatalog && it.videoIds == normalizedVideos &&
                it.season == season && it.episode == episode
        }
        val updated = previous.copy(
            items = previous.items.filterNot { it.profileId == profileId && it.profileKey == key && deletion.matches(it.receipt) },
            deletions = retained + deletion,
        )
        ConnectInstallationStorage.saveReceiptHistoryPayload(json.encodeToString(updated)).also {
            if (it) _revision.value += 1
        }
    }

    fun applyDurably(profileId: Int, receipt: ConnectAnonymousReceipt): ConnectGuestReceiptWrite = synchronized(lock) {
        if (profileId < 0 || receipt.receiptId < 1L) return@synchronized ConnectGuestReceiptWrite.Failed
        val profileKey = profileKey(profileId)
        if (profileKey.isBlank()) return@synchronized ConnectGuestReceiptWrite.Failed
        val previous = decode() ?: return@synchronized ConnectGuestReceiptWrite.Failed
        if (previous.deletions.any { it.profileId == profileId && it.profileKey == profileKey && it.matches(receipt) }) {
            return@synchronized ConnectGuestReceiptWrite.Suppressed
        }
        val keyMatches: (ConnectGuestHistoryItem) -> Boolean = {
            it.profileId == profileId && it.profileKey == profileKey &&
                it.receipt.sessionId == receipt.sessionId &&
                it.receipt.itemId == receipt.itemId &&
                it.receipt.writerGeneration == receipt.writerGeneration
        }
        val existing = previous.items.firstOrNull(keyMatches)
        if (existing != null && existing.receipt.eventSeq >= receipt.eventSeq) return@synchronized ConnectGuestReceiptWrite.Applied
        val updated = previous.copy(items = previous.items.filterNot(keyMatches) +
            ConnectGuestHistoryItem(profileId, receipt, profileKey))
        ConnectInstallationStorage.saveReceiptHistoryPayload(json.encodeToString(updated)).also {
            if (it) _revision.value += 1
        }.let { if (it) ConnectGuestReceiptWrite.Applied else ConnectGuestReceiptWrite.Failed }
    }
}
