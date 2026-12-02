@file:Suppress("ktlint:standard:max-line-length")

package eu.kanade.tachiyomi.util.waifu2x

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import eu.kanade.tachiyomi.util.litert.LiteRtNpu
import eu.kanade.tachiyomi.util.qnn.QnnModelContexts
import eu.kanade.tachiyomi.util.qnn.QualcommHtp
import java.io.File

/**
 * ncnn / Vulkan upscaler, ported from mihon_img_upscale (Apache-2.0):
 * app/src/main/java/eu/kanade/tachiyomi/util/waifu2x/Waifu2x.kt
 *
 * The package and object name must stay exactly `eu.kanade.tachiyomi.util.waifu2x.Waifu2x`
 * because the JNI symbols in waifu2x_jni.cpp are named after it.
 *
 * Trimmed for MihonLift: models are bundled as assets (no network download fallback),
 * Anime4K / Nose removed. Generic single-file ncnn models (SPAN …) use the fork's W2xEX loader. The NPU backends (Qualcomm QNN; MediaTek and Google Tensor through LiteRT)
 * run *on top of* an initialized ncnn model: [activateNpu] switches the native dispatch, and every
 * ncnn (re)initialization shuts the NPU runtimes down again natively.
 */
object Waifu2x {

    const val PROCESSING_BACKEND_VULKAN = 0
    const val PROCESSING_BACKEND_QUALCOMM_NPU = 1
    const val PROCESSING_BACKEND_LITERT_NPU = 2

    /** Native: run nothing (used while an NPU model is being prepared). */
    private const val PROCESSING_BACKEND_BLOCKED = 3

    /** True when ncnn runs on the CPU instead of Vulkan (applies from the next model init). */
    @Volatile var cpuMode = false
        private set

    /** Switch ncnn between Vulkan and CPU; the loaded model is dropped when it changes. */
    fun setCpuMode(cpu: Boolean) = synchronized(this) {
        if (cpu == cpuMode) return@synchronized
        destroy()
        nativeSetUseCpu(cpu)
        cpuMode = cpu
    }

    /** "backend|model|precision" of the NPU model currently loaded natively, or null. */
    @Volatile private var npuKey: String? = null

    // Bump when bundled model assets change so existing installations refresh their cache.
    private const val BUNDLED_MODEL_CACHE_VERSION = "1"

    @Volatile var isLibraryLoaded = false
        private set

    @Volatile private var isRealCuganInitialized = false

    @Volatile private var isRealEsrganInitialized = false

    @Volatile private var isWaifu2xInitialized = false

    @Volatile private var isGenericInitialized = false

    init {
        isLibraryLoaded = try {
            System.loadLibrary("waifu2x-jni")
            true
        } catch (e: UnsatisfiedLinkError) {
            Log.e("Waifu2x", "Native library not available", e)
            false
        }
    }

    private data class RealCuganConfig(val noise: Int, val scale: Int, val precision: Int, val fp16Arithmetic: Boolean, val isPro: Boolean)

    @Volatile private var lastRealCuganConfig: RealCuganConfig? = null

    fun initRealCugan(
        context: Context,
        noiseLevel: Int,
        scale: Int,
        tileSleepMs: Int = 0,
        tileSize: Int = 128,
        precision: Int = 0,
        fp16Arithmetic: Boolean = false,
        isPro: Boolean = false,
    ): Boolean = synchronized(this) {
        val config = RealCuganConfig(noiseLevel, scale, resolvePrecision(precision), fp16Arithmetic, isPro)
        if (isRealCuganInitialized && lastRealCuganConfig == config) {
            nativeUpdatePerformanceConfig(tileSleepMs, tileSize)
            return true
        }
        isRealCuganInitialized = false
        val modelDir = extractModelsToCache(context, if (isPro) "realcugan-pro-models" else "realcugan-models") ?: return false
        isRealCuganInitialized = nativeInitRealCugan(
            modelDir,
            config.noise,
            config.scale,
            tileSleepMs,
            config.precision,
            config.fp16Arithmetic,
            config.isPro,
        )
        if (isRealCuganInitialized) {
            lastRealCuganConfig = config
            nativeUpdatePerformanceConfig(tileSleepMs, tileSize)
            nativeSetProcessingBackend(PROCESSING_BACKEND_VULKAN)
            npuKey = null
            isRealEsrganInitialized = false
            isWaifu2xInitialized = false
            isGenericInitialized = false
            Log.d("Waifu2x", "Initialized Real-CUGAN ${if (isPro) "Pro" else "SE"}: $config tileSize=$tileSize tileSleepMs=$tileSleepMs")
        }
        isRealCuganInitialized
    }

