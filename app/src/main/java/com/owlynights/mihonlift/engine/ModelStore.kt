package com.owlynights.mihonlift.engine

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import com.owlynights.mihonlift.i18n.localized

/**
 * Upscaling models other than the built-in Real-CUGAN SE, downloaded from this repository's
 * models release (built from the "models" branch). assets/model-catalog.json pins that release:
 * one zip per model and processor type (GPU, Qualcomm NPU, LiteRT NPU), each zip and every file in
 * it checked by SHA-256. Files are unpacked under the same paths the APK's assets use, so the
 * engine loads a downloaded model like a bundled one.
 */
object ModelStore {

    private const val TAG = "ModelStore"
    private const val BASE_URL = "https://github.com/AlexZorzi/MihonLift/releases/download/"

    enum class Kind(val key: String) { GPU("gpu"), QUALCOMM("qualcomm"), LITERT("litert") }

    data class Pack(val asset: String, val size: Long, val sha256: String, val files: Map<String, String>, val unpacked: Long)

    data class Model(val id: String, val name: String, val license: String, val packs: Map<Kind, Pack>)

    data class Catalog(val release: String, val models: Map<String, Model>)

    /** A download in progress: bytes of this model's zips for this phone. */
    data class Progress(val modelId: String, val name: String, val done: Long, val total: Long)

    private val mutableProgress = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val progress: StateFlow<Map<String, Progress>> = mutableProgress.asStateFlow()

    /** Bumped whenever a model is installed or deleted, so screens re-read what is available. */
    private val mutableVersion = MutableStateFlow(0)
    val version: StateFlow<Int> = mutableVersion.asStateFlow()

    @Volatile private var catalog: Catalog? = null

    fun catalog(context: Context): Catalog = catalog ?: synchronized(this) {
        catalog ?: runCatching { parse(context.assets.open("model-catalog.json").bufferedReader().use { it.readText() }) }
            .onFailure { Log.e(TAG, "No model catalog", it) }
            .getOrDefault(Catalog("", emptyMap()))
            .also { catalog = it }
    }

    private fun parse(text: String): Catalog {
        val json = JSONObject(text)
        val models = json.getJSONObject("models")
        return Catalog(
            json.getString("release"),
            models.keys().asSequence().associateWith { id ->
                val m = models.getJSONObject(id)
                val packs = m.getJSONObject("packs")
                Model(
                    id = id,
                    name = m.getString("name"),
                    license = m.getString("license"),
                    packs = Kind.entries.filter { packs.has(it.key) }.associateWith { kind ->
                        val p = packs.getJSONObject(kind.key)
                        val files = p.getJSONObject("files")
                        Pack(
                            asset = p.getString("asset"),
                            size = p.getLong("size"),
                            sha256 = p.getString("sha256"),
                            files = files.keys().asSequence().associateWith { files.getString(it) },
                            unpacked = p.getLong("unpacked"),
                        )
                    },
                )
            },
        )
    }

    // Not "models": that folder holds the bundled models unpacked from the APK.
    fun directory(context: Context): File = File(context.noBackupFilesDir, "downloaded-models").apply { mkdirs() }

    private fun marker(context: Context, pack: Pack) = File(directory(context), ".installed/${pack.asset}")

    private fun isInstalled(context: Context, pack: Pack): Boolean =
        marker(context, pack).let { it.isFile && it.readText() == pack.sha256 }

    /** The processor types this phone can use: always the GPU, plus its NPU when it has one. */
    fun kinds(context: Context): List<Kind> = buildList {
        add(Kind.GPU)
        when (UpscaleEngine.deviceNpu(context.applicationContext)) {
            is DeviceNpu.Qualcomm -> add(Kind.QUALCOMM)
            DeviceNpu.MediaTek, DeviceNpu.GoogleTensor, DeviceNpu.Exynos -> add(Kind.LITERT)
            DeviceNpu.None -> Unit
        }
    }

    private fun packsFor(context: Context, modelId: String): List<Pack> {
        val model = catalog(context).models[modelId] ?: return emptyList()
        return kinds(context).mapNotNull { model.packs[it] }
    }

    /** Download size of [modelId] on this phone (GPU + its NPU), what's left to fetch included. */
    fun downloadSize(context: Context, modelId: String): Long = packsFor(context, modelId).sumOf { it.size }

    fun isDownloadable(context: Context, modelId: String): Boolean = modelId in catalog(context).models

    /** Usable: the GPU files are here (the NPU files are optional: without them it runs on the GPU). */
    fun isInstalled(context: Context, modelId: String): Boolean {
        val gpu = catalog(context).models[modelId]?.packs?.get(Kind.GPU) ?: return false
        return isInstalled(context, gpu)
    }

    /** Space used by [modelId]'s installed files. */
    fun installedBytes(context: Context, modelId: String): Long {
        val model = catalog(context).models[modelId] ?: return 0
        return model.packs.values.filter { isInstalled(context, it) }.sumOf { it.unpacked }
    }

    fun installedBytes(context: Context): Long = catalog(context).models.keys.sumOf { installedBytes(context, it) }

