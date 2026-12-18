package com.nuvio.app.core.ui

import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.maxBitmapSize
import coil3.size.Size
import com.nuvio.app.core.concurrent.PlaybackMemory
import com.nuvio.app.core.concurrent.backgroundRefreshPause
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.home.components.trimGifCache
import com.nuvio.app.isLowMemoryIosDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import org.jetbrains.skia.Graphics

internal actual fun ImageLoader.Builder.configurePlatformImageLoader(
    components: ComponentRegistry.Builder,
): ImageLoader.Builder {
    // Coil 3.6.3 on iOS passes request extras to the decoder without loader defaults.
    components.add(Interceptor { chain ->
        val request = chain.request.newBuilder()
            .maxBitmapSize(if (PlaybackMemory.compact) Size(1280, 1280) else Size(2560, 2560))
            .build()
        chain.withRequest(request).proceed()
    })
    components.add(SampledArtworkDecoder)
    val workers = if (isLowMemoryIosDevice) 1 else 2
    return decoderCoroutineContext(Dispatchers.IO.limitedParallelism(workers))
        .components(components.build())
        .memoryCache { artworkCache }
}

// Shared across native tabs.
private val artworkCache by lazy {
    MemoryCache.Builder()
        .maxSizeBytes(64L * 1024 * 1024)
        .build()
}

// Called on the main thread. Trim on entry, not on every poll while pressure persists.
@OptIn(kotlin.native.runtime.NativeRuntimeApi::class, ExperimentalStdlibApi::class)
object AppMemoryBridge {
    fun lastHeapBytes(): Long =
        kotlin.native.runtime.GC.lastGCInfo?.memoryUsageAfter?.get("heap")?.totalObjectsSizeBytes ?: -1L

    private var wasPlaying = false

    fun sample(low: Boolean): Boolean {
        val playing = PlaybackMemory.playing
        val trim = (low && !PlaybackMemory.pressure) || (playing && !wasPlaying)
        wasPlaying = playing
        PlaybackMemory.updatePressure(low)
        if (trim) trimCaches()
        return playing
    }

    fun warning() {
        backgroundRefreshPause.onMemoryWarning()
        PlaybackMemory.updatePressure(true)
        trimCaches()
    }

    private fun trimCaches() {
        artworkCache.clear()
        Graphics.purgeResourceCache()
        trimGifCache()
        MetaDetailsRepository.trimInactiveMetadata()
        // Release unreachable Kotlin references asynchronously, never block the main thread.
        kotlin.native.runtime.GC.schedule()
    }
}

internal actual val platformProvidesImageLoader: Boolean = false

// Installed by the Swift app before Compose starts. Keep the provider, never a reading.
interface AppHeadroomProvider {
    fun availableBytes(): Long
}

object AppHeadroomBridge {
    @kotlin.concurrent.Volatile
    internal var provider: AppHeadroomProvider? = null
        private set

    fun install(provider: AppHeadroomProvider) {
        this.provider = provider
    }
}
