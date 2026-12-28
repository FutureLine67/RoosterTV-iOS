package com.nuvio.app.features.livetv.sync

import com.nuvio.app.features.livetv.data.LiveTvCodec
import com.nuvio.app.features.livetv.data.LiveTvKeys
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.exportForSync
import com.nuvio.app.features.livetv.data.optString
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Account and Drive setup snapshots cannot supersede profile favorite operations. */
internal object ProfileFavoriteSetupProtection {
    fun apply(incoming: JsonObject): JsonObject {
        val local = LiveTvPreferences.exportForSync()
        val result = incoming.toMutableMap()
        val readable = ProfileFavoriteQueue.pendingReadable()
        val pending = ProfileFavoriteQueue.pending()
        ProfileRepository.state.value.profiles.forEach { profile ->
            val profileId = profile.id.takeIf { it.isNotBlank() } ?: return@forEach
            val key = if (profile.profileIndex <= 1) LiveTvKeys.favorites
                else "${LiveTvKeys.favorites}_p${profile.profileIndex}"
            if (!readable || ProfileFavoriteQueue.isReconciled(profileId)) {
                val saved = local[key]
                if (saved == null) result.remove(key) else result[key] = saved
                return@forEach
            }
            val edits = pending.filter { it.profileId == profileId }
            if (edits.isEmpty()) return@forEach
            val current = (result[key] as? JsonObject)?.optString("v")
            val merged = LiveTvCodec.decodeStringList(current).toMutableList()
            edits.forEach { edit ->
                if (edit.favorite && edit.localChannelKey !in merged) merged.add(edit.localChannelKey)
                if (!edit.favorite) merged.remove(edit.localChannelKey)
            }
            result[key] = buildJsonObject {
                put("t", "str")
                put("v", LiveTvCodec.encodeStringList(merged))
            }
        }
        return JsonObject(result)
    }
}
