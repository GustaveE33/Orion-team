package com.orion.emu.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HudSettingsTest {
    @Test
    fun shizukuMetricsAreOffByDefault() {
        val defaults = HudSettings.items("")
        val shizukuKeys = "shizuku_cpu,shizuku_gpu,shizuku_gpuclock,cputemp,gputemp,soctemp"
        val shown = HudSettings.items(shizukuKeys)

        assertFalse(HudItem.SHIZUKU_CPU in defaults)
        assertFalse(HudItem.SHIZUKU_GPU in defaults)
        assertFalse(HudItem.SHIZUKU_GPU_CLOCK in defaults)
        assertFalse(HudItem.CPU_TEMP in defaults)
        assertFalse(HudItem.GPU_TEMP in defaults)
        assertFalse(HudItem.SOC_TEMP in defaults)

        assertTrue(HudItem.SHIZUKU_CPU in shown)
        assertTrue(HudItem.SHIZUKU_GPU in shown)
        assertTrue(HudItem.SHIZUKU_GPU_CLOCK in shown)
        assertTrue(HudItem.CPU_TEMP in shown)
        assertTrue(HudItem.GPU_TEMP in shown)
        assertTrue(HudItem.SOC_TEMP in shown)
    }

    @Test
    fun localAndShizukuMetricsHaveIndependentVisibilitySettings() {
        val localOnly = HudSettings.items("")
        val shizukuOnly = HudSettings.items(
            "cpu,gpu,gpuclock,shizuku_cpu,shizuku_gpu,shizuku_gpuclock,cputemp,gputemp,soctemp",
        )

        assertTrue(HudItem.CPU in localOnly)
        assertTrue(HudItem.GPU in localOnly)
        assertTrue(HudItem.GPU_CLOCK in localOnly)
        assertTrue(HudItem.TEMP in localOnly)
        assertFalse(HudItem.SHIZUKU_CPU in localOnly)
        assertFalse(HudItem.SHIZUKU_GPU in localOnly)
        assertFalse(HudItem.SHIZUKU_GPU_CLOCK in localOnly)
        assertFalse(HudItem.CPU_TEMP in localOnly)
        assertFalse(HudItem.GPU_TEMP in localOnly)
        assertFalse(HudItem.SOC_TEMP in localOnly)

        assertFalse(HudItem.CPU in shizukuOnly)
        assertFalse(HudItem.GPU in shizukuOnly)
        assertFalse(HudItem.GPU_CLOCK in shizukuOnly)
        assertTrue(HudItem.TEMP in shizukuOnly)
        assertTrue(HudItem.SHIZUKU_CPU in shizukuOnly)
        assertTrue(HudItem.SHIZUKU_GPU in shizukuOnly)
        assertTrue(HudItem.SHIZUKU_GPU_CLOCK in shizukuOnly)
        assertTrue(HudItem.CPU_TEMP in shizukuOnly)
        assertTrue(HudItem.GPU_TEMP in shizukuOnly)
        assertTrue(HudItem.SOC_TEMP in shizukuOnly)
    }

    @Test
    fun oldHiddenShizukuChoicesStayHiddenAfterDefaultChanges() {
        // In older builds a listed key meant the Shizuku metric was turned off.
        val migrated = HudSettings.dropOldShizukuChanges("shizuku_gpu,cputemp,clock")

        assertEquals("clock", migrated)
        val shown = HudSettings.items(migrated)
        assertFalse(HudItem.SHIZUKU_GPU in shown)
        assertFalse(HudItem.CPU_TEMP in shown)
        assertTrue(HudItem.CLOCK in shown)
    }
}