    private data class RealEsrganConfig(val scale: Int, val precision: Int, val fp16Arithmetic: Boolean)

    @Volatile private var lastRealEsrganConfig: RealEsrganConfig? = null

    /** Real-ESRGAN animevideov3 (x2 / x3 / x4). */
    fun initRealESRGAN(
        context: Context,
        scale: Int,
        tileSleepMs: Int = 0,
        tileSize: Int = 128,
        precision: Int = 0,
        fp16Arithmetic: Boolean = false,
    ): Boolean = synchronized(this) {
        val config = RealEsrganConfig(scale, resolvePrecision(precision), fp16Arithmetic)
        if (isRealEsrganInitialized && lastRealEsrganConfig == config) {
            nativeUpdatePerformanceConfig(tileSleepMs, tileSize)
            return true
        }
        isRealEsrganInitialized = false
        val modelDir = extractModelsToCache(context, "realesrgan-models/v3-anime") ?: return false
        isRealEsrganInitialized = nativeInitRealESRGAN(
            modelDir,
            config.scale,
            config.scale,
            config.precision,
            config.fp16Arithmetic,
        )
        if (isRealEsrganInitialized) {
            lastRealEsrganConfig = config
            nativeUpdatePerformanceConfig(tileSleepMs, tileSize)
            nativeSetProcessingBackend(PROCESSING_BACKEND_VULKAN)
            npuKey = null
            isRealCuganInitialized = false
            isWaifu2xInitialized = false
            isGenericInitialized = false
            Log.d("Waifu2x", "Initialized Real-ESRGAN animevideov3: $config tileSize=$tileSize")
        }
        isRealEsrganInitialized
    }

    private data class Waifu2xConfig(val noise: Int, val scale: Int, val precision: Int, val fp16Arithmetic: Boolean)

    @Volatile private var lastWaifu2xConfig: Waifu2xConfig? = null

    /** waifu2x cunet. noise -1 = no denoise (scale 2 only), 0..3 denoise levels. */
    fun initWaifu2x(
        context: Context,
        noise: Int,
        scale: Int,
        tileSleepMs: Int = 0,
        tileSize: Int = 128,
        precision: Int = 0,
        fp16Arithmetic: Boolean = false,
    ): Boolean = synchronized(this) {
        val config = Waifu2xConfig(noise, scale, resolvePrecision(precision), fp16Arithmetic)
        if (isWaifu2xInitialized && lastWaifu2xConfig == config) {
            nativeUpdatePerformanceConfig(tileSleepMs, tileSize)
            return true
        }
        isWaifu2xInitialized = false
        val modelDir = extractModelsToCache(context, "waifu2x-models") ?: return false
        isWaifu2xInitialized = nativeInit(modelDir, noise, scale, config.precision, config.fp16Arithmetic)
        if (isWaifu2xInitialized) {
            lastWaifu2xConfig = config
            nativeUpdatePerformanceConfig(tileSleepMs, tileSize)
            nativeSetProcessingBackend(PROCESSING_BACKEND_VULKAN)
            npuKey = null
            isRealCuganInitialized = false
            isRealEsrganInitialized = false
            isGenericInitialized = false
            Log.d("Waifu2x", "Initialized waifu2x cunet: $config tileSize=$tileSize")
        }
        isWaifu2xInitialized
    }

