package com.owlynights.mihonlift.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.storage.ImageFiles
import com.owlynights.mihonlift.storage.OutputFormat
import java.io.File
import java.nio.ByteBuffer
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
        val sniffed = ImageFiles.sniff(bytes, min(bytes.size, 32))
        val format = OutputFormat.forPage(name, sniffed, settings.convertPngToWebp)
            ?: return PageResult.Skipped(if (sniffed == "gif" || ImageFiles.extension(name) == "gif") "GIF (animated) kept as is" else "Unknown image format")

        val cfg = settings.engineConfig
        val scale = cfg.effectiveScale

        var srcW = 0
        var srcH = 0
        val decoded: Bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                srcW = info.size.width
                srcH = info.size.height
                if (settings.skipIfWidthAtLeast in 1..srcW) {
                    throw SkipDecode("Already ${srcW}px wide")
                }
                val procW = processedWidth(srcW, settings)
                val procH = (srcH.toLong() * procW / srcW).toInt()
                val need = 4L * (srcW.toLong() * srcH + procW.toLong() * procH * (1 + scale * scale))
                if (need > memoryBudgetBytes) {
                    throw SkipDecode("Too large (${srcW}x$srcH)")
                }
                if (info.isAnimated) throw SkipDecode("Animated image kept as is")
                // Tall webtoon strips etc.: if the output caps would bring it back to (or below) the
                // source size, don't spend GPU time on it.
                val outW = procW * scale
                val outH = procH * scale
                if ((outW * outputRatio(outW, outH, settings, format.maxDimension)).toInt() <= srcW) {
                    throw SkipDecode("Too tall to enlarge (${srcW}x$srcH)")
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setUnpremultipliedRequired(false)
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
            val upscaled = UpscaleEngine.exclusive {
                if (!UpscaleEngine.init(context, cfg)) return@exclusive null to "init"
                if (isAborted()) return@exclusive null to "abort"
                UpscaleEngine.upscale(input) to null
            }
            when (upscaled.second) {
                "init" -> return PageResult.Failed("Could not initialize ${cfg.model.label}", engineFailure = true)
                "abort" -> return PageResult.Aborted
            }
            output = upscaled.first
            if (output == null) {
                return if (isAborted()) PageResult.Aborted else PageResult.Failed("Upscaling failed (GPU / memory)", engineFailure = true)
            }
            input.recycle()

            // --- Output cap ---
            val ratio = outputRatio(output.width, output.height, settings, format.maxDimension)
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
            val out = File.createTempFile("page", ".${format.extension}", workDir)
            val ok = out.outputStream().buffered().use { stream ->
                output.compress(format.format, settings.quality.coerceIn(1, 100), stream)
            }
            if (!ok || out.length() == 0L) {
                out.delete()
                return PageResult.Failed("Encoding failed", engineFailure = false)
            }
            return PageResult.Upscaled(
                file = out,
                outputName = format.name,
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

    companion object {
        private const val TAG = "PageUpscaler"
    }
}
