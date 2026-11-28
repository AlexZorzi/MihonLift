package com.owlynights.mihonlift

import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.engine.PageUpscaler
import com.owlynights.mihonlift.engine.UpscaleModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorPageTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun grayAndTintedPagesAreNotColor() {
        val gray = IntArray(4000) { val v = (it * 37) % 256; rgb(v, v, v) }
        assertFalse(PageUpscaler.isColorful(gray))
        // Yellowed paper / sepia scan: warm tint everywhere, but low chroma.
        val sepia = IntArray(4000) { val v = 40 + (it * 13) % 200; rgb(minOf(255, v + 20), v + 10, maxOf(0, v - 15)) }
        assertFalse(PageUpscaler.isColorful(sepia))
    }

    @Test
    fun aFewColoredSpotsStayBlackAndWhite() {
        val page = IntArray(4000) { if (it % 50 == 0) rgb(220, 30, 30) else rgb(250, 250, 250) } // 2 % red
        assertFalse(PageUpscaler.isColorful(page))
    }

    @Test
    fun colorPagesAreDetected() {
        val page = IntArray(4000) { if (it % 5 == 0) rgb(30, 140, 220) else rgb(245, 240, 235) } // 20 % blue
        assertTrue(PageUpscaler.isColorful(page))
    }

    @Test
    fun colorModelOnlyAppliesWhenSetAndColor() {
        val s = AppSettings(model = UpscaleModel.REAL_CUGAN_SE, scale = 2, colorModel = UpscaleModel.REAL_ESRGAN_ANIME)
        assertEquals(UpscaleModel.REAL_CUGAN_SE, s.engineConfigFor(false).model)
        assertEquals(UpscaleModel.REAL_ESRGAN_ANIME, s.engineConfigFor(true).model)
        assertEquals(UpscaleModel.REAL_CUGAN_SE, AppSettings().engineConfigFor(true).model)
        // Changing the color model changes the hash; leaving it unset keeps the old one.
        assertNotEquals(AppSettings().configHash, s.copy(model = UpscaleModel.REAL_CUGAN_SE).configHash)
        assertEquals(AppSettings().configHash, AppSettings(colorModel = null).configHash)
        // Same value as before the option existed (v1 key of the default settings).
        assertEquals("7cb0aa27021e", AppSettings().configHash)
    }
}
