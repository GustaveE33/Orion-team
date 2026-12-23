package com.orion.emu.hud

import android.os.SystemClock
import java.io.File
import java.util.Locale

/**
 * The GPU's load and clock and the processor's and GPU's temperature from the kernel's nodes, for the phones whose GPU is not read by Mali's counters.
 * Phones name these nodes in dozens of ways (Adreno's kgsl, Mali's misc and platform nodes, MediaTek's GED, Exynos' vendor nodes, PowerVR, devfreq,
 * thermal zones), and most hide most of them from apps; so what is there is looked for once, by name, and what no app may read is skipped.
 * A value that is no sensor's (outside what it can be) is dropped. Used from one thread.
 */
class SysfsSensors {

    private val loadNodes: List<File> by lazy { findLoadNodes() }
    private val clockNodes: List<File> by lazy { findClockNodes() }
    private val zones: List<Zone> by lazy { findZones() }

    private class Zone(val type: String, val node: File)

    // the busy-time node (Mali's gpuinfo) counts milliseconds: the load is the change over the time between two reads
    private var busyMs: Long? = null
    private var busyAt = 0L

    val hasLoad: Boolean get() = loadNodes.isNotEmpty()
    val hasClock: Boolean get() = clockNodes.isNotEmpty()

    fun gpuLoad(): Int? {
        for (node in loadNodes) load(node)?.let { return it }
        return null
    }

    fun gpuMhz(): Int? {
        for (node in clockNodes) {
            val raw = number(node) ?: continue
            if (raw <= 0) continue
            // hertz, kilohertz or megahertz, by size
            val mhz = when {
                raw >= 1_000_000 -> raw / 1_000_000
                raw >= 10_000 -> raw / 1000
                else -> raw
            }
            if (mhz in 20..3500) return mhz.toInt()
        }
        return null
    }

    fun cpuCelsius(): Int? = celsius { type ->
        when {
            type.contains("gpu") || type.contains("g3d") || type.contains("battery") || type.contains("ddr") -> null
            type.contains("cpu-silicon") -> 0
            type.contains("cpu-0") || type.contains("cpu0") -> 1
            type.contains("cpuss") || type.contains("mtktscpu") || type.contains("cpu") -> 2
            type.contains("s5p-tmu") -> 3
            type.contains("soc") -> 4
            type.contains("tsens") -> 6
            type.contains("cluster") || type.contains("big") || type.contains("little") -> 7
            else -> null
        }
    }

    fun gpuCelsius(): Int? {
        for (path in GPU_TEMP_NODES) number(File(path))?.let(::plausible)?.let { return it }
        return celsius { type ->
            when {
                type.contains("gpu-silicon") -> 0
                type.contains("gpuss") || type.contains("mtktsgpu") -> 1
                type.contains("gpu") -> 2
                type.contains("g3d") -> 3
                type.contains("kgsl") -> 4
                type.contains("mali") || type.contains("xclipse") || type.contains("sgpu") -> 5
                else -> null
            }
        }
    }

    private fun celsius(rank: (String) -> Int?): Int? {
        val ranked = zones.mapNotNull { zone -> rank(zone.type)?.let { it to zone } }.sortedBy { it.first }
        for ((_, zone) in ranked) number(zone.node)?.let(::plausible)?.let { return it }
        return null
    }

    // millidegrees or degrees; an offline sensor reads 0 or something absurd
    private fun plausible(raw: Long): Int? {
        val degrees = if (raw > 1000) (raw + 500) / 1000 else raw
        return degrees.toInt().takeIf { it in 1..150 }
    }

    private fun load(node: File): Int? {
        val name = node.name
        return when (name) {
            "gpubusy" -> {
                val parts = text(node)?.trim()?.split(Regex("\\s+")) ?: return null
                val busy = parts.getOrNull(0)?.toLongOrNull() ?: return null
                val total = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
                (busy * 100 / total).toInt().coerceIn(0, 100)
            }
            "gpuinfo" -> {
                // Mali's multi-line node: the busy time in milliseconds ends its first line
                val line = runCatching { node.bufferedReader().use { it.readLine() } }.getOrNull() ?: return null
                val ms = line.trim().split(Regex("\\s+")).lastOrNull()?.toLongOrNull() ?: return null
                val now = SystemClock.elapsedRealtime()
                val before = busyMs
                val beforeAt = busyAt
                busyMs = ms
                busyAt = now
                if (before == null || now <= beforeAt) return null
                ((ms - before).coerceAtLeast(0) * 100 / (now - beforeAt)).toInt().coerceIn(0, 100)
            }
            else -> {
                // the first number of the line: MediaTek's GED gives "loading block idle", the others a plain percent
                val digits = Regex("""\d+""").find(text(node).orEmpty())?.value?.toIntOrNull() ?: return null
                digits.takeIf { it in 0..100 }
            }
        }
    }

