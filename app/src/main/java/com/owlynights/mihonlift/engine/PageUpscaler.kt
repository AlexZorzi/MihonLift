package com.owlynights.mihonlift.engine

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.storage.ImageFiles
import com.owlynights.mihonlift.storage.OutputFormat
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

sealed interface PageResult {
    data class Upscaled(
        val file: File,
        /** Name to write the page as (differs from the original when the format was converted). */
        val outputName: String,
        val srcWidth: Int,
        val srcHeight: Int,
        val width: Int,
        val height: Int,
        val millis: Long,
    ) : PageResult

    data class Skipped(val reason: String) : PageResult

    data class Failed(val reason: String, val engineFailure: Boolean) : PageResult

    data object Aborted : PageResult
}

/**
 * One page through the pipeline ported from the fork's TachiyomiImageDecoder (skip rules,
 * processing max resolution prescale, model init, upscale, output cap). Output is encoded into the
 * app cache, never into the chapter folder.
 */
class PageUpscaler(private val context: Context) {

    private val workDir = File(context.cacheDir, "work").apply { mkdirs() }

    /** Native bitmap memory budget for input + output of one page. */
    private val memoryBudgetBytes = 512L * 1024 * 1024

    private class SkipDecode(val reason: String) : RuntimeException(reason)