    private data class GenericConfig(val assetPath: String, val stem: String, val scale: Int, val padding: Int, val precision: Int, val fp16Arithmetic: Boolean)

    @Volatile private var lastGenericConfig: GenericConfig? = null

    /**
     * Single-file ncnn model at assets/[assetPath]/[stem].param|bin (fork's W2xEX loader), e.g.
     * SPAN NomosUni. [padding] is the tile overlap the model needs.
     */
    fun initGeneric(
        context: Context,
        assetPath: String,
        stem: String,
        scale: Int,
        padding: Int,
        tileSleepMs: Int = 0,
        tileSize: Int = 128,
        precision: Int = 0,
        fp16Arithmetic: Boolean = false,
        /** A folder on disk holding <stem>.param / .bin (downloaded models), instead of [assetPath]. */
        directory: String? = null,
    ): Boolean = synchronized(this) {
        val config = GenericConfig(directory ?: assetPath, stem, scale, padding, resolvePrecision(precision), fp16Arithmetic)
        if (isGenericInitialized && lastGenericConfig == config) {
            nativeUpdatePerformanceConfig(tileSleepMs, tileSize)
            return true
        }
        isGenericInitialized = false
        val modelDir = directory ?: extractModelsToCache(context, assetPath) ?: return false
        isGenericInitialized = nativeInitW2xEx(modelDir, stem, scale, config.precision, fp16Arithmetic, padding)
        if (isGenericInitialized) {
            lastGenericConfig = config
            nativeUpdatePerformanceConfig(tileSleepMs, tileSize)
            nativeSetProcessingBackend(PROCESSING_BACKEND_VULKAN)
            npuKey = null
            isRealCuganInitialized = false
            isRealEsrganInitialized = false
            isWaifu2xInitialized = false
            Log.d("Waifu2x", "Initialized generic ncnn model: $config tileSize=$tileSize")
        }
        isGenericInitialized
    }

    /** Process with whichever model is currently initialized. Returns null on failure / abort. */
    fun process(input: Bitmap, id: Int = -1): Bitmap? {
        if (!isRealCuganInitialized && !isRealEsrganInitialized && !isWaifu2xInitialized && !isGenericInitialized) return null
        return processBitmapHelper(input, id)
    }

    @Volatile var processingId: Int = -1

    private fun processBitmapHelper(input: Bitmap, id: Int): Bitmap? {
        if (input.isRecycled) return null

        val argbBitmap = if (input.config != Bitmap.Config.ARGB_8888) {
            try {
                input.copy(Bitmap.Config.ARGB_8888, false)
            } catch (e: Exception) {
                null
            }
        } else {
            input
        } ?: return null

        processingId = id
        try {
            val result = nativeProcessRealCugan(argbBitmap, id)
            return if (result === argbBitmap) null else result
        } finally {
            processingId = -1
            if (argbBitmap !== input) {
                argbBitmap.recycle()
            }
        }
    }

    /** Progress percentage (0-100) of the image currently being processed. */
    fun getProgressPercent(): Int {
        val packed = nativeGetProgress()
        return (packed and 0xFFFFFFFF).toInt()
    }

    /** Ask any active native upscaling operation to stop at its next cancellation check. */
    fun abortProcessing() {
        abortRequested = true
        nativeAbortProcessing()
    }

    fun prepareProcessing() {
        abortRequested = false
        nativeClearAbortProcessing()
    }

    @Volatile private var abortRequested = false

    /** True after [abortProcessing] until the next [prepareProcessing]. */
    fun isAbortRequested(): Boolean = abortRequested

    @Synchronized
    fun destroy() {
        if (isRealCuganInitialized || isRealEsrganInitialized || isWaifu2xInitialized || isGenericInitialized) {
            nativeDestroy()
        }
        isRealCuganInitialized = false
        isRealEsrganInitialized = false
        isWaifu2xInitialized = false
        isGenericInitialized = false
        lastGenericConfig = null
        lastRealCuganConfig = null
        lastRealEsrganConfig = null
        lastWaifu2xConfig = null
        npuKey = null
    }

