package com.owlynights.mihonlift

import com.owlynights.mihonlift.storage.MihonCovers
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class MihonCoversTest {

    private class Proto {
        val out = ByteArrayOutputStream()
        private fun varint(v: Long) {
            var x = v
            while (x and 0x7fL.inv() != 0L) {
                out.write(((x and 0x7f) or 0x80).toInt())
                x = x ushr 7
            }
            out.write(x.toInt())
        }
        fun int(field: Int, v: Long) = apply { varint((field shl 3).toLong()); varint(v) }
        fun bytes(field: Int, b: ByteArray) = apply { varint((field shl 3 or 2).toLong()); varint(b.size.toLong()); out.write(b) }
        fun str(field: Int, s: String) = bytes(field, s.toByteArray())
        fun msg(field: Int, m: Proto) = bytes(field, m.out.toByteArray())
        fun gzip(): ByteArray = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(out.toByteArray()) } }.toByteArray()
    }

    @Test
    fun parsesCoverUrlsFromBackup() {
        val sourceId = 2327480808438768017L
        val chapter = Proto().str(1, "/ch/1").str(2, "Chapter 1").int(9, 1)
        val backup = Proto()
            .msg(
                1,
                Proto().int(1, sourceId).str(2, "abc").str(3, "Witch Hat Atelier")
                    .str(6, "desc").str(7, "Fantasy").int(8, 1)
                    .str(9, "https://cdn.example/witch.avif").int(13, 1795884067132).msg(16, chapter),
            )
            .msg(1, Proto().int(1, 99).str(3, "No Source Entry").str(9, "https://cdn.example/x.jpg"))
            .msg(1, Proto().int(1, sourceId).str(3, "No Cover"))
            .msg(2, Proto().str(1, "Category"))
            .msg(101, Proto().str(1, "Atsumaru").int(2, sourceId))
            .msg(104, Proto().str(1, "pref").str(2, "x"))

        val entries = MihonCovers.parse(backup.gzip().inputStream())
        assertEquals(listOf(MihonCovers.Entry("Atsumaru", "Witch Hat Atelier", "https://cdn.example/witch.avif")), entries)
    }

    @Test
    fun folderNamesFollowMihon() {
        assertEquals("Re_Zero_ Part 2", MihonCovers.buildValidFilename("Re/Zero: Part 2."))
        assertEquals("(invalid)", MihonCovers.buildValidFilename(" .. "))
    }

    @Test
    fun sourceFolderMatchesBackupSourceName() {
        assertEquals(MihonCovers.key("Atsumaru", "Witch Hat Atelier"), MihonCovers.key("Atsumaru (EN)", "Witch Hat Atelier"))
        assertEquals(MihonCovers.looseKey("MangaDex", "Re_Zero"), MihonCovers.looseKey("MangaDex (ALL)", "re zero"))
    }
}
