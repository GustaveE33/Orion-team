package com.orion.emu.hud

import android.content.pm.PackageManager
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.math.roundToInt

internal object ShizukuAccess {
    const val REQUEST_CODE = 4210

    fun isRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun hasPermission(): Boolean {
        if (!isRunning()) return false
        return try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: SecurityException) {
            false
        }
    }
}

internal data class ShizukuThermalSnapshot(val soc: Int?, val cpu: Int?, val gpu: Int?)

/**
 * Reads system-wide load and thermal values through Shizuku's shell. The persistent shell is polled at a low rate,
 * while the ordinary HUD sampler keeps using the phone's unprivileged sensors between polls.
 */
internal class ShizukuMetrics {
    data class Snapshot(
        val cpuLoad: Int? = null,
        val gpuLoad: Int? = null,
        val gpuMhz: Int? = null,
        val cpuCelsius: Int? = null,
        val gpuCelsius: Int? = null,
        val socCelsius: Int? = null,
    )

    internal data class CpuStatSample(val idle: Long, val total: Long)

    private var shell: ShizukuRemoteProcess? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var commandId = 0
    private var sampledAt = 0L
    private var previousCpu: CpuStatSample? = null
    private var previousGpu = emptyMap<Int, Long>()
    private var previousGpuAt = 0L
    private var last = Snapshot()

    fun read(needCpu: Boolean, needGpu: Boolean, needGpuClock: Boolean, needThermals: Boolean): Snapshot? {
        if (!needCpu && !needGpu && !needGpuClock && !needThermals) {
            close()
            return null
        }
        if (!ShizukuAccess.hasPermission()) {
            close()
            return null
        }

        val now = SystemClock.elapsedRealtime()
        if (now - sampledAt < POLL_INTERVAL_MS) return last
        sampledAt = now
        val output = execute(command(needCpu, needGpu, needGpuClock, needThermals)) ?: return last
        val nowNanos = SystemClock.elapsedRealtimeNanos()

        val cpuLoad = if (needCpu) parseCpuStat(section(output, CPU_MARK, GPU_SYSFS_MARK, THERMAL_MARK))?.let { current ->
            val load = previousCpu?.let { calculateCpuLoad(it, current) }
            previousCpu = current
            load
        } else null

        val gpuSection = section(output, GPU_SYSFS_MARK, GPU_DUMP_MARK, THERMAL_MARK)
        val gpuLoad = if (needGpu) {
            parseSysfsGpuLoad(gpuSection)
                ?: parseGpuWork(section(output, GPU_DUMP_MARK, THERMAL_MARK)).let { current ->
                    val load = if (current.isEmpty()) null else previousGpu.takeIf { it.isNotEmpty() }?.let {
                        calculateGpuLoad(it, current, nowNanos - previousGpuAt)
                    }
                    if (current.isNotEmpty()) {
                        previousGpu = current
                        previousGpuAt = nowNanos
                    }
                    load
                }
        } else null
        val gpuMhz = if (needGpuClock) parseSysfsGpuClock(gpuSection) else null

        val thermal = if (needThermals) {
            combineThermals(
                parseThermalServiceSnapshot(section(output, THERMAL_MARK, ZONES_MARK)),
                parseSysfsThermalSnapshot(section(output, ZONES_MARK)),
            )
        } else null

        last = Snapshot(
            cpuLoad = cpuLoad ?: last.cpuLoad,
            gpuLoad = gpuLoad ?: last.gpuLoad,
            gpuMhz = gpuMhz ?: last.gpuMhz,
            cpuCelsius = thermal?.cpu ?: last.cpuCelsius,
            gpuCelsius = thermal?.gpu ?: last.gpuCelsius,
            socCelsius = thermal?.soc ?: last.socCelsius,
        )
        return last
    }

    fun close() {
        closeShell()
        sampledAt = 0L
        previousCpu = null
        previousGpu = emptyMap()
        previousGpuAt = 0L
        last = Snapshot()
    }

