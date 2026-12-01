package com.owlynights.mihonlift.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Models too large for the APK (MangaJaNai's seven height versions), downloaded on first use from
 * this repository's "models" release and checked against assets/downloadable-models.json.
 */
object ModelStore {

    /** A pre-release, so it never becomes the "latest" release the update check reads. */
    const val RELEASE_TAG = "models-v1"
    private const val BASE_URL = "https://github.com/AlexZorzi/MihonLift/releases/download/$RELEASE_TAG/"
    private const val TAG = "ModelStore"

    data class Entry(val sha256: String, val size: Long)

    /** A download in progress, for the queue screen and the engine test. */
    data class Download(val label: String, val done: Long, val total: Long)

    private val mutableDownload = MutableStateFlow<Download?>(null)
    val download: StateFlow<Download?> = mutableDownload.asStateFlow()

    @Volatile private var catalog: Map<String, Entry>? = null

    fun catalog(context: Context): Map<String, Entry> = catalog ?: synchronized(this) {
        catalog ?: runCatching {
            val json = JSONObject(context.assets.open("downloadable-models.json").bufferedReader().use { it.readText() })
            json.keys().asSequence().associateWith { name ->
                json.getJSONObject(name).let { Entry(it.getString("sha256"), it.getLong("size")) }
            }
        }.onFailure { Log.w(TAG, "No model catalog", it) }.getOrDefault(emptyMap()).also { catalog = it }
    }

    // Not "models": that folder holds the bundled models unpacked from the APK.
    fun directory(context: Context): File = File(context.noBackupFilesDir, "downloaded-models").apply { mkdirs() }

    fun file(context: Context, name: String): File = File(directory(context), name)

    /** Downloaded and complete (checked against the catalog when it was downloaded). */
    fun isReady(context: Context, name: String): Boolean {
        val entry = catalog(context)[name] ?: return false
        return file(context, name).length() == entry.size
    }

    /**
     * Downloads whichever of [names] are missing. Blocking: call off the main thread. Throws
     * IOException with a short reason when a file can't be fetched or doesn't match the catalog.
     */
    @Synchronized
    fun ensure(context: Context, names: List<String>, label: String) {
        val missing = names.filterNot { isReady(context, it) }
        if (missing.isEmpty()) return
        val entries = catalog(context)
        val total = missing.sumOf { entries[it]?.size ?: throw IOException("Unknown model file $it") }
        var done = 0L
        mutableDownload.value = Download(label, 0, total)
        try {
            for (name in missing) {
                val entry = entries.getValue(name)
                fetch(name, entry, file(context, name)) { bytes ->
                    mutableDownload.value = Download(label, done + bytes, total)
                }
                done += entry.size
            }
            Log.i(TAG, "Downloaded $label (${missing.joinToString()}, $total bytes)")
        } finally {
            mutableDownload.value = null
        }
    }

    private fun fetch(name: String, entry: Entry, target: File, progress: (Long) -> Unit) {
        val partial = File(target.parentFile, "$name.partial")
        val digest = MessageDigest.getInstance("SHA-256")
        var url = URL(BASE_URL + name)
        // GitHub answers with a redirect to its download host; follow it by hand (HTTPS only).
        var connection: HttpURLConnection
        var redirects = 0
        while (true) {
            connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MihonLift")
            }
            val code = connection.responseCode
            if (code in 300..399 && redirects++ < 5) {
                val next = URL(url, connection.getHeaderField("Location") ?: throw IOException("Bad redirect"))
                connection.disconnect()
                if (next.protocol != "https") throw IOException("Refusing a non-HTTPS download")
                url = next
                continue
            }
            if (code != 200) throw IOException("HTTP $code for $name")
            break
        }
        try {
            var read = 0L
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        read += n
                        if (read > entry.size) throw IOException("$name is larger than expected")
                        progress(read)
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (read != entry.size || hash != entry.sha256) throw IOException("$name failed its checksum")
            if (!partial.renameTo(target)) throw IOException("Couldn't save $name")
        } finally {
            connection.disconnect()
            partial.delete()
        }
    }

    fun downloadedBytes(context: Context): Long = directory(context).listFiles().orEmpty().sumOf { it.length() }

    fun deleteAll(context: Context) {
        directory(context).listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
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
