package com.orion.emu.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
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
}
