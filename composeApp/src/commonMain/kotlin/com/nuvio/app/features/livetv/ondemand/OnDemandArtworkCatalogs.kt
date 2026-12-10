package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.catalog.buildCatalogUrl
import com.nuvio.app.features.home.HomeCatalogParser
import com.nuvio.app.features.home.MetaPreview
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** All visible titles share two requests. Catalog responses are streamed/capped by the
 * platform adapter; only small parsed candidates survive the request. */
internal object OnDemandArtworkNetwork { val permits = Semaphore(2) }

internal class OnDemandArtworkCatalogs(
    private val fetch: suspend (String) -> String = ::fetchScopedAddonArtworkText,
    private val network: Semaphore = OnDemandArtworkNetwork.permits,
) {
    suspend fun find(item: VodItem, identity: OnDemandArtworkIdentity, addons: List<ManagedAddon>,
        now: Long, current: () -> Boolean): OnDemandArtworkLookup {
        val types = if (item.kind == VodKind.MOVIE) setOf("movie") else setOf("series", "tv")
        val targets = addons.asSequence().filter { it.isActive && it.manifest?.behaviorHints?.adult != true }
            .flatMap { addon ->
                val manifest = addon.manifest ?: return@flatMap emptySequence()
                manifest.catalogs.asSequence().filter { catalog ->
                catalog.type in types && catalog.extra.any { it.name == "search" } &&
                    catalog.extra.none { it.isRequired && it.name != "search" }
            }.map { catalog -> buildCatalogUrl(manifest.transportUrl, catalog.type, catalog.id,
                genre = null, search = item.displayTitle, skip = null) } }.distinct().take(MAX_CATALOGS + 1).toList()
        if (targets.isEmpty()) return OnDemandArtworkLookup(null, true)
        val selected = targets.take(MAX_CATALOGS)
        val results = arrayOfNulls<List<MetaPreview>>(selected.size)
        withTimeoutOrNull(TITLE_TIMEOUT_MS) {
            coroutineScope {
                selected.mapIndexed { index, url -> async {
                    results[index] = network.withPermit {
                        currentCoroutineContext().ensureActive()
                        if (!current()) throw CancellationException("Artwork source changed")
                        try {
                            val raw = fetch(url)
                            currentCoroutineContext().ensureActive()
                            if (!current()) throw CancellationException("Artwork source changed")
                            check(raw.length <= ON_DEMAND_ARTWORK_RESPONSE_BYTES)
                            HomeCatalogParser.parseCatalogResponse(raw, maxItems = MAX_CANDIDATES).items
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                } }.awaitAll()
            }
        }
        currentCoroutineContext().ensureActive()
        if (!current()) throw CancellationException("Artwork source changed")
        val chosen = OnDemandArtworkPolicy.choose(item, identity, results.filterNotNull().flatten())
        return OnDemandArtworkLookup(chosen?.let { OnDemandArtworkPolicy.overlay(item, identity, it, now) },
            targets.size <= MAX_CATALOGS && results.all { it != null })
    }

    companion object {
        const val TITLE_TIMEOUT_MS = 8_000L
        const val MAX_CATALOGS = 12
        const val MAX_CANDIDATES = 32
    }
}
