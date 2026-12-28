package com.nuvio.app.features.livetv.sync

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.model.LiveChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Replays phone favorite edits and applies profile values to the phone's matching channels. */
internal object ProfileFavoriteSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val cursors = mutableMapOf<Pair<String, String>, Long>()
    private val remoteByScope = mutableMapOf<Pair<String, String>, MutableMap<Pair<String, String>, Boolean>>()
    private val identitySignatures = mutableMapOf<Pair<String, String>, String>()
    private val registeredSourceIds = mutableSetOf<Pair<String, String>>()
    private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            LiveTvRepository.channels.first { it.isNotEmpty() }
            while (true) {
                try { sync(LiveTvRepository.channels.value) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Keep the queue; retry on the next interval. */ }
                delay(30_000L)
            }
        }
    }

    private suspend fun sync(channels: List<LiveChannel>) = mutex.withLock {
        if (channels.isEmpty()) return@withLock
        val profile = LiveTvPreferences.activeProfile.value
        val ownerScope = ProfileFavoriteQueue.activeScope(profile) ?: return@withLock
        val profileId = ownerScope.second
        val sources = LiveTvPreferences.currentPlaylists().associateBy { it.id }
        val bindings = mutableMapOf<String, String>()
        for ((localId, source) in sources) {
            if (source.isAddon || !source.importLive) continue
            val fallback = PortableFavoriteIdentity.sourceId(ownerScope.first, localId)
            val preferred = source.favoriteSourceId.takeIf { uuid.matches(it) } ?: fallback
            val accepted = if ((ownerScope.first to preferred) in registeredSourceIds) true else try { ProfileFavoriteApi.registerSource(preferred, source.name) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            if (accepted) {
                registeredSourceIds += (ownerScope.first to preferred)
                bindings[localId] = preferred
            } else if (preferred != fallback) {
                val fallbackAccepted = if ((ownerScope.first to fallback) in registeredSourceIds) true else try { ProfileFavoriteApi.registerSource(fallback, source.name) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
                if (fallbackAccepted) {
                    registeredSourceIds += (ownerScope.first to fallback)
                    bindings[localId] = fallback
                }
            }
        }
        if (bindings.isEmpty()) return@withLock
        val digests = PortableFavoriteIdentity.channelDigests(channels)
        val bound = channels.mapNotNull { channel ->
            val sourceId = bindings[channel.sourceId] ?: return@mapNotNull null
            val digest = digests[channel.key] ?: return@mapNotNull null
            channel.key to (sourceId to digest)
        }.toMap()
        if (bound.isEmpty()) return@withLock
        val cursorKey = ownerScope.first to profileId
        val signature = bound.entries.sortedBy { it.key }.joinToString("\n") { (key, identity) ->
            "$key:${identity.first}:${identity.second}"
        }
        if (identitySignatures[cursorKey] != signature) {
            cursors.remove(cursorKey)
            remoteByScope.remove(cursorKey)
            identitySignatures[cursorKey] = signature
        }

        val registered = bindings.values.toSet()
        val pending = ProfileFavoriteQueue.pending().filter { it.profileId == profileId }
        for (edit in pending) {
            if (ProfileFavoriteQueue.activeScope(profile) != ownerScope) return@withLock
            val (sourceId, digest) = bound[edit.localChannelKey] ?: continue
            if (sourceId !in registered) continue
            var current = try { ProfileFavoriteApi.readItem(profileId, sourceId, digest) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: continue
            if (current.first == edit.favorite) {
                if (!ProfileFavoriteQueue.remove(edit.operationId)) return@withLock
                continue
            }
            var saved = false
            var operationId = edit.operationId
            repeat(2) {
                if (saved || ProfileFavoriteQueue.activeScope(profile) != ownerScope) return@repeat
                val result = try { ProfileFavoriteApi.write(profileId, operationId, sourceId, digest, edit.favorite, current.second) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                when (result) {
                    is ProfileFavoriteWrite.Saved -> saved = true
                    ProfileFavoriteWrite.Conflict -> {
                        current = try { ProfileFavoriteApi.readItem(profileId, sourceId, digest) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null } ?: return@repeat
                        if (current.first == edit.favorite) saved = true
                        else operationId = ProfileFavoriteQueue.rebase(operationId) ?: return@withLock
                    }
                    else -> Unit
                }
            }
            if (saved && !ProfileFavoriteQueue.remove(operationId)) return@withLock
        }

        if (ProfileFavoriteQueue.activeScope(profile) != ownerScope) return@withLock
        val startingCursor = cursors[cursorKey] ?: 0L
        var cursor = startingCursor
        val remote = remoteByScope.getOrPut(cursorKey) { mutableMapOf() }
        var hasMore: Boolean
        do {
            val page = try { ProfileFavoriteApi.readState(profileId, cursor) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: return@withLock
            page.rows.forEach { row -> if (row.sourceId in registered) remote[row.sourceId to row.channelDigest] = row.favorite }
            if (page.hasMore && page.nextCursor <= cursor) return@withLock
            cursor = page.nextCursor
            hasMore = page.hasMore
        } while (hasMore)
        if (ProfileFavoriteQueue.activeScope(profile) != ownerScope) return@withLock
        if (startingCursor == 0L) {
            val localFavorites = LiveTvPreferences.currentUserState().favorites.toSet()
            val pendingKeys = ProfileFavoriteQueue.pending().filter { it.profileId == profileId }.mapTo(HashSet()) { it.localChannelKey }
            for (key in localFavorites) {
                val identity = bound[key] ?: continue
                if (identity.first !in registered || identity in remote || key in pendingKeys) continue
                if (!ProfileFavoriteQueue.record(ownerScope, key, true)) return@withLock
            }
        }
        if (ProfileFavoriteQueue.activeScope(profile) != ownerScope) return@withLock
        val stillPending = ProfileFavoriteQueue.pending().filter { it.profileId == profileId }.mapTo(HashSet()) { it.localChannelKey }
        val changes = bound.mapNotNull { (key, identity) ->
            if (key in stillPending || identity.first !in registered) null else remote[identity]?.let { key to it }
        }.toMap()
        LiveTvPreferences.applySyncedFavorites(profile, changes)
        if (ProfileFavoriteQueue.activeScope(profile) != ownerScope) return@withLock
        if (!ProfileFavoriteQueue.markReconciled(ownerScope)) return@withLock
        cursors[cursorKey] = cursor
    }
}
