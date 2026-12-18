package com.nuvio.app.core.ui

import android.os.Build
import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder

internal actual fun ImageLoader.Builder.configurePlatformImageLoader(
    components: ComponentRegistry.Builder,
): ImageLoader.Builder {
    if (Build.VERSION.SDK_INT >= 28) {
        components.add(AnimatedImageDecoder.Factory())
    } else {
        components.add(GifDecoder.Factory())
    }
    return components(components.build())
}

internal actual val platformProvidesImageLoader: Boolean = true
