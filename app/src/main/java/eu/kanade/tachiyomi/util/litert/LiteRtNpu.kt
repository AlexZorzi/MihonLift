// Ported from mihon_img_upscale (Apache-2.0), where it was MediaTekNpu. The JNI symbols in
// waifu2x_jni.cpp are named after this package and object: rename both together.
package eu.kanade.tachiyomi.util.litert

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Log
import com.owlynights.mihonlift.BuildConfig
import eu.kanade.tachiyomi.util.npu.NpuModelStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * NPUs reached through LiteRT (MediaTek NeuroPilot, Google Tensor). LiteRT compiles the bundled
 * models on the user's device and owns the compiler cache.
 */
object LiteRtNpu {
    const val CACHE_VERSION = "1"
    private const val RUNTIME_VERSION = "2.4.0"
    private const val TAG = "LiteRtNpu"
    private val mutableStates = MutableStateFlow<Map<String, NpuModelStatus>>(emptyMap())
    val states = mutableStates.asStateFlow()

    /**
     * [libraries] are the vendor's LiteRT compiler plugin and dispatch library (from its
     * litert-npu-runtime-* AAR, or built from LiteRT source for Samsung). LiteRT loads every plugin /
     * dispatch library it finds in the directory it is given, so each vendor gets a directory holding
     * only its own (see [libraryDir]).
     */
    enum class Vendor(val id: String, val label: String, private val cacheRoot: String, val libraries: List<String>) {
        MEDIATEK(
            "mediatek",
            "MediaTek NPU",
            "mediatek-npu",
            listOf("libLiteRtCompilerPlugin_MediaTek.so", "libLiteRtDispatch_MediaTek.so"),
        ),

        /** Tensor G3 and newer (Pixel 8+); the runtime talks to the firmware's libedgetpu_litert.so. */
        GOOGLE_TENSOR(
            "google_tensor",
            "Google Tensor NPU",
            "google-tensor-npu",
            listOf("libLiteRtCompilerPlugin_google_tensor.so", "libLiteRtDispatch_GoogleTensor.so"),
        ),

        /**
         * Exynos 2500 / 2600. Not on Maven: the adapters are built from LiteRT source and, like the
         * AI LiteCore compiler they load by name, only packaged when the SDK is present at build time
         * (see app/build.gradle.kts). The dispatch library talks to the firmware's libenn_public_api_cpp.so.
         */
        SAMSUNG(
            "samsung",
            "Exynos NPU",
            "samsung-npu",
            listOf("libLiteRtCompilerPlugin_Samsung.so", "libLiteRtDispatch_Samsung.so"),
        ),
        ;

        /** False when this build was made without the vendor's libraries (Samsung without its SDK). */
        fun isPackaged(context: Context): Boolean =
            libraries.all { File(context.applicationInfo.nativeLibraryDir, it).isFile }

        fun modelRoot(cpuValidationOnly: Boolean) = if (cpuValidationOnly) "litert-cpu-validation" else cacheRoot
    }

    init {
        runCatching { System.loadLibrary("waifu2x-jni") }
    }

    private val socVendor: Vendor? by lazy {
        val vendor = when {
            Build.VERSION.SDK_INT < 31 || Build.SUPPORTED_ABIS.firstOrNull() != "arm64-v8a" -> null
            Build.SOC_MANUFACTURER.contains("mediatek", ignoreCase = true) ||
                Build.HARDWARE.startsWith("mt", ignoreCase = true) -> Vendor.MEDIATEK
            // Tensor G1 / G2 phones have no LiteRT driver; the library is the reliable marker.
            Build.SOC_MANUFACTURER.equals("google", ignoreCase = true) &&
                File(TENSOR_DRIVER).exists() -> Vendor.GOOGLE_TENSOR
            // SOC_MODEL is e.g. "s5e9955"; LiteRT's Samsung plugin supports E9955 and E9965 only.
            Build.SOC_MANUFACTURER.equals("samsung", ignoreCase = true) &&
                SAMSUNG_SOCS.any { Build.SOC_MODEL.contains(it, ignoreCase = true) } -> Vendor.SAMSUNG
            else -> null
        }
        // Build.SOC_* only exist from Android 12: reading them earlier throws NoSuchFieldError.
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE
        Log.i(TAG, "SoC $soc: ${vendor?.label ?: "no LiteRT NPU"}")
        vendor
    }

    private const val TENSOR_DRIVER = "/vendor/lib64/libedgetpu_litert.so"
    private val SAMSUNG_SOCS = listOf("9955", "9965")

    /** The LiteRT NPU of this device that this build can drive, or null. */
    fun deviceVendor(context: Context): Vendor? = socVendor?.takeIf { it.isPackaged(context) }

    fun isActive(): Boolean = runCatching { nativeIsActive() }.getOrDefault(false)

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                hash.update(buffer, 0, size)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    /** Blocks during compilation. Failed models are retried only by an explicit UI request. */
    @Synchronized
    fun prepare(context: Context, modelName: String, retry: Boolean = false): File? =
        prepareInternal(context, modelName, retry, cpuValidationOnly = false)

    /** Exercises the same C ABI and tile implementation on test devices without a LiteRT NPU. */
    @Synchronized
    internal fun prepareForCpuValidation(context: Context, modelName: String): File? {
        check(BuildConfig.DEBUG)
        return prepareInternal(context, modelName, retry = true, cpuValidationOnly = true)
    }

    @Synchronized
    fun initialize(context: Context, modelName: String, retry: Boolean = false): Boolean {
        val model = prepare(context, modelName, retry) ?: return false
        val vendor = deviceVendor(context) ?: return false
        val error = runCatching {
            configure(context, vendor, modelName, model, cpuTest = false, prepareOnly = false)
        }.getOrElse { it.message ?: "Unable to initialize ${vendor.label}" }
        if (error.isNotEmpty()) {
            mutableStates.update { it + (modelName to NpuModelStatus.Failed(error)) }
            return false
        }
        return isActive()
    }

