package com.orion.emu.ingame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameGenSettingsTest {
    @Test
    fun legacySevenArgConstructorDefaultsToOrionEngine() {
        val fg = FrameGenSettings(true, 1, 3, 90, true, 2, true)
        assertTrue(fg.enabled)
        assertEquals(1, fg.mode)
        assertEquals(3, fg.multiplier)
        assertEquals(90, fg.target)
        assertTrue(fg.quality)
        assertEquals(2, fg.cost)
        assertTrue(fg.force)
        assertEquals(FrameGenSettings.ENGINE_ORION, fg.engine)
        assertEquals("Orion FG", fg.engineTitle())
    }

    @Test
    fun engineTitleReflectsDisabledAndAllFourEngines() {
        assertEquals("Off", FrameGenSettings(enabled = false, engine = FrameGenSettings.ENGINE_LSFG).engineTitle())
        assertEquals("Orion FG", FrameGenSettings(enabled = true, engine = FrameGenSettings.ENGINE_ORION).engineTitle())
        assertEquals("LSFG Native", FrameGenSettings(enabled = true, engine = FrameGenSettings.ENGINE_LSFG).engineTitle())
        assertEquals("WFG", FrameGenSettings(enabled = true, engine = FrameGenSettings.ENGINE_WFG).engineTitle())
        assertEquals("Win-FG Native", FrameGenSettings(enabled = true, engine = FrameGenSettings.ENGINE_WINFG).engineTitle())
    }

    @Test
    fun parseSupportsLegacyShortcutFormats() {
        val five = FrameGenSettings.parse("1:0:4:60:1")!!
        assertTrue(five.enabled)
        assertEquals(0, five.mode)
        assertEquals(4, five.multiplier)
        assertEquals(60, five.target)
        assertTrue(five.quality)
        assertEquals(0, five.cost)
        assertFalse(five.force)
        assertEquals(FrameGenSettings.ENGINE_ORION, five.engine)

        val seven = FrameGenSettings.parse("1:2:2:120:0:3:1")!!
        assertTrue(seven.enabled)
        assertEquals(2, seven.mode)
        assertEquals(2, seven.multiplier)
        assertEquals(120, seven.target)
        assertFalse(seven.quality)
        assertEquals(3, seven.cost)
        assertTrue(seven.force)
        assertEquals(FrameGenSettings.ENGINE_ORION, seven.engine)
    }

    @Test
    fun serializeAndParseRoundTripAllEngineSettings() {
        val cases = listOf(
            FrameGenSettings(enabled = true, mode = 1, multiplier = 3, target = 120, quality = true, cost = 2, force = true, engine = FrameGenSettings.ENGINE_ORION),
            FrameGenSettings(enabled = true, multiplier = 4, engine = FrameGenSettings.ENGINE_LSFG, flowScale = 0.75f),
            FrameGenSettings(enabled = true, multiplier = 2, engine = FrameGenSettings.ENGINE_WFG, wfgFast = true),
            FrameGenSettings(enabled = true, multiplier = 3, engine = FrameGenSettings.ENGINE_WINFG, winfgModel = 3, winfgPreset = 2, flowScale = 0.50f),
        )
        for (original in cases) {
            val decoded = FrameGenSettings.parse(original.serialize())
            assertEquals(original, decoded)
        }
    }

    @Test
    fun parseRejectsMalformedAndClampsOutOfRangeValues() {
        assertNull(FrameGenSettings.parse(null))
        assertNull(FrameGenSettings.parse(""))
        assertNull(FrameGenSettings.parse("1:0:4"))
        assertNull(FrameGenSettings.parse("1:bad:4:60:0"))

        val clamped = FrameGenSettings.parse("1:9:8:500:0:9:0:99:5:1:2:9")!!
        assertEquals(2, clamped.mode)
        assertEquals(4, clamped.multiplier)
        assertEquals(240, clamped.target)
        assertEquals(3, clamped.cost)
        assertEquals(FrameGenSettings.ENGINE_WINFG, clamped.engine)
        assertEquals(0.25f, clamped.flowScale, 0.001f)
        assertTrue(clamped.wfgFast)
        assertEquals(4, clamped.winfgModel)
        assertEquals(2, clamped.winfgPreset)
    }
}
