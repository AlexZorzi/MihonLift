package com.owlynights.mihonlift

import com.owlynights.mihonlift.storage.ImageFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageFilesTest {
    @Test
    fun naturalOrderMatchesMihon() {
        val names = listOf("10.jpg", "2.jpg", "001.jpg", "B1.png", "a2.png", "a10.png")
        assertEquals(listOf("001.jpg", "2.jpg", "10.jpg", "a2.png", "a10.png", "B1.png"), names.sortedWith(ImageFiles.naturalOrder))
    }

    @Test
    fun markerAndMetadataAreNotPages() {
        assertFalse(ImageFiles.isImage(ImageFiles.MARKER_NAME))
        assertFalse(ImageFiles.isImage("ComicInfo.xml"))
        assertTrue(ImageFiles.isImage("001.JPG"))
        assertTrue(ImageFiles.isImage("page") { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0).inputStream() })
    }

    @Test
    fun sniffsCommonFormats() {
        assertEquals("png", ImageFiles.sniff(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())))
        assertEquals("webp", ImageFiles.sniff("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray()))
        assertEquals("avif", ImageFiles.sniff("\u0000\u0000\u0000\u001cftypavif".toByteArray()))
        assertNull(ImageFiles.sniff("{\"configHash\"".toByteArray()))
    }
}
