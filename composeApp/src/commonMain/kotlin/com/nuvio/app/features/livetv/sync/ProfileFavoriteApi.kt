package com.nuvio.app.features.livetv.sync

import com.nuvio.app.features.livetv.data.optBoolean
import com.nuvio.app.features.livetv.data.optJSONArray
import com.nuvio.app.features.livetv.data.optLong
import com.nuvio.app.features.livetv.data.optString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class ProfileFavoriteRow(
    val sourceId: String,
    val channelDigest: String,
    val favorite: Boolean,
    val revision: Long,
)

internal data class ProfileFavoritePage(
    val rows: List<ProfileFavoriteRow>,
    val nextCursor: Long,
    val hasMore: Boolean,
)

internal sealed interface ProfileFavoriteWrite {
    data class Saved(val revision: Long) : ProfileFavoriteWrite
    data object Conflict : ProfileFavoriteWrite
    data class Failed(val status: Int) : ProfileFavoriteWrite
}

/** Client transport for the separate, profile-owned Live TV favorite operation service. */
internal object ProfileFavoriteApi {
    suspend fun registerSource(sourceId: String, displayName: String): Boolean {
        val body = buildJsonObject {
            put("sourceId", sourceId)
            put("displayName", displayName.take(120))
        }
        return LiveTvCloudSync.favoriteRequest("POST", "/v1/favorite-sources", body).first == 200
    }

    suspend fun readState(profileId: String, since: Long = 0): ProfileFavoritePage? {
        val (status, json) = LiveTvCloudSync.favoriteRequest(
            "GET", "/v1/favorite-state?profileId=$profileId&since=$since"
        )
        return if (status == 200 && json != null) page(json) else null
    }

    suspend fun readOperations(profileId: String, since: Long = 0): ProfileFavoritePage? {
        val (status, json) = LiveTvCloudSync.favoriteRequest(
            "GET", "/v1/favorite-operations?profileId=$profileId&since=$since"
        )
        return if (status == 200 && json != null) page(json) else null
    }

    suspend fun readItem(profileId: String, sourceId: String, channelDigest: String): Pair<Boolean, Long>? {
        val (status, json) = LiveTvCloudSync.favoriteRequest("GET",
            "/v1/favorite-state/item?profileId=$profileId&sourceId=$sourceId&channelDigest=$channelDigest")
        if (status != 200 || json == null || !json.containsKey("revision") || !json.containsKey("favorite")) return null
        return json.optBoolean("favorite") to json.optLong("revision")
    }

    suspend fun write(
        profileId: String,
        operationId: String,
        sourceId: String,
        channelDigest: String,
        favorite: Boolean,
        expectedRevision: Long,
    ): ProfileFavoriteWrite {
        val body = buildJsonObject {
            put("profileId", profileId)
            put("operationId", operationId)
            put("sourceId", sourceId)
            put("channelDigest", channelDigest)
            put("favorite", favorite)
            put("expectedRevision", expectedRevision)
        }
        val (status, json) = LiveTvCloudSync.favoriteRequest("POST", "/v1/favorite-operations", body)
        return when (status) {
            200 -> ProfileFavoriteWrite.Saved(json?.optLong("revision") ?: return ProfileFavoriteWrite.Failed(status))
            409 -> ProfileFavoriteWrite.Conflict
            else -> ProfileFavoriteWrite.Failed(status)
        }
    }

    private fun page(json: JsonObject): ProfileFavoritePage {
        val rows = json.optJSONArray("items").orEmpty().mapNotNull { value ->
            val item = value as? JsonObject ?: return@mapNotNull null
            val sourceId = item.optString("source_id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val digest = item.optString("channel_digest").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val revision = item.optLong("revision").takeIf { it > 0 } ?: return@mapNotNull null
            ProfileFavoriteRow(sourceId, digest, item.optBoolean("favorite"), revision)
        }
        return ProfileFavoritePage(rows, json.optLong("nextCursor"), json.optBoolean("hasMore"))
    }
}

