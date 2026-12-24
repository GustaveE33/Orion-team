package com.orion.emu.hud

import android.content.SharedPreferences

/** One thing the HUD can show; [usual] ones are on until the player says otherwise. */
enum class HudItem(val key: String, val label: String, val usual: Boolean = true) {
    FPS("fps", "Frame rate"),
    GRAPH("graph", "Frame graph"),
    LOW("low", "1% low"),
    FRAMETIME("frametime", "Frame time"),
    API("api", "Graphics API"),
    UPSCALER("upscaler", "Upscaler"),
    FRAMEGEN("framegen", "Orion FG"),
    GPU("gpu", "GPU load"),
    SHIZUKU_GPU("shizuku_gpu", "GPU load (Shizuku)", false),
    GPU_CLOCK("gpuclock", "GPU clock"),
    SHIZUKU_GPU_CLOCK("shizuku_gpuclock", "GPU clock (Shizuku)", false),
    CPU("cpu", "CPU load"),
    SHIZUKU_CPU("shizuku_cpu", "System CPU load", false),
    CPU_CLOCK("cpuclock", "CPU clock"),
    CPU_TEMP("cputemp", "CPU temp (Shizuku)", false),
    GPU_TEMP("gputemp", "GPU temp (Shizuku)", false),
    SOC_TEMP("soctemp", "SoC temp", false),
    RAM("ram", "Memory"),
    TEMP("temp", "Battery temperature"),
    POWER("power", "Power draw"),
    BATTERY("battery", "Battery"),
    HEAT("heat", "Heat warning"),
    RESOLUTION("resolution", "Resolution", false),
    GPU_NAME("gpuname", "GPU name", false),
    CLOCK("clock", "Time of day", false),
}

/** How the performance display looks, for every game; chosen in the game menu. */
data class HudSettings(
    val style: PerformanceHud.Style,
    val corner: PerformanceHud.Corner,
    val backing: Float,
    val scale: Float,
    val items: Set<HudItem>,
) {

    fun applyTo(hud: PerformanceHud) {
        hud.corner = corner
        hud.backing = backing
        hud.scale = scale
        hud.items = items
        hud.style = style
    }

    fun toggled(item: HudItem) = copy(items = if (item in items) items - item else items + item)

    /** The settings as a game with a [wish] of its own sees them: not shown, shown, or null for no wish. */
    fun wished(wish: Boolean?, preferences: SharedPreferences): HudSettings {
        if (wish == null) return this
        if (!wish) return copy(style = PerformanceHud.Style.OFF)
        val last = preferences.getString(LAST, null)?.let { name -> PerformanceHud.Style.values().firstOrNull { it.name == name } }
        return copy(style = last ?: style.takeIf { it != PerformanceHud.Style.OFF } ?: PerformanceHud.Style.BAR)
    }

    /** Keeps the look, which every game shares, and leaves alone whether games without a wish show it. */
    fun keepLook(preferences: SharedPreferences) {
        val edit = preferences.edit().look()
        if (style != PerformanceHud.Style.OFF) {
            edit.putString(LAST, style.name)
            val usual = preferences.getString(STYLE, null)
            if (usual != null && usual != PerformanceHud.Style.OFF.name) edit.putString(STYLE, style.name)
        }
        edit.apply()
    }

    fun save(preferences: SharedPreferences) {
        preferences.edit().putString(STYLE, style.name).look().apply()
    }

    // only what differs from the usual is kept, so that a new item shows up where it should
    private fun SharedPreferences.Editor.look() = putString(CORNER, corner.name).putFloat(BACKING, backing).putFloat(SCALE, scale)
        .putString(CHANGED, HudItem.values().filter { (it in items) != it.usual }.joinToString(",") { it.key })

    companion object {
        private const val STYLE = "hud_style"
        private const val LAST = "hud_last_style"
        private const val CORNER = "hud_corner"
        private const val BACKING = "hud_backing"
        private const val SCALE = "hud_scale"
        private const val CHANGED = "hud_items_changed"
        private const val SHIZUKU_OFF = "hud_shizuku_off_by_default"

        /** The HUD items that need Shizuku; they are now off until the player turns them on. */
        val SHIZUKU_ITEMS = setOf(
            HudItem.SHIZUKU_CPU, HudItem.SHIZUKU_GPU, HudItem.SHIZUKU_GPU_CLOCK,
            HudItem.CPU_TEMP, HudItem.GPU_TEMP, HudItem.SOC_TEMP,
        )

        const val SMALLEST = 0.6f
        const val LARGEST = 2f

        /** The items that are shown when [changed] lists the keys that differ from the usual. */
        fun items(changed: String): Set<HudItem> {
            val flipped = changed.split(',').toSet()
            return HudItem.values().filter { it.usual != (it.key in flipped) }.toSet()
        }

        /**
         * Older builds had the Shizuku metrics on until the player hid them, so a listed Shizuku key
         * meant "off". New builds have them off by default: drop those old keys once so anyone who
         * had hidden them keeps them hidden and everyone else gets the new default.
         */
        internal fun dropOldShizukuChanges(changed: String): String {
            val oldKeys = SHIZUKU_ITEMS.map { it.key }.toSet()
            return changed.split(',').filter { it.isNotEmpty() && it !in oldKeys }.joinToString(",")
        }

        private fun migrate(preferences: SharedPreferences): String {
            val changed = preferences.getString(CHANGED, "").orEmpty()
            if (preferences.getBoolean(SHIZUKU_OFF, false)) return changed
            val cleaned = dropOldShizukuChanges(changed)
            preferences.edit().putString(CHANGED, cleaned).putBoolean(SHIZUKU_OFF, true).apply()
            return cleaned
        }

        /** [shownBefore]: a container that had the old FPS counter on starts with the bar until a style is chosen. */
        fun load(preferences: SharedPreferences, shownBefore: Boolean): HudSettings {
            fun <T : Enum<T>> choice(key: String, values: Array<T>, otherwise: T) =
                preferences.getString(key, null).let { name -> values.firstOrNull { it.name == name } ?: otherwise }
            return HudSettings(
                choice(STYLE, PerformanceHud.Style.values(), if (shownBefore) PerformanceHud.Style.BAR else PerformanceHud.Style.OFF),
                choice(CORNER, PerformanceHud.Corner.values(), PerformanceHud.Corner.TOP_LEFT),
                preferences.getFloat(BACKING, 0.4f),
                preferences.getFloat(SCALE, 1f).coerceIn(SMALLEST, LARGEST),
                items(migrate(preferences)),
            )
        }
    }
}
