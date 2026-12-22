package com.nuvio.app.connect

/** Platform storage for the installation ID, secret and controller ID. */
internal expect fun platformConnectKeyValueStore(): ConnectKeyValueStore
