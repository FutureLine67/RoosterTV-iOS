package com.nuvio.app.connect

// The shipping product of this repository is iOS. The Android target uses an in-memory store
// for tests and local builds; it is not the AndroidMobile release app.
internal actual fun platformConnectKeyValueStore(): ConnectKeyValueStore = MemoryConnectKeyValueStore()

internal actual fun platformConnectBaseUrl(): String = CONNECT_DEFAULT_BASE_URL
