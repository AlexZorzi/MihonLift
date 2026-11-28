package com.owlynights.mihonlift.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.storage.ChapterIo
import com.owlynights.mihonlift.storage.ImageFiles
import com.owlynights.mihonlift.storage.MihonCovers
import com.owlynights.mihonlift.storage.MihonLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer

/**
 * Library covers. Mihon keeps its covers in private storage, so the cover URL comes from Mihon's
 * backup ([MihonCovers]) and is downloaded once. Manga missing from the backup (not in Mihon's
 * library, custom cover, no backup yet) use their first page instead.
 */
class CoverCache(context: Context, private val container: AppContainer) {
    private val dir = File(context.cacheDir, "covers").apply { mkdirs() }
    private val memory = LruCache<String, ImageBitmap>(64)
    private val gate = Semaphore(2)
    private var mihon: Pair<MihonLocation, MihonCovers>? = null

    suspend fun cover(mangaKey: String, chapters: List<ChapterEntity>): ImageBitmap? {
        memory.get(mangaKey)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                memory.get(mangaKey)?.let { return@withPermit it }
                val bmp = mihonCover(mangaKey, chapters) ?: firstPageCover(mangaKey, chapters)
                bmp?.asImageBitmap()?.also { memory.put(mangaKey, it) }
            }
        }
    }

    private suspend fun mihonCover(mangaKey: String, chapters: List<ChapterEntity>): Bitmap? {
        val any = chapters.firstOrNull() ?: return null
        val url = mihonCovers()?.coverUrl(any.source, any.manga) ?: return null
        // Keyed by URL too, so a cover changed in Mihon is fetched again.
        val prefix = ChapterIo.key(mangaKey) + "-m"
        val file = File(dir, "$prefix-${ChapterIo.key(url).take(12)}.jpg")
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.let { return it }
        val bytes = download(url) ?: return null
        val bmp = decodeThumb(bytes, THUMB_WIDTH) ?: return null
        dir.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() }
        runCatching { file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        return bmp
    }

    private suspend fun mihonCovers(): MihonCovers? {
        val loc = container.location() ?: return null
        synchronized(this) {
            mihon?.let { if (it.first === loc) return it.second }
            val covers = MihonCovers(loc)
            mihon = Pair(loc, covers)
            return covers
        }
    }

    private suspend fun firstPageCover(mangaKey: String, chapters: List<ChapterEntity>): Bitmap? {
        val file = File(dir, ChapterIo.key(mangaKey) + ".jpg")
        if (file.exists()) return BitmapFactory.decodeFile(file.absolutePath)
        val first = chapters.sortedWith { a, b -> ImageFiles.compareNatural(a.name, b.name) }.firstOrNull() ?: return null
        val io = container.chapterIo() ?: return null
        val bytes = io.firstPageBytes(first.type, first.documentId) ?: return null
        return decodeThumb(bytes, THUMB_WIDTH)?.also { b ->
            runCatching { file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
        }
    }

    private fun download(url: String): ByteArray? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "Cover download failed: HTTP ${conn.responseCode}")
                null
            } else {
                conn.inputStream.use { it.readBytes() }
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        Log.w(TAG, "Cover download failed", e)
        null
    }

    companion object {
        private const val TAG = "CoverCache"
        private const val THUMB_WIDTH = 360
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"

        fun decodeThumb(bytes: ByteArray, targetWidth: Int): Bitmap? = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
                val w = info.size.width
                if (w > targetWidth) {
                    val h = (info.size.height.toLong() * targetWidth / w).toInt().coerceAtLeast(1)
                    d.setTargetSize(targetWidth, h)
                }
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.onFailure { Log.w(TAG, "decode failed (${bytes.size} bytes)", it) }.getOrNull()
    }
}
