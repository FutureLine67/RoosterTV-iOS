package com.nuvio.app.features.watchprogress

internal expect object WatchProgressStorage {
    fun loadPayload(profileId: Int): String?
    fun savePayload(profileId: Int, payload: String)
    /** Synchronous write used before acknowledging a Connect history receipt. */
    fun savePayloadDurable(profileId: Int, payload: String): Boolean
}
