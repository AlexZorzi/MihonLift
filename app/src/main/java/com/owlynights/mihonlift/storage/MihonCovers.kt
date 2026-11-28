package com.owlynights.mihonlift.storage

import android.util.Log
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Cover URLs from Mihon's own backup (the newest .tachibk file in `<storage root>/autobackup`). Mihon keeps its cover
 * images in private storage, but every backup carries each library entry's thumbnail URL, so the
 * library can show the same cover Mihon shows. Mihon writes an automatic backup every 12 hours by
 * default. Custom covers set inside Mihon are not in backups; those manga fall back to the first page.
 */
class MihonCovers(private val location: MihonLocation) {

    private var cachedKey: String? = null
    private var cached: Map<String, String> = emptyMap()

    /** Cover URL for the downloads folder `<sourceDir>/<mangaDir>`, or null when no backup knows it. */
    @Synchronized
    fun coverUrl(sourceDir: String, mangaDir: String): String? {
        val index = index()
        return index[key(sourceDir, mangaDir)] ?: index[looseKey(sourceDir, mangaDir)]
    }

    private fun index(): Map<String, String> {
        if (!location.pickedStorageRoot) return emptyMap()
        val tree = location.tree
        val newest = try {
            val dir = tree.list(location.root.documentId)
                .firstOrNull { it.isDirectory && it.name.equals(AUTOBACKUP_DIR, ignoreCase = true) } ?: return emptyMap()
            tree.list(dir.documentId)
                .filter { !it.isDirectory && it.name.endsWith(".tachibk", ignoreCase = true) }
                .maxByOrNull { it.lastModified }
        } catch (e: Exception) {
            Log.w(TAG, "Could not list Mihon backups", e)
            null
        } ?: return emptyMap()

        val stamp = "${newest.documentId}|${newest.lastModified}|${newest.size}"
        if (stamp == cachedKey) return cached
        cached = try {
            val entries = tree.openInput(newest.documentId).use { parse(it) }
            buildMap {
                // Loose keys first so an exact match always wins.
                for (e in entries) put(looseKey(e.sourceName, e.folderName), e.thumbnailUrl)
                for (e in entries) put(key(e.sourceName, e.folderName), e.thumbnailUrl)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read Mihon backup ${newest.name}", e)
            emptyMap()
        }
        cachedKey = stamp
        Log.d(TAG, "${cached.size / 2} cover(s) from ${newest.name}")
        return cached
    }

    data class Entry(val sourceName: String, val title: String, val thumbnailUrl: String) {
        /** The manga folder name Mihon uses under downloads/<source>/. */
        val folderName: String get() = buildValidFilename(title)
    }

    companion object {
        private const val TAG = "MihonCovers"
        const val AUTOBACKUP_DIR = "autobackup"

        // Mihon's Backup / BackupManga / BackupSource protobuf field numbers.
        private const val BACKUP_MANGA = 1
        private const val BACKUP_SOURCES = 101
        private const val MANGA_SOURCE = 1
        private const val MANGA_TITLE = 3
        private const val MANGA_THUMBNAIL = 9
        private const val SOURCE_NAME = 1
        private const val SOURCE_ID = 2

        /** Parses a gzipped Mihon backup. Streams, so big libraries don't need the whole file in memory. */
        fun parse(gzipped: InputStream): List<Entry> {
            data class Manga(val source: Long, val title: String, val thumbnail: String)

            val manga = ArrayList<Manga>()
            val sources = HashMap<Long, String>()
            val r = ProtoReader(GZIPInputStream(gzipped.buffered()))
            while (true) {
                val tag = r.tagOrNull() ?: break
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7).toInt()
                when {
                    field == BACKUP_MANGA && wire == 2 -> {
                        var source = 0L
                        var title = ""
                        var thumb = ""
                        r.message { m ->
                            when (m.field) {
                                MANGA_SOURCE -> source = m.varint()
                                MANGA_TITLE -> title = m.string()
                                MANGA_THUMBNAIL -> thumb = m.string()
                                else -> m.skip()
                            }
                        }
                        if (title.isNotEmpty() && thumb.startsWith("http")) manga += Manga(source, title, thumb)
                    }
                    field == BACKUP_SOURCES && wire == 2 -> {
                        var name = ""
                        var id = 0L
                        r.message { m ->
                            when (m.field) {
                                SOURCE_NAME -> name = m.string()
                                SOURCE_ID -> id = m.varint()
                                else -> m.skip()
                            }
                        }
                        if (name.isNotEmpty()) sources[id] = name
                    }
                    else -> r.skip(wire)
                }
            }
            return manga.mapNotNull { m -> sources[m.source]?.let { Entry(it, m.title, m.thumbnail) } }
        }

        /** Mihon's DiskUtil.buildValidFilename: the manga folder name for a title. */
        fun buildValidFilename(name: String): String {
            val trimmed = name.trim('.', ' ')
            if (trimmed.isEmpty()) return "(invalid)"
            val sb = StringBuilder(trimmed.length)
            for (c in trimmed) {
                val bad = c.code <= 0x1f || c.code == 0x7f || c in "\"*/:<>?\\|"
                sb.append(if (bad) '_' else c)
            }
            // Mihon caps names at 240 bytes of UTF-8.
            var out = sb.toString()
            while (out.toByteArray().size > 240) out = out.dropLast(1)
            return out
        }

        /** The source folder is "<name> (<LANG>)"; the backup only has the name. */
        private fun sourceName(dir: String): String =
            Regex("""^(.*) \([A-Za-z0-9-]+\)$""").matchEntire(dir)?.groupValues?.get(1) ?: dir

        fun key(sourceDirOrName: String, mangaDir: String) = "${sourceName(sourceDirOrName)}\u0000$mangaDir"

        /** Ignores case and punctuation, for titles whose folder name was shortened or sanitized differently. */
        fun looseKey(sourceDirOrName: String, mangaDir: String) =
            "~" + key(sourceDirOrName, mangaDir).lowercase().filter { it.isLetterOrDigit() || it == '\u0000' }
    }
}

