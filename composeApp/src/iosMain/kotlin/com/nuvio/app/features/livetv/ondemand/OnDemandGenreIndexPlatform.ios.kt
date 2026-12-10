package com.nuvio.app.features.livetv.ondemand

/** Existing iOS Live TV catalog is a nondurable stand-in. Keep provider/curated genres;
 * do not download a bulk index that it cannot publish durably or join in SQL. */
internal actual object OnDemandGenreIndexPlatform {
    actual val available: Boolean = false
    actual suspend fun ensure(scope: OnDemandTidyScope, current: () -> Boolean): Boolean = false
}
