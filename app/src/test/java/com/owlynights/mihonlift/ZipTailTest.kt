package com.owlynights.mihonlift

import com.owlynights.mihonlift.storage.ZipTail
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipTailTest {

    private fun cbz(marker: String?, comment: String? = null): File {
        val f = File.createTempFile("tail", ".cbz").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { zip ->
            for (i in 1..20) {
                // STORED pages like Mihon's, then our DEFLATED marker last, like MihonLift writes it.
                val bytes = ByteArray(5000 + i) { (it * i).toByte() }
                val e = ZipEntry("%03d.jpg".format(i)).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(e)
                zip.write(bytes)
                zip.closeEntry()
            }
            if (marker != null) {
                zip.putNextEntry(ZipEntry(".upscaled.json").apply { method = ZipEntry.DEFLATED })
                zip.write(marker.toByteArray())
                zip.closeEntry()
            }
            if (comment != null) zip.setComment(comment)
        }
        return f
    }

    private fun read(f: File, name: String) = RandomAccessFile(f, "r").use { ZipTail.readEntry(it.channel, name) }

    @Test
    fun readsTheMarkerFromTheEnd() {
        val json = """{"app":"MihonLift","configHash":"abc123","pages":20,"skipped":0}"""
        assertEquals(json, read(cbz(json), ".upscaled.json")!!.decodeToString())
    }

    @Test
    fun missingEntryIsNull() {
        assertNull(read(cbz(null), ".upscaled.json"))
    }

    @Test
    fun handlesZipCommentsAndStoredEntries() {
        val f = cbz("{}", comment = "x".repeat(3000))
        assertEquals("{}", read(f, ".upscaled.json")!!.decodeToString())
        assertArrayEquals(ByteArray(5003) { (it * 3).toByte() }, read(f, "003.jpg"))
    }

    @Test
    fun notAZipIsNull() {
        val f = File.createTempFile("tail", ".cbz").apply { deleteOnExit(); writeBytes(ByteArray(4096) { 7 }) }
        assertNull(read(f, ".upscaled.json"))
    }
}
