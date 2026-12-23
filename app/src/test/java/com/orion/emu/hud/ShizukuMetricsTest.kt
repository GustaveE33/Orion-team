package com.orion.emu.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShizukuMetricsTest {
    @Test
    fun calculatesSystemCpuLoadFromProcStatDeltas() {
        val before = ShizukuMetrics.CpuStatSample(idle = 80, total = 100)
        val after = ShizukuMetrics.CpuStatSample(idle = 100, total = 140)

        assertEquals(50, ShizukuMetrics.calculateCpuLoad(before, after))
        assertNull(ShizukuMetrics.calculateCpuLoad(after, before))
    }

    @Test
    fun parsesGpuLoadAndIgnoresInvalidValues() {
        assertEquals(76, ShizukuMetrics.parseSysfsGpuLoad("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage=76%\n"))
        assertNull(ShizukuMetrics.parseSysfsGpuLoad("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage=unknown\n"))
        assertNull(ShizukuMetrics.parseSysfsGpuLoad("/sys/class/devfreq/gpu/cur_freq=400000000\n"))
    }

    @Test
    fun parsesGpuClockFromHertzKilohertzAndMegahertzNodes() {
        assertEquals(400, ShizukuMetrics.parseSysfsGpuClock("/sys/class/devfreq/gpu/cur_freq=400000000\n"))
        assertEquals(520, ShizukuMetrics.parseSysfsGpuClock("/sys/kernel/ged/hal/current_freqency=520000\n"))
        assertEquals(600, ShizukuMetrics.parseSysfsGpuClock("/sys/class/kgsl/kgsl-3d0/clock_mhz=600\n"))
        assertNull(ShizukuMetrics.parseSysfsGpuClock("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage=76\n"))
    }

    @Test
    fun parsesThermalHalValuesAndSkipsTrippedAndBatterySensors() {
        val output = """
            Current temperatures from HAL:
            Temperature{mValue=65.4, mType=0, mName=cpu0-gold, mStatus=0}
            Temperature{mValue=58.8, mType=1, mName=gpu-usr, mStatus=0}
            Temperature{mValue=62.2, mType=10, mName=soc, mStatus=0}
            Temperature{mValue=90.0, mType=0, mName=cpu0, mStatus=4}
            Temperature{mValue=39.0, mType=2, mName=battery, mStatus=0}
            Current cooling devices from HAL:
        """.trimIndent()

        assertEquals(
            ShizukuThermalSnapshot(soc = 65, cpu = 65, gpu = 59),
            ShizukuMetrics.parseThermalServiceSnapshot(output),
        )
    }

    @Test
    fun parsesMediaTekThermalsAndUsesSocAsCpuOnlyWhenNoGpuSensorExists() {
        val output = """
            Current temperatures from HAL:
            Temperature{mValue=43.5, mType=10, mName=soc_max, mStatus=0}
            Temperature{mValue=42.1, mType=0, mName=mtktscpu, mStatus=0}
            Temperature{mValue=35.0, mType=2, mName=battery, mStatus=0}
            Current cooling devices from HAL:
        """.trimIndent()

        assertEquals(
            ShizukuThermalSnapshot(soc = 44, cpu = 42, gpu = null),
            ShizukuMetrics.parseThermalServiceSnapshot(output),
        )
        assertEquals(
            ShizukuThermalSnapshot(soc = 44, cpu = 44, gpu = null),
            ShizukuMetrics.parseThermalServiceSnapshot(
                "Temperature{mValue=43.5, mType=10, mName=soc_max, mStatus=0}",
            ),
        )
    }

    @Test
    fun parsesSysfsThermalZonesAndCombinesUnifiedSocReading() {
        val output = """
            cpu-thermal:41000
            gpu-thermal:42000
            soc_thermal:43000
            battery:39000
        """.trimIndent()

        assertEquals(
            ShizukuThermalSnapshot(soc = 43, cpu = 41, gpu = 42),
            ShizukuMetrics.parseSysfsThermalSnapshot(output),
        )
    }

    @Test
    fun recognizesMediaTekGpuZonesAndUnifiedThermalZones() {
        val output = """
            mtktscpu:42000
            mtktsgpu:46600
            mtktsap:48000
            battery:33000
        """.trimIndent()

        assertEquals(
            ShizukuThermalSnapshot(soc = 48, cpu = 42, gpu = 47),
            ShizukuMetrics.parseSysfsThermalSnapshot(output),
        )
        assertEquals(
            ShizukuThermalSnapshot(soc = 45, cpu = 45, gpu = null),
            ShizukuMetrics.parseSysfsThermalSnapshot("tsens-1:45000"),
        )
    }
}
