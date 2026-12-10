package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.addons.fetchAddonResponseText

/** The existing Darwin request suspends with its owning coroutine; keep its client policy. */
internal actual suspend fun fetchScopedAddonCatalogText(url: String): String = fetchAddonResponseText(url, forceRefresh = false)

// The legacy addon helper materializes the whole body. Only this new title-sized path uses
// the app's cancellable, streaming common API client so iOS enforces the same byte budget.
internal actual suspend fun fetchScopedAddonArtworkText(url: String): String = OnDemandArtworkTransport.shared.get(url)
