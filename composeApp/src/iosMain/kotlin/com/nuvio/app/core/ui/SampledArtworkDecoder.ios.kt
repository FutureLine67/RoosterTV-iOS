package com.nuvio.app.core.ui

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import okio.use
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedOrigin
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.impl.use

/** Decode large stills at a reduced resolution before Skia draws or caches them. */
internal object SampledArtworkDecoder : Decoder.Factory {
    private val jpeg = "ffd8ff".decodeHex()
    private val riff = "RIFF".encodeUtf8()
    private val webp = "WEBP".encodeUtf8()

    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
        val source = result.source.source()
        val isJpeg = source.rangeEquals(0, jpeg)
        if (!isJpeg && !(source.rangeEquals(0, riff) && source.rangeEquals(8, webp))) return null
        return Decoder {
            // Keep the source intact for Coil's normal decoder on unsupported orientations/formats.
            val bytes = source.peek().use { it.readByteArray() }
            Data.makeFromBytes(bytes).use { data ->
                Codec.makeFromData(data).use { codec ->
                    if (codec.encodedOrigin != EncodedOrigin.TOP_LEFT || (!isJpeg && codec.frameCount > 1)) {
                        null
                    } else {
                        decodeStill(codec, options, isJpeg)
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    private fun decodeStill(codec: Codec, options: Options, jpeg: Boolean): DecodeResult? {
        val width = codec.imageInfo.width
        val height = codec.imageInfo.height
        val target = DecodeUtils.computeDstSize(width, height, options.size, options.scale, options.maxBitmapSize)
        val scale = DecodeUtils.computeSizeMultiplier(
            width, height, target.first, target.second, options.scale, options.maxBitmapSize,
        )
        // JPEG supports integer eighths. Round up to avoid upscaling the intermediate.
        val eighths = kotlin.math.ceil(scale * 8).toInt().coerceIn(1, 8)
        if (scale >= 1.0 || (jpeg && eighths == 8)) return null
        val outWidth = (width * scale).toInt().coerceAtLeast(1)
        val outHeight = (height * scale).toInt().coerceAtLeast(1)
        val sampleWidth = if (jpeg) (width * eighths + 7) / 8 else outWidth
        val sampleHeight = if (jpeg) (height * eighths + 7) / 8 else outHeight

        val output = Bitmap()
        try {
            check(output.allocN32Pixels(outWidth, outHeight, opaque = jpeg))
            if (sampleWidth == outWidth && sampleHeight == outHeight) {
                codec.readPixels(output)
            } else {
                Bitmap().use { sample ->
                    check(sample.allocN32Pixels(sampleWidth, sampleHeight, opaque = true))
                    codec.readPixels(sample)
                    checkNotNull(sample.peekPixels()).use { input ->
                        checkNotNull(output.peekPixels()).use { destination ->
                            check(input.scalePixels(destination, SamplingMode.LINEAR))
                        }
                    }
                }
            }
            output.setImmutable()
            return DecodeResult(output.asImage(), isSampled = true)
        } catch (error: Throwable) {
            output.close()
            throw error
        }
    }
}
