package com.owlynights.mihonlift.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.storage.ChapterIo
import com.owlynights.mihonlift.storage.ImageFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/** Mihon keeps covers in its private storage, so the library uses each manga's first page instead. */
class CoverCache(context: Context, private val container: AppContainer) {
    private val dir = File(context.cacheDir, "covers").apply { mkdirs() }
    private val memory = LruCache<String, ImageBitmap>(64)
    private val gate = Semaphore(2)

    suspend fun cover(mangaKey: String, chapters: List<ChapterEntity>): ImageBitmap? {
        memory.get(mangaKey)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                memory.get(mangaKey)?.let { return@withPermit it }
                val file = File(dir, ChapterIo.key(mangaKey) + ".jpg")
                val bmp = if (file.exists()) {
                    BitmapFactory.decodeFile(file.absolutePath)
                } else {
                    val first = chapters.sortedWith { a, b -> ImageFiles.compareNatural(a.name, b.name) }.firstOrNull() ?: return@withPermit null
                    val io = container.chapterIo() ?: return@withPermit null
                    val bytes = io.firstPageBytes(first.type, first.documentId)
                    android.util.Log.d("CoverCache", "first page of ${first.relPath}: ${bytes?.size} bytes")
                    bytes ?: return@withPermit null
                    decodeThumb(bytes, 360)?.also { b ->
                        runCatching { file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
                    }
                }
                bmp?.asImageBitmap()?.also { memory.put(mangaKey, it) }
            }
        }
    }

    companion object {
        fun decodeThumb(bytes: ByteArray, targetWidth: Int): Bitmap? = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
                val w = info.size.width
                if (w > targetWidth) {
                    val h = (info.size.height.toLong() * targetWidth / w).toInt().coerceAtLeast(1)
                    d.setTargetSize(targetWidth, h)
                }
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.onFailure { android.util.Log.w("CoverCache", "decode failed (${bytes.size} bytes)", it) }.getOrNull()
    }
}
