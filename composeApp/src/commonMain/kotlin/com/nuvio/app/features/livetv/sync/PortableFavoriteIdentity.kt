package com.nuvio.app.features.livetv.sync

import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.profiles.ProfilePinCrypto

/**
 * Maps local channel keys to a wire-safe identity within one already-bound account source.
 * A duplicated guide ID or name is deliberately omitted: a favorite must never jump to a
 * different channel just because a playlist has two similar entries.
 */
internal object PortableFavoriteIdentity {
    fun sourceId(accountId: String, localSourceId: String): String {
        val hash = ProfilePinCrypto.sha256Hex("roostertv-source-v1\n$accountId\n$localSourceId")
        return "${hash.substring(0, 8)}-${hash.substring(8, 12)}-5${hash.substring(13, 16)}-8${hash.substring(17, 20)}-${hash.substring(20, 32)}"
    }

    private fun normalized(value: String?): String =
        value.orEmpty().trim().lowercase().replace(Regex("\\s+"), " ")

    fun channelDigests(channels: List<LiveChannel>): Map<String, String> {
        val candidates = channels.mapNotNull { channel ->
            val guide = normalized(channel.tvgId)
            val name = normalized(channel.name)
            val identity = when {
                guide.isNotEmpty() -> "guide:$guide"
                name.isNotEmpty() -> "name:$name"
                else -> return@mapNotNull null
            }
            channel to identity
        }
        val counts = candidates.groupingBy { (channel, identity) -> channel.sourceId to identity }.eachCount()
        return candidates.mapNotNull { (channel, identity) ->
            if (counts[channel.sourceId to identity] != 1) return@mapNotNull null
            channel.key to ProfilePinCrypto.sha256Hex("roostertv-channel-v1\n$identity")
        }.toMap()
    }
}

