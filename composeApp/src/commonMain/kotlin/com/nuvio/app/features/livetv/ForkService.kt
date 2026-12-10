package com.nuvio.app.features.livetv

import com.nuvio.app.features.updater.UpdateConfig

/**
 * Our Live TV cloud service: the `livetv-cloud` edge function on the Rooster TV backend. Its /v2/
 * door (cloud sync) is only for our own builds, which carry the app key ([UpdateConfig.APP_KEY],
 * from the LIVETV_APP_KEY secret). A build without the key keeps using the /v1/ path, which the
 * function also answers.
 */
internal object ForkService {
    const val URL = "https://roostertv-api.nolanslab.cc/functions/v1/livetv-cloud"
    const val HEADER = "X-App-Key"

    val appKey: String = UpdateConfig.APP_KEY.trim()
    val hasKey: Boolean get() = appKey.isNotEmpty()

    /** "/v1/setup" -> "/v2/setup" when this build has the key. */
    fun syncPath(v1Path: String): String =
        if (hasKey && v1Path.startsWith("/v1/")) "/v2/" + v1Path.removePrefix("/v1/") else v1Path
}
