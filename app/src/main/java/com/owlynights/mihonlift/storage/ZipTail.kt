package com.owlynights.mihonlift.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.Inflater

/**
 * Reads one small entry of a zip through its central directory, touching only the end of the file
 * and that entry: recognizing an upscaled CBZ (our marker) without copying the whole archive.
 * Plain zip only (no zip64, no encryption), which is what Mihon and MihonLift write.
 */
object ZipTail {
    private const val EOCD_SIG = 0x06054b50
    private const val CEN_SIG = 0x02014b50
    private const val LOC_SIG = 0x04034b50
    private const val MAX_ENTRY = 256 * 1024

    fun readEntry(channel: FileChannel, entryName: String): ByteArray? {
        val size = channel.size()
        if (size < 22) return null
        // End of central directory: 22 bytes + up to 64 KB of comment at the end.
        val tailLen = minOf(size, 22L + 65535).toInt()
        val tail = read(channel, size - tailLen, tailLen) ?: return null
        var eocd = -1
        for (i in tailLen - 22 downTo 0) {
            if (tail.getInt(i) == EOCD_SIG) {
                eocd = i
                break
            }
        }
        if (eocd < 0) return null
        val cdSize = tail.getInt(eocd + 12).toLong() and 0xFFFFFFFFL
        val cdOffset = tail.getInt(eocd + 16).toLong() and 0xFFFFFFFFL
        if (cdOffset == 0xFFFFFFFFL || cdOffset + cdSize > size || cdSize > 16L * 1024 * 1024) return null
        val cd = read(channel, cdOffset, cdSize.toInt()) ?: return null

        val wanted = entryName.toByteArray(Charsets.UTF_8)
        var p = 0
        while (p + 46 <= cd.limit() && cd.getInt(p) == CEN_SIG) {
            val method = cd.getShort(p + 10).toInt() and 0xFFFF
            val compSize = cd.getInt(p + 20).toLong() and 0xFFFFFFFFL
            val rawSize = cd.getInt(p + 24).toLong() and 0xFFFFFFFFL
            val nameLen = cd.getShort(p + 28).toInt() and 0xFFFF
            val extraLen = cd.getShort(p + 30).toInt() and 0xFFFF
            val commentLen = cd.getShort(p + 32).toInt() and 0xFFFF
            val localOffset = cd.getInt(p + 42).toLong() and 0xFFFFFFFFL
            if (nameLen == wanted.size && (0 until nameLen).all { cd.get(p + 46 + it) == wanted[it] }) {
                if (compSize > MAX_ENTRY || rawSize > MAX_ENTRY) return null
                val local = read(channel, localOffset, 30) ?: return null
                if (local.getInt(0) != LOC_SIG) return null
                val dataStart = localOffset + 30 + (local.getShort(26).toInt() and 0xFFFF) + (local.getShort(28).toInt() and 0xFFFF)
                val data = read(channel, dataStart, compSize.toInt()) ?: return null
                val bytes = ByteArray(compSize.toInt()).also { data.get(it) }
                return when (method) {
                    0 -> bytes
                    8 -> inflate(bytes, rawSize.toInt())
                    else -> null
                }
            }
            p += 46 + nameLen + extraLen + commentLen
        }
        return null
    }

    private fun read(channel: FileChannel, position: Long, length: Int): ByteBuffer? {
        val buf = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        var pos = position
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) return null
            pos += n
        }
        buf.flip()
        return buf
    }

    private fun inflate(input: ByteArray, rawSize: Int): ByteArray? {
        val inflater = Inflater(true)
        return try {
            inflater.setInput(input)
            val out = ByteArray(rawSize)
            var n = 0
            while (n < rawSize && !inflater.finished()) {
                val r = inflater.inflate(out, n, rawSize - n)
                if (r == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                n += r
            }
            if (n == rawSize) out else null
        } catch (e: Exception) {
            null
        } finally {
            inflater.end()
        }
    }
}