    // ---------------------------------------------------------------- NPU

    fun isQnnRuntimeAvailable(): Boolean = try {
        nativeIsQnnRuntimeAvailable()
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    /** Qualcomm HTP architecture (69..85) when both the device and this build support it. */
    fun qualcommArchitecture(context: Context): Int? =
        runCatching { QualcommHtp.architecture(context) }.getOrNull()?.takeIf { isQnnRuntimeAvailable() }

    private fun isQnnActive(): Boolean = try {
        nativeIsQnnInitialized()
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    /**
     * Route processing of the currently initialized model through an NPU. Prepares (compiles) the
     * model on first use, which can take a while. Returns false, leaving Vulkan active, on any
     * failure. Call after a successful init* for the same model.
     */
    fun activateNpu(
        context: Context,
        backend: Int,
        modelName: String,
        padding: Int,
        precision: Int = 0,
        retryFailed: Boolean = false,
    ): Boolean =
        synchronized(this) {
            val key = "$backend|$modelName|$precision"
            val loaded = npuKey == key && when (backend) {
                PROCESSING_BACKEND_QUALCOMM_NPU -> isQnnActive()
                PROCESSING_BACKEND_LITERT_NPU -> LiteRtNpu.isActive()
                else -> false
            }
            if (loaded) {
                nativeSetProcessingBackend(backend)
                return true
            }
            npuKey = null
            nativeSetProcessingBackend(PROCESSING_BACKEND_BLOCKED)
            val ready = runCatching {
                when (backend) {
                    PROCESSING_BACKEND_QUALCOMM_NPU -> initQnn(context, modelName, padding, precision, retryFailed)
                    PROCESSING_BACKEND_LITERT_NPU -> LiteRtNpu.initialize(context, modelName, retryFailed)
                    else -> false
                }
            }.onFailure { Log.w("Waifu2x", "NPU initialization failed", it) }.getOrDefault(false)
            if (ready) npuKey = key
            nativeSetProcessingBackend(if (ready) backend else PROCESSING_BACKEND_VULKAN)
            Log.i("Waifu2x", "NPU $key ${if (ready) "active" else "unavailable, using Vulkan"}")
            ready
        }

    /**
     * Debug builds only: run the initialized model through LiteRT on the CPU, exercising the same
     * C API, tiling and JNI path as the LiteRT NPUs on devices without one (e.g. the emulator).
     */
    fun debugRouteToLiteRtCpu(context: Context, modelName: String): Boolean = synchronized(this) {
        npuKey = null
        nativeSetProcessingBackend(PROCESSING_BACKEND_BLOCKED)
        val ok = LiteRtNpu.prepareForCpuValidation(context, modelName) != null
        nativeSetProcessingBackend(if (ok) PROCESSING_BACKEND_LITERT_NPU else PROCESSING_BACKEND_VULKAN)
        ok
    }

    /** Process on the GPU from now on (the NPU model stays loaded for a later [activateNpu]). */
    fun useVulkan() = synchronized(this) {
        nativeSetProcessingBackend(PROCESSING_BACKEND_VULKAN)
    }

    private fun initQnn(context: Context, modelName: String, padding: Int, precision: Int, retry: Boolean): Boolean {
        if (qualcommArchitecture(context) == null) return false
        // Integer-only HTPs: use the INT8 variant where one is bundled.
        val effectivePrecision = if (
            precision == 0 &&
            QnnModelContexts.supportsW8a8(modelName) &&
            QnnModelContexts.detectFp16Support(context) == false
        ) {
            QnnModelContexts.PRECISION_W8A8
        } else {
            precision
        }
        val contextFile = QnnModelContexts.prepare(context, modelName, retry = retry, precision = effectivePrecision) ?: return false
        return nativeInitQnn(contextFile.absolutePath, context.applicationInfo.nativeLibraryDir, padding)
    }

    fun scaleBitmapNative(input: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap? {
        if (input.isRecycled) return null
        if (input.width == targetWidth && input.height == targetHeight) return input

        val argbBitmap = if (input.config != Bitmap.Config.ARGB_8888) {
            try {
                input.copy(Bitmap.Config.ARGB_8888, false)
            } catch (e: Exception) {
                null
            }
        } else {
            input
        } ?: return null

        return try {
            nativeScaleBitmap(argbBitmap, targetWidth, targetHeight)
        } finally {
            if (argbBitmap !== input) {
                argbBitmap.recycle()
            }
        }
    }

    /** 0: FP16, 1: FP32, 3: BF16 (legacy 2 resolves to FP16). */
    private fun resolvePrecision(requested: Int): Int = requested.takeIf { it == 0 || it == 1 || it == 3 } ?: 0

    private fun extractModelsToCache(context: Context, assetPath: String): String? {
        // Downloaded models (everything but Real-CUGAN SE) are loaded where they were installed.
        com.owlynights.mihonlift.engine.ModelStore.gpuDirectory(context, assetPath)?.let { return it.absolutePath }
        return try {
            val cacheDir = File(context.noBackupFilesDir, "models/$assetPath")
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }

            val assetManager = context.assets
            val modelFiles = assetManager.list(assetPath).orEmpty().filter { it.endsWith(".param") || it.endsWith(".bin") }
            val assetVersionFile = File(cacheDir, ".bundled-model-version")
            val refreshBundledModels = modelFiles.isNotEmpty() &&
                assetVersionFile.takeIf(File::exists)?.readText() != BUNDLED_MODEL_CACHE_VERSION

            for (filename in modelFiles) {
                val outFile = File(cacheDir, filename)
                if (refreshBundledModels || !outFile.exists()) {
                    val tmp = File(cacheDir, "$filename.tmp")
                    assetManager.open("$assetPath/$filename").use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (!tmp.renameTo(outFile)) {
                        tmp.delete()
                        return null
                    }
                }
            }
            if (refreshBundledModels) {
                assetVersionFile.writeText(BUNDLED_MODEL_CACHE_VERSION)
            }

            val files = cacheDir.listFiles().orEmpty()
            if (files.none { it.extension == "param" } || files.none { it.extension == "bin" }) {
                return null
            }
            cacheDir.absolutePath
        } catch (e: Exception) {
            Log.e("Waifu2x", "Failed to prepare model assets: $assetPath", e)
            null
        }
    }

    // Native methods (symbols in waifu2x_jni.cpp)
    private external fun nativeInit(modelDir: String, noiseLevel: Int, scale: Int, precision: Int, fp16Arithmetic: Boolean): Boolean
    private external fun nativeDestroy()
    private external fun nativeAbortProcessing()
    private external fun nativeClearAbortProcessing()
    private external fun nativeSetProcessingBackend(backend: Int)
    private external fun nativeSetUseCpu(cpu: Boolean)
    private external fun nativeInitW2xEx(modelDir: String, modelStem: String, scale: Int, precision: Int, fp16Arithmetic: Boolean, padding: Int): Boolean
    private external fun nativeIsQnnRuntimeAvailable(): Boolean
    private external fun nativeInitQnn(contextPath: String, nativeLibraryDir: String, padding: Int): Boolean
    private external fun nativeIsQnnInitialized(): Boolean
    private external fun nativeInitRealCugan(modelDir: String, noiseLevel: Int, scale: Int, tileSleepMs: Int, precision: Int, fp16Arithmetic: Boolean, isPro: Boolean): Boolean
    private external fun nativeUpdatePerformanceConfig(tileSleepMs: Int, tileSize: Int)
    private external fun nativeInitRealESRGAN(modelDir: String, modelScale: Int, outputScale: Int, precision: Int, fp16Arithmetic: Boolean): Boolean
    private external fun nativeProcessRealCugan(input: Bitmap, id: Int): Bitmap?
    private external fun nativeScaleBitmap(input: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap?
    private external fun nativeGetProgress(): Long
}
