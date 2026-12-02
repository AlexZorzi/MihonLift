package com.owlynights.mihonlift

import com.owlynights.mihonlift.engine.MangaJaNai
import org.junit.Assert.assertEquals
import org.junit.Test

/** The height bands of MangaJaNaiConverterGui's default workflow (original page height). */
class MangaJaNaiTest {

    @Test
    fun picksTheVersionByPageHeight() {
        val cases = mapOf(
            0 to "1200p",
            1200 to "1200p",
            1250 to "1200p",
            1251 to "1300p",
            1350 to "1300p",
            1351 to "1400p",
            1450 to "1400p",
            1451 to "1500p",
            1550 to "1500p",
            1551 to "1600p",
            1760 to "1600p",
            1761 to "1920p",
            1984 to "1920p",
            1985 to "2048p",
            8000 to "2048p",
        )
        for ((height, variant) in cases) assertEquals("height $height", variant, MangaJaNai.variant(height))
        assertEquals("mangajanai-x2-1600p", MangaJaNai.stem(1600))
    }
}