    private fun findLoadNodes(): List<File> {
        val found = LinkedHashSet<String>()
        LOAD_NODES.filter { File(it).canRead() }.forEach(found::add)
        for (dir in gpuDirs()) for (name in LOAD_FILES) File(dir, name).takeIf { it.canRead() }?.let { found.add(it.path) }
        LOAD_NODES_LATE.filter { File(it).canRead() }.forEach(found::add)
        // a node that is there but gives nothing now (the GPU asleep) is kept; one that cannot be read at all is not
        return found.map(::File).filter { it.canRead() }
    }

    private fun findClockNodes(): List<File> {
        val found = LinkedHashSet<String>()
        CLOCK_NODES.filter { File(it).canRead() }.forEach(found::add)
        for (dir in gpuDirs()) File(dir, "cur_freq").takeIf { it.canRead() }?.let { found.add(it.path) }
        return found.map(::File)
    }

    // directories that look like the GPU: platform devices and devfreq nodes with a GPU's name
    private fun gpuDirs(): List<File> {
        val dirs = ArrayList<File>()
        File("/sys/devices/platform").listFiles(File::isDirectory)?.filterTo(dirs) { looksLikeGpu(it.name) }
        for (root in listOf("/sys/class/devfreq", "/sys/devices/virtual/devfreq")) {
            File(root).listFiles(File::isDirectory)?.filterTo(dirs) { looksLikeGpu(it.path) }
        }
        return dirs
    }

    private fun looksLikeGpu(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return GPU_TOKENS.any { lower.contains(it) } && listOf("bus", "bw", "memlat", "cpubw").none { lower.contains(it) }
    }

    private fun findZones(): List<Zone> {
        val list = ArrayList<Zone>()
        val seen = HashSet<String>()
        for (root in listOf("/sys/class/thermal", "/sys/devices/virtual/thermal")) {
            val dirs = File(root).listFiles { f -> f.name.startsWith("thermal_zone") } ?: continue
            for (dir in dirs) {
                val type = text(File(dir, "type"))?.trim()?.lowercase(Locale.US) ?: continue
                val temp = File(dir, "temp")
                if (temp.canRead() && seen.add(temp.path)) list.add(Zone(type, temp))
            }
        }
        return list
    }

    private fun number(node: File): Long? = text(node)?.trim()?.toLongOrNull()

    private fun text(node: File): String? = try {
        node.bufferedReader().use { it.readLine() }
    } catch (_: Exception) {
        null
    }

    companion object {
        private val GPU_TOKENS = listOf("gpu", "mali", "g3d", "kgsl", "panfrost", "pvr", "powervr", "xclipse", "sgpu")
        private val LOAD_FILES = listOf("gpu_busy_percentage", "gpu_busy_percent", "gpu_load", "utilisation", "utilization", "load", "gpu_busy", "gpuinfo")
        private val LOAD_NODES = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpubusy",
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
            "/sys/class/misc/mali0/device/utilization",
            "/sys/class/misc/mali0/device/utilisation",
            "/sys/class/misc/mali0/device/gpuinfo",
            "/sys/devices/platform/mali/utilization",
            "/sys/kernel/gpu/gpu_busy",
            "/sys/devices/platform/gpusysfs/gpu_busy",
            "/sys/class/misc/pvrsrvkm/device/utilisation",
            "/sys/class/pvr/utilisation",
            "/sys/class/drm/card0/device/gpu_busy_percent",
            "/sys/class/devfreq/gpu/load",
            "/sys/kernel/ged/hal/gpu_utilization",
            "/sys/module/ged/parameters/gpu_loading",
        )
        // tried after everything above and the scans, for MediaTek phones whose mali0 and platform nodes are closed
        private val LOAD_NODES_LATE = listOf(
            "/sys/class/devfreq/mtk-dvfs-gpu/gpu_loading",
            "/sys/module/mali_kbase/parameters/mali_gpu_utilization",
        )
        private val CLOCK_NODES = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/clock_mhz",
            "/sys/kernel/gpu/gpu_clock",
            "/sys/devices/platform/gpusysfs/gpu_clock",
            "/sys/class/misc/mali0/device/clock",
            "/sys/class/devfreq/gpu/cur_freq",
            "/sys/kernel/ged/hal/current_freqency",
            "/sys/kernel/ged/hal/gpu_clock",
        )
        private val GPU_TEMP_NODES = listOf(
            "/sys/class/kgsl/kgsl-3d0/temp",
            "/sys/class/kgsl/kgsl-3d0/devfreq/temp",
            "/sys/class/misc/mali0/device/temp",
            "/sys/kernel/gpu/temp",
        )

        internal fun privilegedClockPaths(): List<String> = CLOCK_NODES
    }
}
