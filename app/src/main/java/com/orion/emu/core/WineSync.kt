package com.orion.emu.core

import java.io.File

/**
 * Wine / Proton thread-synchronisation mode (`esync`, `ntsync`, `fsync`, `wineserver`), stored on containers and
 * shortcuts as `syncMode` and translated into the environment variables Wine and Proton read at launch.
 */
object WineSync {
    const val KEY = "syncMode"
    const val AUTO = "auto"
    const val ESYNC = "esync"
    const val NTSYNC = "ntsync"
    const val FSYNC = "fsync"
    const val WINESERVER = "wineserver"
    const val DEFAULT = AUTO

    private val SYNC_VARS = setOf(
        "WINEESYNC",
        "WINEFSYNC",
        "WINENTSYNC",
        "WINE_USE_NTSYNC",
        "PROTON_USE_NTSYNC",
        "PROTON_NO_ESYNC",
        "PROTON_NO_FSYNC",
    )

    @JvmStatic
    fun normalize(value: String?): String = when (value?.trim()?.lowercase()) {
        AUTO -> AUTO
        NTSYNC -> NTSYNC
        FSYNC -> FSYNC
        WINESERVER -> WINESERVER
        ESYNC -> ESYNC
        else -> DEFAULT
    }

    /** Resolves `auto` to `ntsync` when supported by the kernel, otherwise `esync`. */
    @JvmStatic
    @JvmOverloads
    fun effectiveMode(mode: String?, ntsyncSupported: Boolean = ntsyncAvailable()): String {
        val normalized = normalize(mode)
        return if (normalized == AUTO) (if (ntsyncSupported) NTSYNC else ESYNC) else normalized
    }

    /** Reads legacy sync environment variables into a sync mode, or null if none are present. */
    @JvmStatic
    fun inferFromEnvVars(envText: String?): String? {
        if (envText.isNullOrBlank()) return null
        val map = LinkedHashMap<String, String>()
        for (token in envText.split(' ')) {
            val idx = token.indexOf('=')
            if (idx > 0) map[token.substring(0, idx)] = token.substring(idx + 1)
        }
        val hasAny = SYNC_VARS.any { it in map }
        if (!hasAny) return null
        return when {
            map["WINENTSYNC"] == "1" || map["WINE_USE_NTSYNC"] == "1" || map["PROTON_USE_NTSYNC"] == "1" -> NTSYNC
            map["WINEFSYNC"] == "1" -> FSYNC
            map["WINEESYNC"] == "0" || map["PROTON_NO_ESYNC"] == "1" -> WINESERVER
            else -> ESYNC
        }
    }

    /**
     * Resolves the effective sync mode from explicit settings and (when an older container/shortcut has not stored
     * [KEY] yet) legacy sync environment variables.
     */
    @JvmStatic
    fun resolve(
        containerSyncMode: String?,
        shortcutSyncMode: String?,
        containerEnvVars: String?,
        shortcutEnvVars: String?,
    ): String {
        if (!shortcutSyncMode.isNullOrEmpty()) return normalize(shortcutSyncMode)
        inferFromEnvVars(shortcutEnvVars)?.let { return it }
        if (!containerSyncMode.isNullOrEmpty()) return normalize(containerSyncMode)
        return inferFromEnvVars(containerEnvVars) ?: DEFAULT
    }

    /** Removes legacy sync variables from a space-separated `envVars` string when `syncMode` takes over. */
    @JvmStatic
    fun stripSyncEnvVars(envText: String?): String {
        if (envText.isNullOrBlank()) return ""
        return envText.split(' ')
            .filter { token ->
                if (token.isEmpty()) return@filter false
                val idx = token.indexOf('=')
                val key = if (idx > 0) token.substring(0, idx) else token
                key !in SYNC_VARS
            }
            .joinToString(" ")
    }

    /** Applies the chosen sync mode's variables to [env], clearing conflicting sync flags. */
    @JvmStatic
    fun apply(env: EnvVars, mode: String?) = apply(env, mode, ntsyncAvailable())

    /** Applies [mode] using [ntsyncSupported] when resolving [AUTO]. */
    @JvmStatic
    fun apply(env: EnvVars, mode: String?, ntsyncSupported: Boolean) {
        when (effectiveMode(mode, ntsyncSupported)) {
            NTSYNC -> {
                env.put("WINEESYNC", "0")
                env.put("WINEFSYNC", "0")
                env.put("WINENTSYNC", "1")
                env.put("WINE_USE_NTSYNC", "1")
                env.put("PROTON_USE_NTSYNC", "1")
                env.remove("PROTON_NO_ESYNC")
                env.remove("PROTON_NO_FSYNC")
            }
            FSYNC -> {
                env.put("WINEESYNC", "0")
                env.put("WINEFSYNC", "1")
                env.put("WINENTSYNC", "0")
                env.put("WINE_USE_NTSYNC", "0")
                env.put("PROTON_USE_NTSYNC", "0")
                env.put("PROTON_NO_ESYNC", "1")
                env.remove("PROTON_NO_FSYNC")
            }
            WINESERVER -> {
                env.put("WINEESYNC", "0")
                env.put("WINEFSYNC", "0")
                env.put("WINENTSYNC", "0")
                env.put("WINE_USE_NTSYNC", "0")
                env.put("PROTON_USE_NTSYNC", "0")
                env.put("PROTON_NO_ESYNC", "1")
                env.put("PROTON_NO_FSYNC", "1")
            }
            else -> {
                env.put("WINEESYNC", "1")
                env.put("WINEFSYNC", "0")
                env.put("WINENTSYNC", "0")
                env.put("WINE_USE_NTSYNC", "0")
                env.put("PROTON_USE_NTSYNC", "0")
                env.remove("PROTON_NO_ESYNC")
                env.put("PROTON_NO_FSYNC", "1")
            }
        }
    }

    @JvmStatic
    fun ntsyncAvailable(): Boolean {
        val node = File("/dev/ntsync")
        return node.canRead() && node.canWrite()
    }

    @JvmStatic
    fun ntsyncExists(): Boolean = File("/dev/ntsync").exists()
}