    /**
     * A directory holding only [vendor]'s plugin and dispatch library, as symlinks into the APK's
     * extracted native libraries. Relinked when an app update moves nativeLibraryDir.
     */
    private fun libraryDir(context: Context, vendor: Vendor?): File {
        val dir = File(context.noBackupFilesDir, "litert-vendor/${vendor?.id ?: "none"}")
        check(dir.isDirectory || dir.mkdirs()) { "Unable to create LiteRT library directory" }
        val wanted = vendor?.libraries.orEmpty()
        dir.listFiles()?.filter { it.name !in wanted }?.forEach { it.delete() }
        val native = context.applicationInfo.nativeLibraryDir
        for (name in wanted) {
            val target = File(native, name)
            check(target.isFile) { "${vendor!!.label} runtime is missing ($name)" }
            val link = File(dir, name)
            val current = runCatching { Os.readlink(link.path) }.getOrNull()
            if (current != target.path) {
                link.delete()
                Os.symlink(target.path, link.path)
            }
        }
        return dir
    }

    private fun configure(context: Context, vendor: Vendor?, name: String, file: File, cpuTest: Boolean, prepareOnly: Boolean): String {
        val scale = if ("-x3-" in name) 3 else 2
        val padding = when {
            name.startsWith("realcugan-") -> if (scale == 3) 14 else 18
            name.startsWith("realesrgan-general-") -> 32
            name.startsWith("realesrgan-") -> 16
            name.startsWith("span-") -> 24
            else -> 10
        }
        val cache = File(file.parentFile, "compiler-cache")
        check(cache.isDirectory || cache.mkdirs()) { "Unable to create compiler cache" }
        return nativeInitialize(
            file.absolutePath,
            cache.absolutePath,
            // CPU validation needs no vendor libraries: give it an empty directory.
            libraryDir(context, if (cpuTest) null else vendor).absolutePath,
            vendor?.label ?: "NPU",
            scale,
            padding,
            cpuTest,
            prepareOnly,
        )
    }

    private fun prepareInternal(
        context: Context,
        modelName: String,
        retry: Boolean,
        cpuValidationOnly: Boolean,
    ): File? {
        if (!cpuValidationOnly && mutableStates.value[modelName] is NpuModelStatus.Failed && !retry) return null
        return runCatching {
            val vendor = deviceVendor(context)
            check(cpuValidationOnly || vendor != null) { "This device has no supported LiteRT NPU" }
            val manifest = JSONObject(
                context.assets.open("litert-models/manifest.json").bufferedReader().use { it.readText() },
            )
            // Bundled (Real-CUGAN SE) or downloaded with its model (ModelStore).
            val downloaded = com.owlynights.mihonlift.engine.ModelStore.file(context, "litert-models/$modelName.tflite")
            require(modelName.matches(Regex("[a-z0-9-]+")) && (manifest.has(modelName) || downloaded != null)) { "Unknown LiteRT model" }
            val modelHash = if (manifest.has(modelName)) {
                manifest.getString(modelName)
            } else {
                requireNotNull(com.owlynights.mihonlift.engine.ModelStore.sha256(context, "litert-models/$modelName.tflite"))
            }
            val identity = listOf(
                CACHE_VERSION,
                RUNTIME_VERSION,
                modelHash,
                Build.FINGERPRINT,
                Build.SUPPORTED_ABIS.first(),
            ).joinToString("|")
            val key = digest(identity.toByteArray()).take(32)
            val root = (vendor ?: Vendor.MEDIATEK).modelRoot(cpuValidationOnly)
            val directory = File(context.noBackupFilesDir, "$root/$modelName/$key")
            check(directory.isDirectory || directory.mkdirs()) { "Unable to create model directory" }
            val model = File(directory, "model.tflite")
            if (!model.isFile || digest(model) != modelHash) {
                val pending = File(directory, "model.tflite.partial")
                try {
                    (downloaded?.inputStream() ?: context.assets.open("litert-models/$modelName.tflite")).use { input ->
                        pending.outputStream().use(input::copyTo)
                    }
                    check(digest(pending) == modelHash) { "LiteRT model checksum mismatch" }
                    check(!model.exists() || model.delete()) { "Unable to replace model" }
                    check(pending.renameTo(model)) { "Unable to commit model" }
                } finally {
                    pending.delete()
                }
            }
            if (!cpuValidationOnly && mutableStates.value[modelName] is NpuModelStatus.Ready) return@runCatching model
            if (!cpuValidationOnly) mutableStates.update { it + (modelName to NpuModelStatus.Preparing) }
            val error = configure(context, vendor, modelName, model, cpuValidationOnly, prepareOnly = !cpuValidationOnly)
            check(error.isEmpty()) { error }
            if (!cpuValidationOnly) mutableStates.update { it + (modelName to NpuModelStatus.Ready(model)) }
            directory.parentFile?.listFiles()?.filter {
                it.isDirectory && it != directory
            }?.forEach { it.deleteRecursively() }
            model
        }.onFailure { error ->
            Log.w(TAG, "Unable to prepare $modelName; enhancement skipped", error)
            if (!cpuValidationOnly) {
                mutableStates.update { it + (modelName to NpuModelStatus.Failed(error.message.orEmpty())) }
            }
        }.getOrNull()
    }

    private external fun nativeInitialize(
        model: String,
        cache: String,
        libraries: String,
        label: String,
        scale: Int,
        padding: Int,
        cpuTest: Boolean,
        prepareOnly: Boolean,
    ): String
    private external fun nativeIsActive(): Boolean
}
