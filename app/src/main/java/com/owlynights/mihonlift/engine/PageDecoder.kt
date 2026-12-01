package com.owlynights.mihonlift.engine

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Decodes a page into a software ARGB_8888 bitmap.
 *
 * Android's own decoder goes first. When it fails, Mihon's decoder (ca.mpreg:imagedecoder:
 * libjpeg-turbo, libpng, libwebp, libavif + dav1d, libjxl…) takes over, so any page Mihon can show
 * can be upscaled. Android decodes AVIF with the phone's AV1 video decoder, which rejects pictures
 * past its size limit (often 4096 px tall, common on manhwa pages) although they are valid
 * ("getPixels failed with error invalid input"), and older Android versions can't read JPEG XL.
 */
object PageDecoder {

    class Header(val width: Int, val height: Int, val animated: Boolean)

    /**
     * [onHeader] runs once the size is known, before any pixels are decoded, and returns the widest
     * the bitmap may be (it is scaled down to that, keeping the aspect ratio). Whatever it throws
     * stops the decode and is rethrown as is. It may run twice: again for the fallback decoder.
     */
    fun decode(bytes: ByteArray, onHeader: (Header) -> Int = { Int.MAX_VALUE }): Bitmap {
        var stoppedByCaller: Throwable? = null
        val header: (Header) -> Int = { h ->
            try {
                onHeader(h)
            } catch (t: Throwable) {
                stoppedByCaller = t
                throw t
            }
        }
        val platformError = try {
            return decodePlatform(bytes, header)
        } catch (e: Exception) {
            if (e === stoppedByCaller) throw e
            e
        }
        return try {
            decodeFallback(bytes, header).also {
                Log.i(TAG, "Android couldn't decode a ${it.width}x${it.height} page (${platformError.message}); decoded it with Mihon's decoder")
            }
        } catch (e: Exception) {
            if (e === stoppedByCaller) throw e
            // Neither could: report Android's error, which names the actual problem more often.
            throw platformError.apply { addSuppressed(e) }
        }
    }

    private fun decodePlatform(bytes: ByteArray, onHeader: (Header) -> Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val maxWidth = onHeader(Header(w, h, info.isAnimated)).coerceAtLeast(1)
            if (w > maxWidth) decoder.setTargetSize(maxWidth, max(1, (h.toLong() * maxWidth / w).toInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setUnpremultipliedRequired(false)
        }.let(::toArgb8888)

    private fun decodeFallback(bytes: ByteArray, onHeader: (Header) -> Int): Bitmap =
        ca.mpreg.imagedecoder.ImageDecoder.open(ByteArrayInputStream(bytes)).use { decoder ->
            val w = decoder.width
            val h = decoder.height
            val maxWidth = onHeader(Header(w, h, animated = false)).coerceAtLeast(1)
            // Subsample inside the codec (powers of two), then scale the rest of the way.
            var sample = 1
            while (w / (sample * 2) >= maxWidth) sample *= 2
            var bitmap = toArgb8888(decoder.decodeToBitmap(null, sample))
            if (bitmap.width > maxWidth) {
                val scaled = Bitmap.createScaledBitmap(bitmap, maxWidth, max(1, (bitmap.height.toLong() * maxWidth / bitmap.width).toInt()), true)
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }
            bitmap
        }

    /** The engine and the encoders work on 8-bit RGBA; HDR pages come back as RGBA_F16. */
    private fun toArgb8888(bitmap: Bitmap): Bitmap {
        if (bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        val copy = checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) { "Couldn't convert a ${bitmap.config} page" }
        bitmap.recycle()
        return copy
    }

    private const val TAG = "PageDecoder"
}
