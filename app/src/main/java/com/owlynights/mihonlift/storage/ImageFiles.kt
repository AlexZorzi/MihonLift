package com.owlynights.mihonlift.storage

import android.graphics.Bitmap
import java.io.InputStream

/** Same idea as Mihon's ImageUtil.isImage: known image extension, or the content sniffs as an image. */
object ImageFiles {

    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heif", "heic", "jxl", "jp2", "jpx", "bmp")

    const val MARKER_NAME = ".upscaled.json"

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun hasImageExtension(name: String): Boolean = extension(name) in IMAGE_EXTENSIONS

    /** Checks the extension first, then (only for unknown extensions) the magic bytes. */
    fun isImage(name: String, open: (() -> InputStream)? = null): Boolean {
        if (name == MARKER_NAME) return false
        if (hasImageExtension(name)) return true
        val ext = extension(name)
        // Cheap reject for the common non-image files in a chapter.
        if (ext == "xml" || ext == "json" || ext == "txt" || ext == "nomedia") return false
        if (open == null) return false
        return try {
            open().use { sniff(it) != null }
        } catch (e: Exception) {
            false
        }
    }

    fun sniff(input: InputStream): String? {
        val b = ByteArray(32)
        var n = 0
        while (n < b.size) {
            val r = input.read(b, n, b.size - n)
            if (r <= 0) break
            n += r
        }
        return sniff(b, n)
    }

    fun sniff(b: ByteArray, n: Int = b.size): String? {
        fun at(i: Int) = if (i < n) b[i].toInt() and 0xFF else -1
        fun ascii(off: Int, s: String) = s.indices.all { at(off + it) == s[it].code }
        return when {
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> "jpg"
            at(0) == 0x89 && ascii(1, "PNG") -> "png"
            ascii(0, "GIF8") -> "gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> "webp"
            ascii(4, "ftyp") && (ascii(8, "avif") || ascii(8, "avis")) -> "avif"
            ascii(4, "ftyp") && (ascii(8, "heic") || ascii(8, "heix") || ascii(8, "mif1") || ascii(8, "msf1")) -> "heif"
            (at(0) == 0xFF && at(1) == 0x0A) || (at(4) == 0x4A && at(5) == 0x58 && at(6) == 0x4C) -> "jxl"
            at(0) == 0x42 && at(1) == 0x4D -> "bmp"
            else -> null
        }
    }

    /** Case-insensitive natural order, like Mihon's compareToCaseInsensitiveNaturalOrder. */
    val naturalOrder: Comparator<String> = Comparator { a, b -> compareNatural(a, b) }

    fun compareNatural(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val si = i
                val sj = j
                while (i < a.length && a[i].isDigit()) i++
                while (j < b.length && b[j].isDigit()) j++
                val na = a.substring(si, i).trimStart('0')
                val nb = b.substring(sj, j).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}

/** How an upscaled page is written. The format follows the original extension. */
data class OutputFormat(val name: String, val format: Bitmap.CompressFormat, val maxDimension: Int) {
    val extension: String get() = ImageFiles.extension(name)

    /** JPEG with a .jpg name: for pages taller than WebP allows (16383 px). */
    fun asJpeg(): OutputFormat = OutputFormat("${name.substringBeforeLast('.', name)}.jpg", Bitmap.CompressFormat.JPEG, JPEG_MAX)

    companion object {
        private const val WEBP_MAX = 16383
        private const val JPEG_MAX = 65500

        /**
         * Returns null when the page must not be re-encoded (animated GIF).
         * Formats Android cannot encode (AVIF, HEIF, JXL, ...) are written as WebP with a .webp name.
         */
        /** Lossy WebP; WEBP_LOSSY only exists from Android 11, the older WEBP is lossy below 100 quality. */
        private val WEBP_LOSSY: Bitmap.CompressFormat =
            if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP

        fun forPage(name: String, sniffed: String?, convertPngToWebp: Boolean): OutputFormat? {
            val ext = ImageFiles.extension(name).takeIf { it in ImageFiles.IMAGE_EXTENSIONS } ?: sniffed
            val base = name.substringBeforeLast('.', name)
            return when (ext) {
                "jpg", "jpeg" -> OutputFormat(name, Bitmap.CompressFormat.JPEG, JPEG_MAX)
                "webp" -> OutputFormat(name, WEBP_LOSSY, WEBP_MAX)
                "png" -> if (convertPngToWebp) {
                    OutputFormat("$base.webp", WEBP_LOSSY, WEBP_MAX)
                } else {
                    OutputFormat(name, Bitmap.CompressFormat.PNG, JPEG_MAX)
                }
                "gif" -> null
                null -> null
                else -> OutputFormat("$base.webp", WEBP_LOSSY, WEBP_MAX)
            }
        }
    }
}
