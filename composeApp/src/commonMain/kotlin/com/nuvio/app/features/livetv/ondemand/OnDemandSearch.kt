package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.catalog.buildCatalogUrl
import com.nuvio.app.features.home.HomeCatalogParser
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal data class OnDemandCatalogRow(val key: String, val title: String, val items: List<MetaPreview>)
internal data class OnDemandCatalogResults(val rows: List<OnDemandCatalogRow> = emptyList(), val loading: Boolean = false)

/** Screen-owned requests: leaving/searching elsewhere never changes the app-wide Search repository. */
internal fun onDemandCatalogSearch(query: String, kind: VodKind?, addons: List<ManagedAddon>, profileId: Int, excludeAdult: Boolean): Flow<OnDemandCatalogResults> = channelFlow {
    val text = query.trim()
    if (text.length < 2) return@channelFlow
    fun current() = profileId == ProfileRepository.activeProfileId && profileId == LiveTvPreferences.activeProfile.value
    if (!current()) { send(OnDemandCatalogResults()); return@channelFlow }
    val types = when (kind) {
        VodKind.MOVIE -> setOf("movie")
        VodKind.SERIES -> setOf("series", "tv")
        null -> setOf("movie", "series", "tv")
    }
    val hideUnreleased = HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent
    val today = CurrentDateProvider.todayIsoDate()
    fun visible(items: List<MetaPreview>) = (if (hideUnreleased) items.filterReleasedItems(today) else items)
        .distinctBy { "${it.type}:${it.id}" }.take(24)
    val loaders = ArrayList<suspend () -> OnDemandCatalogRow?>()
    for (addon in addons) {
        val manifest = addon.manifest ?: continue
        if (!addon.enabled || (excludeAdult && manifest.behaviorHints.adult)) continue
        for (catalog in manifest.catalogs) {
            if (catalog.type !in types) continue
            if (catalog.extra.none { it.name == "search" } || catalog.extra.any { it.isRequired && it.name != "search" }) continue
            loaders += {
                val url = buildCatalogUrl(manifest.transportUrl, catalog.type, catalog.id, genre = null, search = text, skip = null)
                // The normal addon response cache is reused, but this request belongs to the screen's coroutine.
                val raw = fetchScopedAddonCatalogText(url)
                val items = visible(HomeCatalogParser.parseCatalogResponse(raw, maxItems = 24).items)
                items.takeIf { it.isNotEmpty() }?.let { OnDemandCatalogRow("${addon.manifestUrl}:${catalog.type}:${catalog.id}", addon.displayTitle + " · " + catalog.name, it) }
            }
        }
    }
    for (server in ServerCatalog.searchTargets().filter { it.kind.contentType in types }) {
        loaders += {
            val section = ServerCatalog.searchSection(server, text)
            visible(section.items).takeIf { it.isNotEmpty() }?.let { OnDemandCatalogRow(section.key, section.title, it) }
        }
    }
    val rows = arrayOfNulls<OnDemandCatalogRow>(loaders.size)
    val lock = Mutex()
    val semaphore = Semaphore(3)
    send(OnDemandCatalogResults(loading = loaders.isNotEmpty()))
    withTimeoutOrNull(10_000L) {
        coroutineScope {
            loaders.mapIndexed { index, load ->
                async {
                    val row = semaphore.withPermit {
                        if (!current()) throw CancellationException("Profile changed")
                        try { withTimeoutOrNull(8_000L) { load() } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                    lock.withLock {
                        if (!current()) throw CancellationException("Profile changed")
                        rows[index] = row
                        trySend(OnDemandCatalogResults(rows.filterNotNull(), loading = true))
                    }
                }
            }.awaitAll()
        }
    }
    if (current()) send(OnDemandCatalogResults(rows.filterNotNull(), loading = false))
}.flowOn(Dispatchers.Default)
