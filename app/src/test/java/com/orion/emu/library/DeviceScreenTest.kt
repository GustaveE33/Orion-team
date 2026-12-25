package com.orion.emu.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceScreenTest {
    @Test
    fun performanceSizesGeneratePanelShapedGsrPresetsBelowPanelHeight() {
        val fhdTall = 2400 to 1080
        val perf = DeviceScreen.performanceSizes(fhdTall)
        assertEquals(listOf("1200x540", "1332x600"), perf)

        val hdPlus = 1600 to 720
        val perfHd = DeviceScreen.performanceSizes(hdPlus)
        assertEquals(listOf("1200x540", "1332x600"), perfHd)

        val tiny = 960 to 540
        assertTrue(DeviceScreen.performanceSizes(tiny).isEmpty())
    }
}
