package com.orion.emu.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionAccentTest {
    @Test
    fun storedKeysSelectEveryAccentAndUnknownKeysUseOrange() {
        assertEquals(OrionAccent.ORANGE, OrionAccent.fromKey("orange"))
        assertEquals(OrionAccent.CYAN, OrionAccent.fromKey("cyan"))
        assertEquals(OrionAccent.GREEN, OrionAccent.fromKey("green"))
        assertEquals(OrionAccent.PINK, OrionAccent.fromKey("pink"))
        assertEquals(OrionAccent.YELLOW, OrionAccent.fromKey("yellow"))
        assertEquals(OrionAccent.PURPLE, OrionAccent.fromKey("purple"))
        assertEquals(OrionAccent.DARK_BLUE, OrionAccent.fromKey("dark_blue"))
        assertEquals(OrionAccent.ORANGE, OrionAccent.fromKey("unknown"))
        assertEquals(OrionAccent.ORANGE, OrionAccent.fromKey(null))
        assertEquals(Color(0xFF39702F), OrionAccent.GREEN.primary)
        assertEquals(Color(0xFFE085AF), OrionAccent.PINK.primary)
        assertEquals(Color(0xFFBF21EB), OrionAccent.PURPLE.primary)
        assertEquals(Color(0xFF4F6BCE), OrionAccent.DARK_BLUE.primary)
    }

    @Test
    fun textAndInterfaceScalesStayInsideTheirRanges() {
        assertEquals(1f, clampFontScale(1f), 0.0001f)
        assertEquals(FONT_SCALE_MIN, clampFontScale(FONT_SCALE_MIN), 0.0001f)
        assertEquals(FONT_SCALE_MAX, clampFontScale(FONT_SCALE_MAX), 0.0001f)
        assertEquals(FONT_SCALE_MIN, clampFontScale(0.1f), 0.0001f)
        assertEquals(FONT_SCALE_MAX, clampFontScale(3f), 0.0001f)
        assertEquals(1f, clampUiScale(1f), 0.0001f)
        assertEquals(UI_SCALE_MIN, clampUiScale(UI_SCALE_MIN), 0.0001f)
        assertEquals(UI_SCALE_MAX, clampUiScale(UI_SCALE_MAX), 0.0001f)
        assertEquals(UI_SCALE_MIN, clampUiScale(0.2f), 0.0001f)
        assertEquals(UI_SCALE_MAX, clampUiScale(4f), 0.0001f)
        // the ranges are drawn around 1, so ordinary text and buttons can sit at the middle
        assertTrue(FONT_SCALE_MIN <= 1f && 1f <= FONT_SCALE_MAX)
        assertTrue(UI_SCALE_MIN <= 1f && 1f <= UI_SCALE_MAX)
    }
}
