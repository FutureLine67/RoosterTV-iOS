package com.nuvio.app.features.livetv.record

import kotlinx.coroutines.flow.Flow

internal actual object NetworkLibraryPlatform {
    actual val available: Boolean = true

    actual suspend fun list(config: NetworkFolderConfig): Map<String, String> = IosNetworkLibrary.list(config)

    actual fun playUrl(config: NetworkFolderConfig, id: String): String = IosNetworkLibrary.playUrl(config, id)

    actual suspend fun delete(config: NetworkFolderConfig, id: String) = IosNetworkLibrary.delete(config, id)

    actual suspend fun rename(config: NetworkFolderConfig, rec: LiveTvRecording, title: String, isCurrent: () -> Boolean): String =
        IosNetworkLibrary.rename(config, rec, title, isCurrent)

    actual fun configChanged(config: NetworkFolderConfig?) = IosNetworkLibrary.configChanged(config)

    actual fun describe(e: Throwable, config: NetworkFolderConfig): String = IosNetworkLibrary.describe(e, config)

    actual suspend fun test(config: NetworkFolderConfig, onVpnWait: () -> Unit): String? =
        IosNetworkLibrary.test(config, onVpnWait)

    actual fun search(): Flow<NetworkSearchState> = IosNetworkLibrary.search()

    actual suspend fun letPastVpn(host: String, onVpnWait: () -> Unit) = Unit

    actual suspend fun shares(host: String, username: String, password: String): List<SmbShare> =
        IosNetworkLibrary.shares(host, username, password)

    actual suspend fun folders(config: NetworkFolderConfig): List<String> = IosNetworkLibrary.folders(config)

    actual suspend fun makeFolder(config: NetworkFolderConfig, name: String) = IosNetworkLibrary.makeFolder(config, name)

    actual suspend fun publish(
        config: NetworkFolderConfig,
        rec: LiveTvRecording,
        localPath: String,
        onProgress: (Float) -> Unit,
    ): String = throw UnsupportedOperationException("Recording uploads aren't available on iOS")
}
