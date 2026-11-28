package com.owlynights.mihonlift.engine

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import eu.kanade.tachiyomi.util.litert.LiteRtNpu
import eu.kanade.tachiyomi.util.waifu2x.Waifu2x
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Models bundled with the app. [id] is persisted in settings, never reorder. */
enum class UpscaleModel(
    val id: String,
    val label: String,
    val description: String,
    val scales: List<Int>,
    /** Noise levels as (value, label). */
    val noiseLevels: List<Pair<Int, String>>,
    val defaultNoise: Int,
) {
    REAL_CUGAN_SE(
        id = "realcugan_se",
        label = "Real-CUGAN SE",
        description = "Best for manga and line art (MIT)",
        scales = listOf(2, 3, 4),
        noiseLevels = listOf(
            0 to "No denoise",
            1 to "Denoise 1x",
            2 to "Denoise 2x",
            3 to "Denoise 3x",
            4 to "Conservative",
        ),
        defaultNoise = 4,
    ),
    REAL_CUGAN_PRO(
        id = "realcugan_pro",
        label = "Real-CUGAN Pro",
        description = "Newer Real-CUGAN: cleaner lines, less ringing (MIT)",
        scales = listOf(2, 3),
        noiseLevels = listOf(
            0 to "No denoise",
            3 to "Denoise 3x",
            4 to "Conservative",
        ),
        defaultNoise = 4,
    ),
    SPAN_NOMOSUNI(
        id = "span_nomosuni",
        label = "SPAN NomosUni",
        description = "Very fast, removes JPEG artifacts; trained on photos (CC BY 4.0)",
        scales = listOf(2),
        noiseLevels = emptyList(),
        defaultNoise = 0,
    ),
    REAL_ESRGAN_ANIME(
        id = "realesrgan_animevideov3",
        label = "Real-ESRGAN animevideov3",
        description = "Fast, sharp, anime style (BSD-3)",
        scales = listOf(2, 3, 4),
        noiseLevels = emptyList(),
        defaultNoise = 0,
    ),
    WAIFU2X(
        id = "waifu2x_cunet",
        label = "waifu2x CUnet",
        description = "Classic, soft output (MIT)",
        scales = listOf(2),
        noiseLevels = listOf(
            -1 to "No denoise",
            0 to "Denoise 0",
            1 to "Denoise 1",
            2 to "Denoise 2",
            3 to "Denoise 3",
        ),
        defaultNoise = 1,
    ),
    ;

    /** Real-CUGAN 3x/4x only ship no-denoise / denoise3x / conservative; mirror the native fallback. */
    fun effectiveNoise(scale: Int, noise: Int): Int = when (this) {
        REAL_CUGAN_SE -> if (scale > 2 && noise in 1..2) 3 else noise.coerceIn(0, 4)
        // Pro ships no-denoise / denoise3x / conservative only.
        REAL_CUGAN_PRO -> if (noise in setOf(0, 3, 4)) noise else 3
        REAL_ESRGAN_ANIME, SPAN_NOMOSUNI -> 0
        WAIFU2X -> noise.coerceIn(-1, 3)
    }

    fun effectiveScale(scale: Int): Int = if (scale in scales) scale else scales.first()

    companion object {
        fun fromId(id: String?): UpscaleModel = entries.firstOrNull { it.id == id } ?: REAL_CUGAN_SE
    }
}

data class EngineConfig(
    val model: UpscaleModel,
    val scale: Int,
    val noise: Int,
    /** 0: FP16, 1: FP32, 3: BF16 */
    val precision: Int,
    val tileSize: Int,
    val tileSleepMs: Int,
    val backend: ProcessingBackend = ProcessingBackend.AUTO,
) {
    val effectiveScale: Int get() = model.effectiveScale(scale)
    val effectiveNoise: Int get() = model.effectiveNoise(effectiveScale, noise)
}

/** [id] is persisted in settings. */
enum class ProcessingBackend(val id: String, val label: String) {
    AUTO("auto", "Automatic"),
    VULKAN("vulkan", "GPU (Vulkan)"),
    QUALCOMM("qualcomm", "Qualcomm NPU"),
    MEDIATEK("mediatek", "MediaTek NPU"),
    GOOGLE_TENSOR("google_tensor", "Google Tensor NPU"),
    EXYNOS("exynos", "Exynos NPU"),

    /** ncnn without Vulkan. Much slower and hotter than the GPU; for devices without a working GPU. */
    CPU("cpu", "CPU (ncnn)"),
    ;