    @Suppress("DEPRECATION")
    private fun execute(command: String): String? {
        if (shell == null && !openShell()) return null
        val out = writer ?: return null
        val input = reader ?: return null
        val marker = "__ORION_SHIZUKU_END_${++commandId}__"
        return try {
            out.write(command)
            out.write("\nprintf '%s\\n' '$marker'\n")
            out.flush()
            val result = StringBuilder()
            var reachedMarker = false
            while (true) {
                val line = input.readLine() ?: break
                if (line == marker) {
                    reachedMarker = true
                    break
                }
                result.append(line).append('\n')
            }
            if (reachedMarker) result.toString() else {
                closeShell()
                null
            }
        } catch (error: IOException) {
            Log.w(TAG, "Shizuku metrics shell stopped", error)
            closeShell()
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun openShell(): Boolean {
        return try {
            val process = Shizuku.newProcess(arrayOf("sh"), null, null)
            val input = BufferedReader(InputStreamReader(process.inputStream))
            val output = BufferedWriter(OutputStreamWriter(process.outputStream))
            output.write("exec 2>/dev/null\n")
            output.flush()
            shell = process
            reader = input
            writer = output
            true
        } catch (error: RemoteException) {
            Log.w(TAG, "Could not start the Shizuku metrics shell", error)
            closeShell()
            false
        } catch (error: SecurityException) {
            Log.w(TAG, "Shizuku denied the metrics shell", error)
            closeShell()
            false
        }
    }

    private fun closeShell() {
        try {
            writer?.close()
        } catch (_: IOException) {
        }
        try {
            reader?.close()
        } catch (_: IOException) {
        }
        shell?.destroy()
        writer = null
        reader = null
        shell = null
    }

    private fun command(needCpu: Boolean, needGpu: Boolean, needGpuClock: Boolean, needThermals: Boolean) = buildList {
        if (needCpu) add("printf '$CPU_MARK\\n'; cat /proc/stat 2>/dev/null")
        if (needGpu || needGpuClock) {
            val nodes = buildList {
                if (needGpu) addAll(GPU_LOAD_PATHS)
                if (needGpuClock) addAll(SysfsSensors.privilegedClockPaths())
            }.distinct().joinToString(" ")
            val clockScan = if (needGpuClock) {
                "for d in /sys/class/devfreq/* /sys/devices/virtual/devfreq/* /sys/devices/platform/* /sys/devices/platform/*/devfreq/*; do " +
                    "case \"\$d\" in *gpu*|*mali*|*g3d*|*kgsl*|*pvr*|*powervr*|*xclipse*|*sgpu*) " +
                    "[ -r \"\$d/cur_freq\" ] && { printf '%s=' \"\$d/cur_freq\"; cat \"\$d/cur_freq\" 2>/dev/null; } ;; esac; done; "
            } else ""
            val gpuDump = if (needGpu) "printf '$GPU_DUMP_MARK\\n'; dumpsys gpu 2>/dev/null" else ""
            add(
                "printf '$GPU_SYSFS_MARK\\n'; for f in $nodes; do " +
                    "[ -r \"\$f\" ] && { printf '%s=' \"\$f\"; cat \"\$f\" 2>/dev/null; }; done; " +
                    clockScan + gpuDump,
            )
        }
        if (needThermals) add(
            "printf '$THERMAL_MARK\\n'; dumpsys thermalservice 2>/dev/null; printf '$ZONES_MARK\\n'; " +
                "for d in /sys/class/thermal/thermal_zone*; do [ -d \"\$d\" ] && " +
                "printf '%s:%s\\n' \"\$(cat \"\$d/type\" 2>/dev/null)\" \"\$(cat \"\$d/temp\" 2>/dev/null)\"; done",
        )
    }.joinToString("\n")

    private fun section(output: String, marker: String, vararg nextMarkers: String): String {
        val start = output.indexOf(marker)
        if (start < 0) return ""
        val contentStart = start + marker.length
        val end = nextMarkers.map { output.indexOf(it, contentStart) }
            .filter { it >= 0 }
            .minOrNull() ?: output.length
        return output.substring(contentStart, end)
    }

    companion object {
        private const val TAG = "OrionShizukuMetrics"
        private const val POLL_INTERVAL_MS = 1500L
        private const val CPU_MARK = "__ORION_CPU__"
        private const val GPU_SYSFS_MARK = "__ORION_GPU_SYSFS__"
        private const val GPU_DUMP_MARK = "__ORION_GPU_DUMP__"
        private const val THERMAL_MARK = "__ORION_THERMAL__"
        private const val ZONES_MARK = "__ORION_ZONES__"
        private val GPU_LOAD_PATHS = listOf(
            "/sys/module/ged/parameters/gpu_loading",
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
            "/sys/class/misc/mali0/device/utilization",
            "/sys/class/misc/mali0/device/utilisation",
        )
        private val THERMAL_SERVICE_PATTERN = Regex(
            """Temperature\{mValue=([0-9.]+),\s*mType=(\d+),\s*mName=([^,}]+)(?:,\s*mStatus=(\d+))?""",
        )

        internal fun parseCpuStat(output: String): CpuStatSample? {
            val line = output.lineSequence().firstOrNull { it.startsWith("cpu ") || it.startsWith("cpu\t") } ?: return null
            val fields = line.trim().split(Regex("\\s+"))
            if (fields.size < 5) return null
            val user = fields[1].toLongOrNull() ?: return null
            val nice = fields[2].toLongOrNull() ?: 0L
            val system = fields[3].toLongOrNull() ?: 0L
            val idle = fields[4].toLongOrNull() ?: return null
            val iowait = fields.getOrNull(5)?.toLongOrNull() ?: 0L
            val irq = fields.getOrNull(6)?.toLongOrNull() ?: 0L
            val softirq = fields.getOrNull(7)?.toLongOrNull() ?: 0L
            val steal = fields.getOrNull(8)?.toLongOrNull() ?: 0L
            return CpuStatSample(idle + iowait, user + nice + system + idle + iowait + irq + softirq + steal)
        }

        internal fun calculateCpuLoad(previous: CpuStatSample, current: CpuStatSample): Int? {
            val total = current.total - previous.total
            val idle = current.idle - previous.idle
            if (total <= 0L) return null
            return (((total - idle).toFloat() / total) * 100f).roundToInt().coerceIn(0, 100)
        }

        internal fun parseSysfsGpuLoad(output: String): Int? {
            for (line in output.lineSequence()) {
                val name = line.substringBefore('=').substringAfterLast('/').lowercase()
                if (!name.contains("load") && !name.contains("utilisation") && !name.contains("utilization") &&
                    !name.contains("gpubusy") && !name.contains("gpu_busy")
                ) continue
                val value = line.substringAfter('=', "").trim().split(Regex("\\s+")).firstOrNull()
                    ?.replace("%", "")?.toFloatOrNull() ?: continue
                if (value in 0f..100f) return value.roundToInt()
            }
            return null
        }

        internal fun parseSysfsGpuClock(output: String): Int? {
            for (line in output.lineSequence()) {
                val name = line.substringBefore('=').substringAfterLast('/').lowercase()
                if (!name.contains("freq") && !name.contains("clock") && name != "gpuclk" && !name.contains("clk")) continue
                val raw = line.substringAfter('=', "").trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: continue
                val mhz = when {
                    raw >= 1_000_000L -> raw / 1_000_000L
                    raw >= 10_000L -> raw / 1000L
                    else -> raw
                }
                if (mhz in 20L..3500L) return mhz.toInt()
            }
            return null
        }

        internal fun parseGpuWork(output: String): Map<Int, Long> {
            val result = mutableMapOf<Int, Long>()
            var reading = false
            output.lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.contains("GPU work information", ignoreCase = true) ||
                    line.startsWith("gpu_id uid") || line.startsWith("gpu_id\tuid")
                ) {
                    reading = true
                    return@forEach
                }
                if (!reading || line.isEmpty() || line.startsWith("gpu_id")) return@forEach
                val columns = line.split(Regex("\\s+"))
                val uid = columns.getOrNull(1)?.toIntOrNull()
                val activeNs = columns.getOrNull(2)?.toLongOrNull()
                if (uid != null && activeNs != null) result[uid] = activeNs
            }
            return result
        }

        internal fun calculateGpuLoad(previous: Map<Int, Long>, current: Map<Int, Long>, elapsedNanos: Long): Int? {
            if (elapsedNanos <= 0L || current.isEmpty()) return null
            val active = current.entries.sumOf { (uid, value) ->
                (value - (previous[uid] ?: value)).coerceAtLeast(0L)
            }
            return ((active.toFloat() / elapsedNanos) * 100f).roundToInt().coerceIn(0, 100)
        }

        internal fun parseThermalServiceSnapshot(output: String): ShizukuThermalSnapshot? {
            val current = if (output.contains("Current temperatures from HAL:")) {
                output.substringAfter("Current temperatures from HAL:")
                    .substringBefore("Current cooling devices from HAL:")
                    .substringBefore("Temperature static thresholds")
            } else output
            val socTemps = mutableListOf<Float>()
            val cpuTemps = mutableListOf<Float>()
            val gpuTemps = mutableListOf<Float>()
            THERMAL_SERVICE_PATTERN.findAll(current).forEach { match ->
                val temperature = match.groupValues[1].toFloatOrNull() ?: return@forEach
                val type = match.groupValues[2].toIntOrNull() ?: -1
                val name = match.groupValues[3].trim().lowercase()
                val status = match.groupValues.getOrNull(4)?.toIntOrNull() ?: 0
                if (status == 4 || temperature !in 20f..115f || excludedThermalName(name) || name.contains("step")) return@forEach
                when {
                    type == 0 || isCpuSensor(name) -> cpuTemps.add(temperature)
                    type == 1 || isGpuSensor(name) -> gpuTemps.add(temperature)
                    type == 10 || type == 13 || isSocSensor(name) -> socTemps.add(temperature)
                }
            }
            return thermalSnapshot(socTemps, cpuTemps, gpuTemps)
        }

        internal fun parseSysfsThermalSnapshot(output: String): ShizukuThermalSnapshot? {
            val socTemps = mutableListOf<Float>()
            val cpuTemps = mutableListOf<Float>()
            val gpuTemps = mutableListOf<Float>()
            val otherTemps = mutableListOf<Float>()
            output.lineSequence().forEach { line ->
                val parts = line.split(":", limit = 2)
                if (parts.size != 2) return@forEach
                val name = parts[0].trim().lowercase()
                if (excludedThermalName(name) || !isKnownThermalSensor(name)) return@forEach
                val raw = parts[1].trim().toFloatOrNull() ?: return@forEach
                val temperature = when {
                    raw > 10_000f -> raw / 1000f
                    raw > 115f -> raw / 10f
                    raw in 20f..115f -> raw
                    else -> return@forEach
                }
                if (temperature !in 20f..115f) return@forEach
                when {
                    isCpuSensor(name) -> cpuTemps.add(temperature)
                    isGpuSensor(name) -> gpuTemps.add(temperature)
                    isSocSensor(name) -> socTemps.add(temperature)
                    else -> otherTemps.add(temperature)
                }
            }
            return thermalSnapshot(socTemps, cpuTemps, gpuTemps, otherTemps)
        }

        internal fun combineThermals(hal: ShizukuThermalSnapshot?, sysfs: ShizukuThermalSnapshot?): ShizukuThermalSnapshot? {
            if (hal == null) return sysfs
            if (sysfs == null) return hal
            val cpu = hal.cpu ?: sysfs.cpu
            val gpu = hal.gpu ?: sysfs.gpu
            val soc = listOfNotNull(hal.soc, sysfs.soc, cpu, gpu).maxOrNull()
            return ShizukuThermalSnapshot(soc, cpu, gpu)
        }

        private fun thermalSnapshot(
            socTemps: List<Float>,
            cpuTemps: List<Float>,
            gpuTemps: List<Float>,
            otherTemps: List<Float> = emptyList(),
        ): ShizukuThermalSnapshot? {
            val cpu = cpuTemps.maxOrNull()
            val gpu = gpuTemps.maxOrNull()
            val soc = (socTemps + listOfNotNull(cpu, gpu)).maxOrNull() ?: otherTemps.maxOrNull()
            if (soc == null && cpu == null && gpu == null) return null
            val effectiveCpu = cpu ?: if (gpu == null) soc else null
            return ShizukuThermalSnapshot(soc?.roundToInt(), effectiveCpu?.roundToInt(), gpu?.roundToInt())
        }

        private fun isCpuSensor(name: String) =
            name.contains("cpu") || name.contains("gold") || name.contains("silver") || name.contains("kryo") || name.contains("cortex")

        private fun isGpuSensor(name: String) =
            !name.contains("step") && listOf("gpu", "gpuss", "g3d", "mali", "kgsl", "xclipse", "sgpu").any { name.contains(it) }

        private fun isSocSensor(name: String) =
            name == "ap" || listOf("soc_thermal", "soc-thermal", "soc_max", "ap-thermal", "ap_thermal", "mtktsap", "cpuss-", "tsens_tz_sensor")
                .any { name.contains(it) }

        private fun isKnownThermalSensor(name: String) = isCpuSensor(name) || isGpuSensor(name) || isSocSensor(name) ||
            listOf("tsens", "mtktsap", "cluster", "exynos").any { name.contains(it) }

        private fun excludedThermalName(name: String) =
            name == "soc" || name == "bms" || name.contains("battery") || name.contains("skin") || name.contains("pmic") ||
                name.contains("pm8") || name.contains("pm7") || name.contains("pm6") || name.contains("bcl") ||
                name.contains("vbat") || name.contains("ibat") || name.contains("vph") || name.contains("chg") ||
                name.contains("charge") || name.contains("modem") || name.contains("wifi") || name.contains("wlan") ||
                name.contains("camera") || name.contains("display") || name.contains("panel") || name.contains("quiet") ||
                name.contains("xo-therm") || name.contains("conn-therm") || name.contains("pa1") || name.contains("pa2") ||
                name.endsWith("-step") || name.contains("-step-")
    }

}