    fun process(bytes: ByteArray, name: String, settings: AppSettings, isAborted: () -> Boolean = { false }): PageResult {
        val started = System.currentTimeMillis()
        UpscaleEngine.beginPage()
        val sniffed = ImageFiles.sniff(bytes, min(bytes.size, 32))
        val format = OutputFormat.forPage(name, sniffed, settings.convertPngToWebp)
            ?: return PageResult.Skipped(if (sniffed == "gif" || ImageFiles.extension(name) == "gif") "GIF (animated) kept as is" else "Unknown image format")

        // Color is only known after decoding: size checks use the larger scale of the two models.
        val scale = max(settings.engineConfigFor(false).effectiveScale, settings.engineConfigFor(true).effectiveScale)

        var srcW = 0
        var srcH = 0
        var fmt = format
        val decoded: Bitmap = try {
            // Android's decoder, or Mihon's when Android's can't read the page (see PageDecoder).
            PageDecoder.decode(bytes) { info ->
                srcW = info.width
                srcH = info.height
                if (settings.skipIfWidthAtLeast in 1..srcW) {
                    throw SkipDecode("Already ${srcW}px wide")
                }
                val procW = processedWidth(srcW, settings)
                val procH = (srcH.toLong() * procW / srcW).toInt()
                if (info.animated) throw SkipDecode("Animated image kept as is")
                val outW = procW * scale
                val outH = procH * scale
                // Taller than WebP can store: write JPEG instead of shrinking it back down.
                if (fmt.maxDimension < JPEG_LIMIT && outH * outputRatio(outW, outH, settings, Int.MAX_VALUE) > fmt.maxDimension) {
                    fmt = fmt.asJpeg()
                }
                // If the output caps would still bring it back to (or below) the source size, don't
                // spend GPU time on it.
                val ratio = outputRatio(outW, outH, settings, fmt.maxDimension)
                if ((outW * ratio).toInt() <= srcW) {
                    throw SkipDecode("Too tall to enlarge (${srcW}x$srcH)")
                }
                // Tall pages go through the engine in slices (see upscaleSliced), so only the input,
                // the final output and one slice are in memory at once.
                val finalPixels = (outW * ratio).toLong() * (outH * ratio).toLong()
                val need = if (procH > SLICE_MIN_HEIGHT) {
                    4L * (srcW.toLong() * srcH + procW.toLong() * procH + finalPixels +
                        procW.toLong() * (SLICE_HEIGHT + 2 * SLICE_OVERLAP) * (1 + scale * scale))
                } else {
                    4L * (srcW.toLong() * srcH + procW.toLong() * procH * (1 + scale * scale))
                }
                if (need > memoryBudgetBytes) {
                    throw SkipDecode("Too large (${srcW}x$srcH)")
                }
                Int.MAX_VALUE
            }
        } catch (e: SkipDecode) {
            return PageResult.Skipped(e.reason)
        } catch (e: Exception) {
            return PageResult.Failed("Decode failed: ${e.message ?: e.javaClass.simpleName}", engineFailure = false)
        } catch (e: OutOfMemoryError) {
            return PageResult.Failed("Out of memory while decoding", engineFailure = false)
        }

        var input = decoded
        var output: Bitmap? = null
        try {
            // MangaJaNai is for black-and-white pages: it hands color pages to IllustrationJaNai
            // denoise when that is downloaded (and keeps them itself otherwise).
            val janaiColor = settings.model == UpscaleModel.MANGAJANAI && settings.colorModel == null &&
                UpscaleModel.ILLUSTRATIONJANAI.isAvailable(context)
            val checkColor = settings.colorModel != null || janaiColor
            val color = checkColor && isColorPage(input)
            // MangaJaNai picks its version by the original page height.
            val cfg = settings.engineConfigFor(color).copy(pageHeight = srcH)
            if (color) Log.d(TAG, "$name: color page, using ${cfg.model.label}")

            if (input.config != Bitmap.Config.ARGB_8888) {
                val copy = input.copy(Bitmap.Config.ARGB_8888, false)
                input.recycle()
                input = copy
            }

            // --- Processing max resolution (prescale) ---
            val procW = processedWidth(input.width, settings)
            if (procW < input.width) {
                val procH = max(1, (input.height.toLong() * procW / input.width).toInt())
                val scaled = UpscaleEngine.scale(input, procW, procH)
                    ?: Bitmap.createScaledBitmap(input, procW, procH, true)
                if (scaled !== input) {
                    input.recycle()
                    input = scaled
                }
            }

            if (isAborted()) return PageResult.Aborted
            val sliced = input.height > SLICE_MIN_HEIGHT
            val upscaled = UpscaleEngine.exclusive {
                if (!UpscaleEngine.init(context, cfg)) return@exclusive null to "init"
                if (isAborted()) return@exclusive null to "abort"
                if (sliced) {
                    val s = cfg.effectiveScale
                    val ratio = outputRatio(input.width * s, input.height * s, settings, fmt.maxDimension)
                    upscaleSliced(input, s, ratio, isAborted) to null
                } else {
                    UpscaleEngine.upscale(input) to null
                }
            }
            when (upscaled.second) {
                "init" -> return UpscaleEngine.lastInitError?.let { PageResult.Failed(it, engineFailure = false) }
                    ?: PageResult.Failed("Could not initialize ${cfg.model.label}", engineFailure = true)
                "abort" -> return PageResult.Aborted
            }
            output = upscaled.first
            if (output == null) {
                return if (isAborted()) PageResult.Aborted else PageResult.Failed("Upscaling failed (GPU / memory)", engineFailure = true)
            }
            input.recycle()

            if (sliced) Log.d(TAG, "$name: ${input.width}x${input.height} upscaled in slices to ${output.width}x${output.height} (${fmt.name})")
            // --- Output cap (sliced output is already at its final size) ---
            val ratio = outputRatio(output.width, output.height, settings, fmt.maxDimension)
            if (ratio < 1.0) {
                val w = max(1, (output.width * ratio).toInt())
                val h = max(1, (output.height * ratio).toInt())
                val capped = UpscaleEngine.scale(output, w, h) ?: Bitmap.createScaledBitmap(output, w, h, true)
                if (capped !== output) {
                    output.recycle()
                    output = capped
                }
            }
            if (output.width <= srcW && output.height <= srcH) {
                return PageResult.Skipped("Output would not be larger than the source")
            }

            // --- Encode into the app cache ---
            val out = File.createTempFile("page", ".${fmt.extension}", workDir)
            val ok = out.outputStream().buffered().use { stream ->
                output.compress(fmt.format, settings.quality.coerceIn(1, 100), stream)
            }
            if (!ok || out.length() == 0L) {
                out.delete()
                return PageResult.Failed("Encoding failed", engineFailure = false)
            }
            return PageResult.Upscaled(
                file = out,
                outputName = fmt.name,
                srcWidth = srcW,
                srcHeight = srcH,
                width = output.width,
                height = output.height,
                millis = System.currentTimeMillis() - started,
            )
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM on $name", e)
            return PageResult.Failed("Out of memory", engineFailure = true)
        } finally {
            if (!input.isRecycled) input.recycle()
            output?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    fun cleanWorkDir() {
        workDir.listFiles()?.forEach { it.delete() }
    }

    private fun processedWidth(width: Int, s: AppSettings): Int =
        if (s.processingMaxWidth in 1 until width) s.processingMaxWidth else width

    private fun outputRatio(w: Int, h: Int, s: AppSettings, maxDim: Int): Double {
        var r = 1.0
        if (s.outputMaxWidth > 0 && w > s.outputMaxWidth) r = min(r, s.outputMaxWidth.toDouble() / w)
        val maxPixels = s.outputMaxMegapixels.toLong() * 1_000_000
        if (maxPixels > 0 && w.toLong() * h > maxPixels) r = min(r, sqrt(maxPixels.toDouble() / (w.toLong() * h)))
        if (h > maxDim) r = min(r, maxDim.toDouble() / h)
        if (w > maxDim) r = min(r, maxDim.toDouble() / w)
        // Avoid a pointless 1px resample.
        return if ((w * r).roundToInt() >= w) 1.0 else r
    }

    /**
     * Upscales a tall page in horizontal slices of [SLICE_HEIGHT] input rows, each with
     * [SLICE_OVERLAP] extra rows above and below so the model sees the context at the cut, and draws
     * the middle of every upscaled slice straight into an output already scaled by [ratio].
     * Returns null on failure or abort. Call inside [UpscaleEngine.exclusive] after init.
     */
    private fun upscaleSliced(input: Bitmap, scale: Int, ratio: Double, isAborted: () -> Boolean): Bitmap? {
        val f = scale * ratio
        val outW = max(1, (input.width * f).toInt())
        val outH = max(1, (input.height * f).toInt())
        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(output)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        val slices = (input.height + SLICE_HEIGHT - 1) / SLICE_HEIGHT
        var y0 = 0
        while (y0 < input.height) {
            UpscaleEngine.setSlice(y0 / SLICE_HEIGHT, slices)
            if (isAborted()) {
                output.recycle()
                return null
            }
            val y1 = min(input.height, y0 + SLICE_HEIGHT)
            val top = max(0, y0 - SLICE_OVERLAP)
            val bottom = min(input.height, y1 + SLICE_OVERLAP)
            val slice = Bitmap.createBitmap(input, 0, top, input.width, bottom - top)
            val up = UpscaleEngine.upscale(slice)
            if (slice !== input) slice.recycle()
            if (up == null) {
                output.recycle()
                return null
            }
            // Rows y0 until y1 of the input, inside the upscaled slice and in the output.
            val src = android.graphics.Rect(0, (y0 - top) * scale, up.width, (y1 - top) * scale)
            val dst = android.graphics.Rect(0, (y0 * f).roundToInt(), outW, min(outH, (y1 * f).roundToInt()))
            canvas.drawBitmap(up, src, dst, paint)
            up.recycle()
            y0 = y1
        }
        UpscaleEngine.clearSlice()
        return output
    }

    /** Samples about 4,000 pixels on a grid (any bitmap config). */
    private fun isColorPage(b: Bitmap): Boolean {
        val step = max(1, sqrt(b.width.toDouble() * b.height / 4096.0).toInt())
        val row = IntArray(b.width)
        val samples = ArrayList<Int>(4600)
        var y = step / 2
        while (y < b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            var x = step / 2
            while (x < b.width) {
                samples += row[x]
                x += step
            }
            y += step
        }
        return isColorful(samples.toIntArray())
    }

    companion object {
        private const val TAG = "PageUpscaler"

        /**
         * True when enough sampled ARGB pixels are clearly colored. Gray pixels have equal channels;
         * yellowed paper or a sepia tint stays under [CHROMA]; a few colored spots stay under [SHARE].
         */
        fun isColorful(pixels: IntArray): Boolean {
            if (pixels.isEmpty()) return false
            var colored = 0
            for (c in pixels) {
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val bl = c and 0xFF
                if (maxOf(r, g, bl) - minOf(r, g, bl) > CHROMA) colored++
            }
            return colored * 100 >= pixels.size * SHARE
        }

        private const val CHROMA = 48
        private const val SHARE = 4

        /** Pages taller than this (input px, after the prescale) are upscaled in slices. */
        private const val SLICE_MIN_HEIGHT = 4096
        private const val SLICE_HEIGHT = 2048

        /** Context rows above / below each slice; more than any model's tile padding (≤ 32). */
        private const val SLICE_OVERLAP = 32

        /** Largest dimension the JPEG encoder takes; anything below it is a WebP limit. */
        private const val JPEG_LIMIT = 65500
    }
}