    /** A specific NPU (not AUTO, which may also pick one). */
    val isNpu: Boolean get() = this == QUALCOMM || this == MEDIATEK || this == GOOGLE_TENSOR || this == EXYNOS

    companion object {
        fun fromId(id: String?): ProcessingBackend = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** NPU found on this device (independent of the selected model). */
sealed interface DeviceNpu {
    val label: String

    data class Qualcomm(val architecture: Int) : DeviceNpu {
        override val label get() = "Qualcomm NPU (Hexagon v$architecture)"
    }

    data object MediaTek : DeviceNpu {
        override val label get() = "MediaTek NPU"
    }

    /** Tensor G3 and newer (Pixel 8+). */
    data object GoogleTensor : DeviceNpu {
        override val label get() = "Google Tensor NPU"
    }

    /** Exynos 2500 / 2600, in builds made with the Samsung SDK. */
    data object Exynos : DeviceNpu {
        override val label get() = "Exynos NPU"
    }

    data object None : DeviceNpu {
        override val label get() = "None"
    }
}

/** What the engine is running on right now; shown in the queue. */
data class EngineStatus(
    val backendLabel: String = ProcessingBackend.VULKAN.label,
    /** Compiling an NPU model for this device (first use only). */
    val preparingNpu: Boolean = false,
    /** Why the NPU isn't used, when one was wanted. */
    val npuNote: String? = null,
)

/** The NPU models bundled in assets/qnn-models + assets/litert-models (FP16, fixed 256px tiles). */
object NpuModels {
    /** Bundled NPU model for this config, or null when only the GPU can run it. */
    fun modelName(config: EngineConfig): String? {
        val scale = config.effectiveScale
        val variant = when (config.effectiveNoise) {
            1 -> "denoise1x"
            2 -> "denoise2x"
            3 -> "denoise3x"
            4 -> "conservative"
            else -> "no-denoise"
        }
        return when (config.model) {
            UpscaleModel.REAL_CUGAN_SE -> if (scale == 2) "realcugan-se-x2-$variant" else null
            UpscaleModel.REAL_CUGAN_PRO -> if (scale == 2 || scale == 3) "realcugan-pro-x$scale-$variant" else null
            UpscaleModel.REAL_ESRGAN_ANIME -> if (scale == 2) "realesrgan-animevideov3-x2" else null
            UpscaleModel.SPAN_NOMOSUNI -> "span-nomosuni-x2"
            UpscaleModel.WAIFU2X -> null
        }
    }

    /** Tile overlap per model, from the fork (LiteRtNpu.configure / Waifu2x.initRealCugan). */
    fun padding(config: EngineConfig): Int = when (config.model) {
        UpscaleModel.REAL_ESRGAN_ANIME -> 16
        UpscaleModel.SPAN_NOMOSUNI -> 24
        else -> if (config.effectiveScale == 3) 14 else 18
    }

    const val SUPPORTED_DESCRIPTION =
        "NPU runs Real-CUGAN SE 2x, Real-CUGAN Pro 2x/3x, SPAN 2x and Real-ESRGAN 2x; other models and scales use the GPU"
}

/**
 * Clean facade over the ported [Waifu2x] JNI object. The native engine keeps global state,
 * so every call is serialized here; process one page at a time.
 */
object UpscaleEngine {

    private const val TAG = "UpscaleEngine"

    val isAvailable: Boolean get() = Waifu2x.isLibraryLoaded

    private val mutableStatus = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = mutableStatus.asStateFlow()

    /** NPU models that failed to prepare or run in this process; they stay on the GPU until restart. */
    private val npuFailures = mutableSetOf<String>()

    @Volatile private var activeNpu: String? = null

    @Volatile private var deviceNpu: DeviceNpu? = null

    @Synchronized
    fun deviceNpu(context: Context): DeviceNpu {
        deviceNpu?.let { return it }
        val found = when {
            !isAvailable -> DeviceNpu.None
            else -> when (LiteRtNpu.deviceVendor(context.applicationContext)) {
                LiteRtNpu.Vendor.MEDIATEK -> DeviceNpu.MediaTek
                LiteRtNpu.Vendor.GOOGLE_TENSOR -> DeviceNpu.GoogleTensor
                LiteRtNpu.Vendor.SAMSUNG -> DeviceNpu.Exynos
                null -> Waifu2x.qualcommArchitecture(context.applicationContext)?.let { DeviceNpu.Qualcomm(it) } ?: DeviceNpu.None
            }
        }
        deviceNpu = found
        return found
    }

    /**
     * Loads the model for [config] and picks the processor. [retryNpu] retries an NPU model that
     * failed earlier in this process (explicit engine tests); background work never does.
     */
    @Synchronized
    fun init(context: Context, config: EngineConfig, retryNpu: Boolean = false): Boolean {
        if (!isAvailable) return false
        Waifu2x.setCpuMode(config.backend == ProcessingBackend.CPU)
        if (!initModel(context, config)) return false
        selectBackend(context.applicationContext, config, retryNpu)
        return true
    }

    private fun initModel(context: Context, config: EngineConfig): Boolean {
        val tileSize = config.tileSize.coerceIn(32, 1024)
        return when (config.model) {
            UpscaleModel.REAL_CUGAN_SE -> Waifu2x.initRealCugan(
                context.applicationContext,
                noiseLevel = config.effectiveNoise,
                scale = config.effectiveScale,
                tileSleepMs = config.tileSleepMs,
                tileSize = tileSize,
                precision = config.precision,
            )
            UpscaleModel.REAL_CUGAN_PRO -> Waifu2x.initRealCugan(
                context.applicationContext,
                noiseLevel = config.effectiveNoise,
                scale = config.effectiveScale,
                tileSleepMs = config.tileSleepMs,
                tileSize = tileSize,
                precision = config.precision,
                isPro = true,
            )
            UpscaleModel.SPAN_NOMOSUNI -> Waifu2x.initGeneric(
                context.applicationContext,
                assetPath = "span-nomosuni/2x-NomosUni-SPAN-multijpg-ldl",
                stem = "2x-NomosUni-SPAN-multijpg-ldl",
                scale = 2,
                padding = NpuModels.padding(config),
                tileSleepMs = config.tileSleepMs,
                tileSize = tileSize,
                precision = config.precision,
            )
            UpscaleModel.REAL_ESRGAN_ANIME -> Waifu2x.initRealESRGAN(
                context.applicationContext,
                scale = config.effectiveScale,
                tileSleepMs = config.tileSleepMs,
                tileSize = tileSize,
                precision = config.precision,
            )
            UpscaleModel.WAIFU2X -> Waifu2x.initWaifu2x(
                context.applicationContext,
                noise = config.effectiveNoise,
                scale = config.effectiveScale,
                tileSleepMs = config.tileSleepMs,
                tileSize = tileSize,
                precision = config.precision,
            )
        }
    }

    /** Picks the NPU for this config when wanted and possible; anything else runs on Vulkan. */
    private fun selectBackend(context: Context, config: EngineConfig, retryNpu: Boolean) {
        val npu = deviceNpu(context)
        val (nativeBackend, wanted) = when (config.backend) {
            ProcessingBackend.VULKAN, ProcessingBackend.CPU -> null to false
            ProcessingBackend.AUTO -> when (npu) {
                is DeviceNpu.Qualcomm -> Waifu2x.PROCESSING_BACKEND_QUALCOMM_NPU to true
                DeviceNpu.MediaTek, DeviceNpu.GoogleTensor, DeviceNpu.Exynos -> Waifu2x.PROCESSING_BACKEND_LITERT_NPU to true
                DeviceNpu.None -> null to false
            }
            ProcessingBackend.QUALCOMM -> (Waifu2x.PROCESSING_BACKEND_QUALCOMM_NPU.takeIf { npu is DeviceNpu.Qualcomm }) to true
            ProcessingBackend.MEDIATEK -> (Waifu2x.PROCESSING_BACKEND_LITERT_NPU.takeIf { npu == DeviceNpu.MediaTek }) to true
            ProcessingBackend.GOOGLE_TENSOR -> (Waifu2x.PROCESSING_BACKEND_LITERT_NPU.takeIf { npu == DeviceNpu.GoogleTensor }) to true
            ProcessingBackend.EXYNOS -> (Waifu2x.PROCESSING_BACKEND_LITERT_NPU.takeIf { npu == DeviceNpu.Exynos }) to true
        }
        val modelName = NpuModels.modelName(config)
        val failureKey = "$nativeBackend|$modelName"
        if (retryNpu) npuFailures -= failureKey
        val note = when {
            !wanted -> null
            nativeBackend == null -> "No ${config.backend.label} on this device"
            modelName == null -> "${config.model.label} ${config.effectiveScale}x has no NPU model"
            failureKey in npuFailures -> "NPU failed earlier; using the GPU until the app restarts"
            else -> null
        }
        if (nativeBackend != null && modelName != null && failureKey !in npuFailures) {
            mutableStatus.value = EngineStatus(backendLabel = npu.label, preparingNpu = true)
            if (Waifu2x.activateNpu(context, nativeBackend, modelName, NpuModels.padding(config), retryFailed = retryNpu)) {
                activeNpu = failureKey
                mutableStatus.value = EngineStatus(backendLabel = npu.label)
                return
            }
            npuFailures += failureKey
            Log.w(TAG, "NPU unavailable for $modelName; falling back to Vulkan")
            useVulkan("Couldn't start the NPU; using the GPU")
            return
        }
        useVulkan(note)
    }

    private fun useVulkan(note: String?) {
        Waifu2x.useVulkan()
        activeNpu = null
        val label = if (Waifu2x.cpuMode) ProcessingBackend.CPU.label else ProcessingBackend.VULKAN.label
        mutableStatus.value = EngineStatus(backendLabel = label, npuNote = note)
    }

    /**
     * Upscale [input] (not modified, not recycled). Returns null on failure or abort.
     * An NPU failure is retried once on the GPU, which then stays in use for that model.
     */
    @Synchronized
    fun upscale(input: Bitmap, id: Int = -1): Bitmap? {
        if (!isAvailable) return null
        Waifu2x.prepareProcessing()
        pageStarted = true
        val result = Waifu2x.process(input, id)
        val npu = activeNpu
        if (result != null || npu == null || Waifu2x.isAbortRequested()) return result
        Log.w(TAG, "NPU inference failed ($npu); retrying on Vulkan")
        npuFailures += npu
        useVulkan("NPU failed on a page; using the GPU until the app restarts")
        Waifu2x.prepareProcessing()
        return Waifu2x.process(input, id)
    }

    /**
     * Debug builds only: upscale [input] with the LiteRT NPU code path (LiteRT C API + NPU tiling)
     * running on the CPU. Restores Vulkan afterwards. Returns the bitmap or an error message.
     */
    @Synchronized
    fun debugLiteRtCpu(context: Context, config: EngineConfig, input: Bitmap): Pair<Bitmap?, String> {
        check(com.owlynights.mihonlift.BuildConfig.DEBUG)
        val modelName = NpuModels.modelName(config) ?: return null to "No NPU model for this config"
        Waifu2x.setCpuMode(false)
        if (!initModel(context, config)) return null to "Model init failed"
        return try {
            if (!Waifu2x.debugRouteToLiteRtCpu(context.applicationContext, modelName)) return null to "LiteRT CPU init failed"
            Waifu2x.prepareProcessing()
            Waifu2x.process(input) to "LiteRT CPU · $modelName"
        } finally {
            useVulkan(null)
            // The next init() re-selects the configured backend.
            Waifu2x.destroy()
        }
    }

    /**
     * Runs [block] (typically [init] + [upscale]) without another caller re-initializing the engine
     * in between: the worker and the engine test share this one native engine.
     */
    fun <T> exclusive(block: () -> T): T = synchronized(this, block)

    /** May be called from any thread; the running [upscale] returns null soon after. */
    fun abort() {
        if (isAvailable) Waifu2x.abortProcessing()
    }

    /** False between pages: the native counter still holds the previous page's 100 %. */
    @Volatile private var pageStarted = false

    /** (slice index, slice count) while a tall page goes through in slices. */
    @Volatile private var slice: IntArray? = null

    /** A new page is about to be processed: report 0 % until its upscale starts. */
    fun beginPage() {
        pageStarted = false
        slice = null
    }

    /** Progress of a sliced page: [index] of [count] slices; null when done. */
    fun setSlice(index: Int, count: Int) {
        slice = intArrayOf(index, count)
    }

    fun clearSlice() {
        slice = null
    }

    /** Progress of the current page, 0..100: across slices for a tall page. */
    fun progressPercent(): Int {
        if (!isAvailable || !pageStarted) return 0
        val raw = Waifu2x.getProgressPercent().coerceIn(0, 100)
        val s = slice ?: return raw
        return ((s[0] * 100 + raw) / s[1]).coerceIn(0, 100)
    }

    fun scale(input: Bitmap, width: Int, height: Int): Bitmap? =
        if (isAvailable) Waifu2x.scaleBitmapNative(input, width, height) else null

    @Synchronized
    fun release() {
        if (isAvailable) Waifu2x.destroy()
    }
}
