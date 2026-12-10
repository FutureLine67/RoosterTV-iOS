package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvCodec
import com.nuvio.app.features.livetv.data.TitleMatchFixes
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.app.features.profiles.ProfilePinCrypto
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class OnDemandArtworkVisibility(val enabled: Boolean, val source: OnDemandArtworkSource,
    val pin: String, val adult: Boolean, val hidden: Set<String>, val hiddenProviders: Set<String>,
    val locked: Set<String>, val unlocked: Set<String>)

internal data class OnDemandArtworkRequest(val key: String, val profile: Int, val version: Int,
    val item: VodItem, val provider: PlaylistSource, val addons: List<ManagedAddon>, val visibility: OnDemandArtworkVisibility)

/** Artwork never becomes a new playback/catalog identity. No startup hook or metadata sweep. */
internal object OnDemandArtworkRepository {
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    private val cache by lazy { OnDemandArtworkCache(scope, OnDemandArtworkDisk, LiveTvClock::nowMs) }
    private val catalogs by lazy { OnDemandArtworkCatalogs() }
    private val categoryLock = Mutex()
    private val categories = LinkedHashMap<Triple<Int, Int, VodKind>, Map<Pair<String, String>, VodCategory>>()

    private fun visibility(s: LiveTvSettings, u: LiveUserState) = OnDemandArtworkVisibility(s.onDemandEnabled,
        OnDemandArtworkSource.of(s.onDemandArtworkSource), s.parentalPin, s.lockAdultContent, u.vodHiddenCategories,
        u.hiddenPlaylists, u.lockedGroups, ParentalControls.unlocked.value)

    fun capture(item: VodItem, profile: Int, version: Int, addons: List<ManagedAddon>): OnDemandArtworkRequest? {
        if (profile <= 0 || profile != LiveTvPreferences.activeProfile.value || profile != ProfileRepository.activeProfileId ||
            version != OnDemandRepository.version.value || addons != AddonRepository.uiState.value.addons) return null
        val v = visibility(LiveTvPreferences.currentSettings(), LiveTvPreferences.currentUserState())
        if (!v.enabled || v.source == OnDemandArtworkSource.TMDB || item.playlistId in v.hiddenProviders ||
            "${item.kind.key}:${item.playlistId}:${item.categoryId}" in v.hidden) return null
        val provider = LiveTvPreferences.currentPlaylists().firstOrNull { it.id == item.playlistId && it.enabled && it.importVod } ?: return null
        if (provider.isStalker) {
            val identity = item.stalker?.sourceIdentity?.takeIf(String::isNotBlank) ?: return null
            if (identity != runCatching { StalkerGateway.sourceIdentity(provider) }.getOrNull()) return null
        } else if (item.stalker != null) return null
        val key = OnDemandArtworkFingerprint.key(profile, version, provider, item, addons, v)
        return OnDemandArtworkRequest(key, profile, version, item, provider, addons, v)
    }

    fun current(request: OnDemandArtworkRequest): Boolean = request.profile == LiveTvPreferences.activeProfile.value &&
        request.profile == ProfileRepository.activeProfileId && request.version == OnDemandRepository.version.value &&
        request.addons == AddonRepository.uiState.value.addons &&
        request.visibility == visibility(LiveTvPreferences.currentSettings(), LiveTvPreferences.currentUserState()) &&
        LiveTvPreferences.currentPlaylists().firstOrNull { it.id == request.provider.id } == request.provider

    suspend fun resolve(request: OnDemandArtworkRequest, ownerCurrent: () -> Boolean): VodMatch? {
        fun admitted() = ownerCurrent() && current(request)
        if (!admitted()) return null
        val identity = localIdentity(request.item)
        currentCoroutineContext().ensureActive()
        if (!admitted()) return null
        // A deliberate Fix match always wins, as it did before artwork-source selection.
        if (identity.manual) return identity.match
        if (request.visibility.source == OnDemandArtworkSource.PROVIDER)
            return providerMatch(request.item, identity.match)
        val category = category(request)?.takeIf {
            !ParentalControls.isAdult(it.name) && !ParentalControls.isAdult(request.item.name) &&
                !ParentalControls.isLocked("vod:${it.uid}", it.name, LiveTvPreferences.currentSettings(), request.visibility.locked)
        } ?: return providerMatch(request.item, identity.match).takeIf { admitted() }
        if (!admitted() || category.uid in request.visibility.hidden) return null
        val match = cache.get(request.key, { current(request) }) {
            catalogs.find(request.item, identity, request.addons, LiveTvClock.nowMs()) { current(request) }
        }
        currentCoroutineContext().ensureActive()
        return (match ?: identity.match ?: providerMatch(request.item, null)).takeIf { admitted() }
    }

    private suspend fun category(request: OnDemandArtworkRequest): VodCategory? = categoryLock.withLock {
        val key = Triple(request.profile, request.version, request.item.kind)
        val found = categories[key] ?: OnDemandRepository.categories(request.item.kind)
            .associateBy { it.playlistId to it.id }.also {
                categories[key] = it
                while (categories.size > 4) categories.remove(categories.keys.first())
            }
        found[request.item.playlistId to request.item.categoryId]
    }

    private suspend fun localIdentity(item: VodItem): OnDemandArtworkIdentity = withContext(Dispatchers.Default) {
        TitleMatchFixes.get(TitleMatchFixes.vodKey(item.uid))?.let { pick ->
            return@withContext OnDemandArtworkIdentity(VodMatch(pick.poster.orEmpty(), pick.name.ifBlank { null }, pick.tmdbId,
                LiveTvClock.nowMs()), manual = true)
        }
        val providerId = item.tmdbId?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true }
        val cached = runCatching { OnDemandStore.cachedMatch(item.uid) }.getOrNull()?.takeIf { match ->
            if (providerId != null) match.tmdbId == providerId
            else !match.title.isNullOrBlank() && VodTitles.normalize(match.title) == VodTitles.normalize(item.displayTitle)
        }
        // Keep a validated numeric identity; never manufacture it from an addon metadata id.
        val valid = cached?.copy(tmdbId = cached.tmdbId?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true })
        OnDemandArtworkIdentity(valid ?: providerId?.let { VodMatch("", item.displayTitle, it, LiveTvClock.nowMs()) })
    }

    private fun providerMatch(item: VodItem, identity: VodMatch?): VodMatch? {
        val poster = OnDemandArtworkPolicy.image(item.icon).orEmpty()
        val id = identity?.tmdbId ?: item.tmdbId?.takeIf { it.toLongOrNull()?.let { number -> number > 0 } == true }
        return if (poster.isBlank() && id == null && identity?.title == null) null
        else VodMatch(poster, identity?.title, id, LiveTvClock.nowMs())
    }
}

internal object OnDemandArtworkFingerprint {
    fun key(profile: Int, version: Int, provider: PlaylistSource, item: VodItem, addons: List<ManagedAddon>,
        visibility: OnDemandArtworkVisibility): String = ProfilePinCrypto.sha256Hex(buildString {
        fun field(value: String) { append(value.length).append(':').append(value) }
        field(profile.toString()); field(version.toString())
        // These public serializations include identity; toString deliberately redacts it.
        field(LiveTvCodec.encodePlaylists(listOf(provider)))
        field(if (provider.isStalker) StalkerGateway.sourceIdentity(provider) else "")
        field(item.toString()); field(item.stalker?.encode().orEmpty())
        field(addons.toString()); field(visibility.toString())
    })
}
