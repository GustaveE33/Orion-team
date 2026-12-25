package com.orion.emu.core

import java.io.File

/**
 * Classifies heterogeneous big.LITTLE / Prime+Performance CPU clusters from sysfs max frequencies
 * and provides safe affinity defaults with fallbacks when frequencies are unreadable.
 */
object CpuTopology {
    private val lock = Any()
    @Volatile
    private var cachedFreqs: List<Long?>? = null

    /** Reads per-core max frequencies in kHz from sysfs, caching for the process lifetime. */
    @JvmStatic
    @JvmOverloads
    fun coreFreqsKhz(processorCount: Int = Runtime.getRuntime().availableProcessors()): List<Long?> {
        cachedFreqs?.takeIf { it.size == processorCount }?.let { return it }
        synchronized(lock) {
            cachedFreqs?.takeIf { it.size == processorCount }?.let { return it }
            val freqs = List(processorCount) { core -> readCoreMaxFreqKhz(core) }
            cachedFreqs = freqs
            return freqs
        }
    }

    private fun readCoreMaxFreqKhz(core: Int): Long? {
        val base = "/sys/devices/system/cpu/cpu$core/cpufreq"
        return readPositiveLong("$base/cpuinfo_max_freq") ?: readPositiveLong("$base/scaling_max_freq")
    }

    private fun readPositiveLong(path: String): Long? = runCatching {
        File(path).readText().trim().toLongOrNull()?.takeIf { it > 0 }
    }.getOrNull()

    private fun detectFastCores(
        processorCount: Int,
        maxFreqsKhz: List<Long?>,
        requireAllKnown: Boolean,
    ): List<Int>? {
        if (processorCount <= 0) return emptyList()
        val valid = maxFreqsKhz.take(processorCount).mapIndexedNotNull { idx, freq ->
            if (freq != null && freq > 0L) idx to freq else null
        }
        val minimumKnown = if (requireAllKnown) processorCount else 2
        if (valid.size < minimumKnown) return null
        val minFreq = valid.minOf { it.second }
        val maxFreq = valid.maxOf { it.second }
        if (maxFreq <= minFreq) return null
        return valid.filter { it.second > minFreq }.map { it.first }
    }

    /**
     * Returns indices of performance (non-LITTLE) cores on heterogeneous SoCs, or falls back to
     * upper-half / all cores when the SoC is homogeneous or sysfs frequencies are unavailable.
     */
    @JvmStatic
    @JvmOverloads
    fun performanceCores(
        processorCount: Int = Runtime.getRuntime().availableProcessors(),
        maxFreqsKhz: List<Long?> = coreFreqsKhz(processorCount),
    ): List<Int> {
        if (processorCount <= 0) return emptyList()
        val faster = detectFastCores(processorCount, maxFreqsKhz, requireAllKnown = false)
        if (faster != null && faster.size >= 2) return faster
        return if (processorCount >= 4) (processorCount / 2 until processorCount).toList() else (0 until processorCount).toList()
    }

    /**
     * Default 64-bit affinity list: avoids LITTLE cores when at least 3 fast cores (and >= half the SoC)
     * exist, otherwise keeps all cores so narrow 2+6 configurations do not starve multi-threaded games.
     */
    @JvmStatic
    @JvmOverloads
    fun defaultCpuList(
        processorCount: Int = Runtime.getRuntime().availableProcessors(),
        maxFreqsKhz: List<Long?> = coreFreqsKhz(processorCount),
    ): String {
        if (processorCount <= 0) return ""
        val faster = detectFastCores(processorCount, maxFreqsKhz, requireAllKnown = true)
        if (faster != null && faster.size >= 3 && faster.size * 2 >= processorCount) {
            return format(faster)
        }
        return format((0 until processorCount).toList())
    }

    /** Default 32-bit/WoW64 affinity list: prefers detected performance cores, or upper-half fallback. */
    @JvmStatic
    @JvmOverloads
    fun defaultWow64CpuList(
        processorCount: Int = Runtime.getRuntime().availableProcessors(),
        maxFreqsKhz: List<Long?> = coreFreqsKhz(processorCount),
    ): String {
        if (processorCount <= 0) return ""
        return format(performanceCores(processorCount, maxFreqsKhz))
    }

    @JvmStatic
    fun format(cores: List<Int>): String = cores.joinToString(",")
}