    /** A downloaded file at [path] (e.g. "qnn-models/span-nomosuni-x2.dlc"), or null. */
    fun file(context: Context, path: String): File? {
        val pack = catalog(context).models.values.asSequence().flatMap { it.packs.values }.firstOrNull { path in it.files }
            ?: return null
        return File(directory(context), path).takeIf { isInstalled(context, pack) && it.isFile }
    }

    /** SHA-256 of a downloadable file, from the catalog. */
    fun sha256(context: Context, path: String): String? =
        catalog(context).models.values.firstNotNullOfOrNull { m -> m.packs.values.firstNotNullOfOrNull { it.files[path] } }

    /** The folder of a downloaded GPU model ("realcugan-pro-models", "mangajanai", …), or null. */
    fun gpuDirectory(context: Context, assetPath: String): File? {
        val prefix = "${assetPath.trimEnd('/')}/"
        val pack = catalog(context).models.values.mapNotNull { it.packs[Kind.GPU] }
            .firstOrNull { p -> p.files.keys.any { it.startsWith(prefix) } } ?: return null
        return File(directory(context), assetPath).takeIf { isInstalled(context, pack) && it.isDirectory }
    }

    /**
     * Downloads and installs whatever [modelId] still needs on this phone. Blocking: call from a
     * worker. Throws IOException with a short reason; [isStopped] cancels between chunks.
     */
    fun download(context: Context, modelId: String, isStopped: () -> Boolean = { false }) {
        val release = catalog(context).release
        val packs = packsFor(context, modelId).filterNot { isInstalled(context, it) }
        if (packs.isEmpty()) return
        val total = packs.sumOf { it.size }
        var done = 0L
        val name = catalog(context).models[modelId]?.name ?: modelId
        fun report(bytes: Long) = mutableProgress.update { it + (modelId to Progress(modelId, name, done + bytes, total)) }
        report(0)
        try {
            for (pack in packs) {
                val zip = File(directory(context), ".partial/${pack.asset}").apply { parentFile?.mkdirs() }
                fetch(BASE_URL + "$release/${pack.asset}", zip, pack.size, isStopped, ::report)
                if (sha256(zip) != pack.sha256) {
                    zip.delete()
                    throw IOException("${pack.asset} failed its checksum")
                }
                install(context, pack, zip)
                zip.delete()
                done += pack.size
                report(0)
            }
            Log.i(TAG, "Installed $modelId (${packs.joinToString { it.asset }})")
        } finally {
            mutableProgress.update { it - modelId }
            mutableVersion.update { it + 1 }
        }
    }

