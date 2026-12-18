package com.nuvio.app.core.ui

import coil3.BitmapImage
import coil3.Image
import coil3.toBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.impl.use

internal actual fun sampleBackdropPixels(image: Image, targetWidth: Int): SampledPixels? =
    if (image is BitmapImage) {
        sampleBitmap(image.bitmap, targetWidth)
    } else {
        image.toBitmap().use { sampleBitmap(it, targetWidth) }
    }

private fun sampleBitmap(source: Bitmap, targetWidth: Int): SampledPixels? {
    if (source.width <= 0 || source.height <= 0) return null
    // Reduce the bitmap before copying pixels into Kotlin arrays. Keep extra samples
    // for the area-average filter used by the focus analyzer.
    val scale = (targetWidth * 2.0 / maxOf(source.width, source.height)).coerceAtMost(1.0)
    val width = (source.width * scale).toInt().coerceAtLeast(1)
    val height = (source.height * scale).toInt().coerceAtLeast(1)
    val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    val rowBytes = width * 4
    val bytes = if (scale == 1.0) {
        source.readPixels(info, rowBytes)
    } else {
        Bitmap().use { scaled ->
            if (!scaled.allocN32Pixels(width, height)) return null
            val sourcePixels = source.peekPixels() ?: return null
            sourcePixels.use { input ->
                val scaledPixels = scaled.peekPixels() ?: return null
                scaledPixels.use { output ->
                    if (!input.scalePixels(output, SamplingMode.LINEAR)) return null
                }
            }
            scaled.readPixels(info, rowBytes)
        }
    } ?: return null
    val pixels = IntArray(width * height) { index ->
        val offset = index * 4
        (0xFF shl 24) or
            ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)
    }
    return downsampleArgb(pixels, width, height, targetWidth)
}
