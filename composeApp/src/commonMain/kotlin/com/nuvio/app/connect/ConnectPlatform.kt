package com.nuvio.app.connect

internal const val CONNECT_DEFAULT_BASE_URL = "https://api.roostertv.app"

/** Platform storage for the installation ID, secret and controller ID. */
internal expect fun platformConnectKeyValueStore(): ConnectKeyValueStore

/**
 * Connect API origin. Production uses api.roostertv.app. Staging and local tests set
 * NUVIO_CONNECT_API_BASE or the Info.plist key ConnectApiBaseUrl.
 */
internal expect fun platformConnectBaseUrl(): String