    /** Resumes a partial download with an HTTP Range request when the server allows it. */
    private fun fetch(url: String, target: File, size: Long, isStopped: () -> Boolean, progress: (Long) -> Unit) {
        var have = if (target.isFile && target.length() < size) target.length() else 0L
        if (target.length() > size) target.delete()
        if (have == 0L && target.length() == size) return progress(size)
        var location = URL(url)
        var redirects = 0
        var connection: HttpURLConnection
        while (true) {
            connection = (location.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MihonLift")
                if (have > 0) setRequestProperty("Range", "bytes=$have-")
            }
            val code = connection.responseCode
            // GitHub redirects to its download host; follow by hand, HTTPS only.
            if (code in 300..399 && redirects++ < 5) {
                val next = URL(location, connection.getHeaderField("Location") ?: throw IOException("Bad redirect"))
                connection.disconnect()
                if (next.protocol != "https") throw IOException("Refusing a non-HTTPS download")
                location = next
                continue
            }
            when (code) {
                206 -> Unit
                200 -> have = 0 // no resume: start over
                else -> throw IOException("HTTP $code for ${target.name}")
            }
            break
        }
        try {
            connection.inputStream.use { input ->
                FileOutputStream(target, have > 0).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var read = have
                    progress(read)
                    while (true) {
                        if (isStopped()) throw CancellationException("Download stopped")
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        read += n
                        if (read > size) throw IOException("${target.name} is larger than expected")
                        progress(read)
                    }
                    if (read != size) throw IOException("${target.name} ended early")
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun install(context: Context, pack: Pack, zip: File) {
        val root = directory(context)
        val staging = File(root, ".partial/${pack.asset}.d").apply { deleteRecursively(); mkdirs() }
        try {
            val seen = HashSet<String>()
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                while (true) {
                    val entry = z.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name
                    val expected = pack.files[name] ?: throw IOException("Unexpected file $name in ${pack.asset}")
                    val out = File(staging, name)
                    // Catalog paths only (no "..", no absolute paths).
                    if (!out.canonicalPath.startsWith(staging.canonicalPath + File.separator)) throw IOException("Bad path $name")
                    out.parentFile?.mkdirs()
                    val digest = MessageDigest.getInstance("SHA-256")
                    out.outputStream().use { o ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val n = z.read(buffer)
                            if (n < 0) break
                            o.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                        }
                    }
                    if (hex(digest.digest()) != expected) throw IOException("$name failed its checksum")
                    seen += name
                }
            }
            if (seen != pack.files.keys) throw IOException("${pack.asset} is incomplete")
            for (name in seen) {
                val target = File(root, name).apply { parentFile?.mkdirs() }
                target.delete()
                if (!File(staging, name).renameTo(target)) throw IOException("Couldn't install $name")
            }
            marker(context, pack).apply { parentFile?.mkdirs() }.writeText(pack.sha256)
        } finally {
            staging.deleteRecursively()
        }
    }

    fun delete(context: Context, modelId: String) {
        val model = catalog(context).models[modelId] ?: return
        for (pack in model.packs.values) {
            marker(context, pack).delete()
            pack.files.keys.forEach { File(directory(context), it).delete() }
            File(directory(context), ".partial/${pack.asset}").delete()
        }
        // Compiled NPU contexts of this model are rebuilt if it is downloaded again.
        mutableVersion.update { it + 1 }
    }

    fun deleteAll(context: Context) {
        catalog(context).models.keys.forEach { delete(context, it) }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /**
     * Up to 1.0.1 every model was in the APK and unpacked to noBackupFilesDir/models before use.
     * Only Real-CUGAN SE still is: remove the other unpacked copies (they are downloads now).
     */
    fun removeOldBundledCopies(context: Context) {
        val old = File(context.noBackupFilesDir, "models")
        for (dir in listOf("realcugan-pro-models", "realesrgan-models", "span-nomosuni", "waifu2x-models", "illustrationjanai")) {
            File(old, dir).takeIf { it.exists() }?.let { if (it.deleteRecursively()) Log.i(TAG, "Removed old unpacked copy of $dir") }
        }
        // Test builds kept MangaJaNai flat in downloaded-models/; it now lives in downloaded-models/mangajanai/.
        directory(context).listFiles().orEmpty().filter { it.isFile && it.name.startsWith("mangajanai-x2-") }.forEach { it.delete() }
    }

    // --- Background downloads ---

    fun workName(modelId: String) = "model-download-$modelId"

    /** Queues a background download of [modelId] (kept if one is already queued). */
    fun enqueue(context: Context, modelId: String, wifiOnly: Boolean) {
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL to modelId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .addTag(ModelDownloadWorker.TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(modelId), ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context, modelId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(modelId))
    }
}

/** Downloads one model in the background, with a progress notification; retried when the network drops. */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_MODEL) ?: return Result.failure()
        val name = ModelStore.catalog(applicationContext).models[id]?.name ?: return Result.failure()
        com.owlynights.mihonlift.work.Notifications.createChannels(applicationContext)
        runCatching { setForeground(foregroundInfo(name, 0, 0)) }.onFailure { Log.w(TAG, "No foreground for download", it) }
        var last = 0L
        return coroutineScope {
            // Progress notification, at most once a second.
            val watcher = launch {
                ModelStore.progress.collect { map ->
                    val p = map[id] ?: return@collect
                    val now = System.currentTimeMillis()
                    if (now - last < 1000) return@collect
                    last = now
                    runCatching { setForeground(foregroundInfo(name, p.done, p.total)) }
                }
            }
            try {
                withContext(Dispatchers.IO) { ModelStore.download(applicationContext, id, isStopped = { isStopped }) }
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Download of $id failed (attempt $runAttemptCount)", e)
                if (runAttemptCount < 5) Result.retry() else Result.failure(workDataOf(KEY_ERROR to (e.message ?: e.javaClass.simpleName)))
            } finally {
                watcher.cancel()
            }
        }
    }

    private fun foregroundInfo(name: String, done: Long, total: Long): ForegroundInfo {
        val loc = applicationContext.localized()
        val n = androidx.core.app.NotificationCompat.Builder(applicationContext, com.owlynights.mihonlift.work.Notifications.CHANNEL_UPSCALE)
            .setSmallIcon(com.owlynights.mihonlift.R.drawable.ic_notification)
            .setContentTitle(loc.getString(com.owlynights.mihonlift.R.string.models_notif_downloading, name))
            .setContentText(
                if (total > 0) {
                    loc.getString(
                        com.owlynights.mihonlift.R.string.update_progress,
                        com.owlynights.mihonlift.ui.components.formatBytes(done),
                        com.owlynights.mihonlift.ui.components.formatBytes(total),
                    )
                } else {
                    null
                },
            )
            .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(com.owlynights.mihonlift.work.Notifications.ID_MODEL_DOWNLOAD, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val KEY_MODEL = "model"
        const val KEY_ERROR = "error"
        const val TAG = "ModelDownload"
    }
}

/** MangaJaNai V1 ships one model per original page height; pick it like MangaJaNaiConverterGui. */
object MangaJaNai {
    // Height bands of MangaJaNaiConverterGui's default workflow, by the original page height.
    private val bands = listOf(
        1250 to "1200p",
        1350 to "1300p",
        1450 to "1400p",
        1550 to "1500p",
        1760 to "1600p",
        1984 to "1920p",
        Int.MAX_VALUE to "2048p",
    )

    fun variant(pageHeight: Int): String = bands.first { pageHeight <= it.first }.second

    fun stem(pageHeight: Int): String = "mangajanai-x2-${variant(pageHeight)}"
}
