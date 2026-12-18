package com.nuvio.app.core.ui

import coil3.ComponentRegistry
import coil3.ImageLoader

internal expect fun ImageLoader.Builder.configurePlatformImageLoader(
    components: ComponentRegistry.Builder,
): ImageLoader.Builder

/**
 * Returns `true` when the platform already provides a singleton [ImageLoader]
 * (e.g. via `Application` implementing `SingletonImageLoader.Factory` on Android).
 * When `true`, the composable [setSingletonImageLoaderFactory] must be skipped
 * so it doesn't overwrite the platform-provided loader.
 */
internal expect val platformProvidesImageLoader: Boolean
