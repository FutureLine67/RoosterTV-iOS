package com.nuvio.app.features.livetv.sync

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.livetv.data.parseArray
import com.nuvio.app.features.livetv.data.optString
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.auth.auth
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal data class PendingFavoriteEdit(
    val operationId: String,
    val profileId: String,
    val localChannelKey: String,
    val favorite: Boolean,
)

/**
 * Durable final intents from direct favorite controls. Store them by account and profile before
 * network replay; later edits to one channel replace its earlier unsent intent.
 */
internal object ProfileFavoriteQueue {
    private const val PREFIX = "profile_favorite_pending_"
    private const val RECONCILED = "profile_favorite_reconciled_"
    private const val LIMIT = 5000
    private val lock = SynchronizedObject()

    private fun currentAccount(): String? {
        val state = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        if (state.isAnonymous) return null
        val owner = SupabaseProvider.client.auth.currentSessionOrNull()?.user?.id ?: return null
        return owner.takeIf { it == state.userId }
    }

    fun activeScope(localProfile: Int): Pair<String, String>? {
        val owner = currentAccount() ?: return null
        if (ProfileRepository.activeProfileId != localProfile) return null
        val profile = ProfileRepository.state.value.activeProfile?.id?.takeIf { it.isNotBlank() } ?: return null
        return owner to profile
    }

    fun isReconciled(profileId: String): Boolean = synchronized(lock) {
        val owner = currentAccount() ?: return@synchronized false
        if (profileId.isBlank()) return@synchronized false
        LiveTvDriveHttp.getString(RECONCILED + owner + "_" + profileId) == "1"
    }

    fun markReconciled(scope: Pair<String, String>): Boolean = synchronized(lock) {
        val (owner, profileId) = scope
        if (currentAccount() != owner || profileId.isBlank()) return@synchronized false
        LiveTvDriveHttp.putStringCommitted(RECONCILED + owner + "_" + profileId, "1")
    }

    @OptIn(ExperimentalUuidApi::class)
    fun record(scope: Pair<String, String>, localKey: String, favorite: Boolean): Boolean = synchronized(lock) {
        val (owner, profileId) = scope
        if (currentAccount() != owner) return@synchronized false
        if (profileId.isBlank() || localKey.isBlank()) return@synchronized false
        val key = PREFIX + owner
        val existing = (read(key) ?: return@synchronized false).filterNot {
            it.profileId == profileId && it.localChannelKey == localKey
        }
        if (existing.size >= LIMIT) return@synchronized false
        write(key, existing + PendingFavoriteEdit(Uuid.random().toString(), profileId, localKey, favorite))
    }

    fun pending(): List<PendingFavoriteEdit> = synchronized(lock) {
        val owner = currentAccount() ?: return@synchronized emptyList()
        read(PREFIX + owner).orEmpty()
    }

    fun pendingReadable(): Boolean = synchronized(lock) {
        val owner = currentAccount() ?: return@synchronized true
        read(PREFIX + owner) != null
    }

    fun remove(operationId: String): Boolean = synchronized(lock) {
        val owner = currentAccount() ?: return@synchronized false
        val key = PREFIX + owner
        val existing = read(key) ?: return@synchronized false
        write(key, existing.filterNot { it.operationId == operationId })
    }

    fun clearProfile(profileId: String): Boolean = synchronized(lock) {
        if (profileId.isBlank()) return@synchronized true
        val owner = currentAccount() ?: return@synchronized true
        val key = PREFIX + owner
        val existing = read(key) ?: return@synchronized false
        if (!write(key, existing.filterNot { it.profileId == profileId })) return@synchronized false
        LiveTvDriveHttp.putStringCommitted(RECONCILED + owner + "_" + profileId, "")
    }

    @OptIn(ExperimentalUuidApi::class)
    fun rebase(operationId: String): String? = synchronized(lock) {
        val owner = currentAccount() ?: return@synchronized null
        val key = PREFIX + owner
        val existing = read(key) ?: return@synchronized null
        val index = existing.indexOfFirst { it.operationId == operationId }
        if (index < 0) return@synchronized null
        val nextId = Uuid.random().toString()
        val next = existing.toMutableList()
        next[index] = next[index].copy(operationId = nextId)
        if (write(key, next)) nextId else null
    }

    private fun read(key: String): List<PendingFavoriteEdit>? = runCatching {
        val raw = LiveTvDriveHttp.getString(key) ?: return@runCatching emptyList()
        parseArray(raw).map { value ->
            val row = value as? JsonObject ?: error("invalid favorite edit")
            val id = row.optString("operationId").takeIf { it.isNotBlank() } ?: error("missing operation id")
            val profile = row.optString("profileId").takeIf { it.isNotBlank() } ?: error("missing profile id")
            val channel = row.optString("localChannelKey").takeIf { it.isNotBlank() } ?: error("missing channel key")
            val desired = (row["favorite"] as? JsonPrimitive)?.booleanOrNull ?: error("missing favorite value")
            PendingFavoriteEdit(id, profile, channel, desired)
        }
    }.getOrNull()

    private fun write(key: String, pending: List<PendingFavoriteEdit>): Boolean =
        LiveTvDriveHttp.putStringCommitted(key, buildJsonArray {
            pending.forEach { edit ->
                add(buildJsonObject {
                    put("operationId", edit.operationId)
                    put("profileId", edit.profileId)
                    put("localChannelKey", edit.localChannelKey)
                    put("favorite", edit.favorite)
                })
            }
        }.toString())
}