/** Minimal protobuf wire-format reader over a stream. */
internal class ProtoReader(private val input: InputStream, private var limit: Long = Long.MAX_VALUE) {
    var field: Int = 0
        private set
    private var wire: Int = 0

    private fun byte(): Int {
        if (limit <= 0) throw EOFException()
        val b = input.read()
        if (b < 0) throw EOFException()
        limit--
        return b
    }

    fun tagOrNull(): Long? {
        if (limit <= 0) return null
        val first = input.read()
        if (first < 0) return null
        limit--
        var result = (first and 0x7f).toLong()
        var shift = 7
        var b = first
        while (b and 0x80 != 0) {
            b = byte()
            result = result or ((b and 0x7f).toLong() shl shift)
            shift += 7
        }
        field = (result ushr 3).toInt()
        wire = (result and 7).toInt()
        return result
    }

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = byte()
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 63) throw IOException("Bad varint")
        }
    }

    private fun bytes(n: Long): ByteArray {
        if (n < 0 || n > limit || n > Int.MAX_VALUE) throw IOException("Bad length $n")
        val out = ByteArray(n.toInt())
        var off = 0
        while (off < out.size) {
            val r = input.read(out, off, out.size - off)
            if (r < 0) throw EOFException()
            off += r
        }
        limit -= n
        return out
    }

    fun string(): String = bytes(varint()).toString(Charsets.UTF_8)

    /** Skips the value of the field whose tag was just read. */
    fun skip(wireType: Int = wire) {
        when (wireType) {
            0 -> varint()
            1 -> skipBytes(8)
            2 -> skipBytes(varint())
            5 -> skipBytes(4)
            else -> throw IOException("Unsupported wire type $wireType")
        }
    }

    private fun skipBytes(n: Long) {
        if (n < 0 || n > limit) throw IOException("Bad length $n")
        var left = n
        while (left > 0) {
            val s = input.skip(left)
            if (s > 0) {
                left -= s
            } else {
                if (input.read() < 0) throw EOFException()
                left--
            }
        }
        limit -= n
    }

    /** Reads an embedded message; [onField] must consume (or [skip]) each field it is given. */
    fun message(onField: (ProtoReader) -> Unit) {
        val len = varint()
        if (len < 0 || len > limit) throw IOException("Bad length $len")
        val sub = ProtoReader(input, len)
        while (sub.tagOrNull() != null) onField(sub)
        if (sub.limit != 0L) throw IOException("Message overrun")
        limit -= len
    }
}
