package com.orion.emu.hud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HudSettingsTest {
    @Test
    fun ShizukuThermalMetricsCanBeHiddenIndividually() {
        val defaults = HudSettings.items("")
        val hidden = HudSettings.items("cputemp,gputemp,soctemp")

        assertTrue(HudItem.CPU_TEMP in defaults)
        assertTrue(HudItem.GPU_TEMP in defaults)
        assertTrue(HudItem.SOC_TEMP in defaults)
        assertFalse(HudItem.CPU_TEMP in hidden)
        assertFalse(HudItem.GPU_TEMP in hidden)
        assertFalse(HudItem.SOC_TEMP in hidden)
    }

    @Test
    fun localAndShizukuMetricsHaveIndependentVisibilitySettings() {
        val localOnly = HudSettings.items(
            "shizuku_cpu,shizuku_gpu,shizuku_gpuclock,cputemp,gputemp,soctemp",
        )
        val shizukuOnly = HudSettings.items("cpu,gpu,gpuclock")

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
}
