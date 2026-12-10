package com.nuvio.app.features.livetv.ondemand

/** A screen-owned addon catalog request. The normal addon client/cache policy is retained;
 * cancellation closes this request, including a body read already in progress. */
internal expect suspend fun fetchScopedAddonCatalogText(url: String): String

/** Visible title artwork uses the same owned transport with a smaller response budget. */
internal expect suspend fun fetchScopedAddonArtworkText(url: String): String

internal const val ON_DEMAND_ARTWORK_RESPONSE_BYTES = 256 * 1024
