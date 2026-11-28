package com.owlynights.mihonlift

import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.data.MangaOverride
import com.owlynights.mihonlift.engine.UpscaleModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaOverrideTest {
    private val manhwa = "Source (EN)/Some Manhwa"
    private val override = MangaOverride(UpscaleModel.REAL_ESRGAN_ANIME, 3, 0)
    private val s = AppSettings(colorModel = UpscaleModel.SPAN_NOMOSUNI, mangaOverrides = mapOf(manhwa to override))

    @Test
    fun overrideAppliesOnlyToItsManga() {
        val m = s.forManga(manhwa)
        assertEquals(UpscaleModel.REAL_ESRGAN_ANIME, m.engineConfig.model)
        assertEquals(3, m.engineConfig.effectiveScale)
        // An explicit choice is for every page: no separate color-page model.
        assertNull(m.colorModel)
        assertEquals(UpscaleModel.REAL_ESRGAN_ANIME, m.engineConfigFor(color = true).model)

        assertSame(s, s.forManga("Source (EN)/Other"))
        assertNotEquals(s.configHash, m.configHash)
        // Having overrides doesn't change the default settings id.
        assertEquals(s.copy(mangaOverrides = emptyMap()).configHash, s.configHash)
    }

    @Test
    fun overridesRoundTripAndSkipUnknownModels() {
        val json = MangaOverride.serialize(mapOf(manhwa to override))
        assertEquals(mapOf(manhwa to override), MangaOverride.parse(json))
        val withUnknown = """{"a/b":{"model":"no_such_model","scale":2,"noise":0},"$manhwa":{"model":"realesrgan_animevideov3","scale":3,"noise":0}}"""
        assertEquals(setOf(manhwa), MangaOverride.parse(withUnknown).keys)
        assertTrue(MangaOverride.parse("not json").isEmpty())
        assertTrue(MangaOverride.parse(null).isEmpty())
    }
}
