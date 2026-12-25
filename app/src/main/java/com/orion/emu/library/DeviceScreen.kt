package com.orion.emu.library

import android.content.Context
import android.view.WindowManager

/**
 * Resolutions in the shape of this phone's panel, so that a game fills it without black bars. The choice of heights and
 * the lower bound of 16:9 follow DroidDeck's session sizes.
 */
object DeviceScreen {

    /** The stored resolution that means "this phone's shape", worked out when a game starts. */
    const val AUTO = "auto"

    /** A stored resolution as "WxH". */
    fun resolve(context: Context, stored: String): String = if (stored == AUTO) recommended(context) else stored

    /** Width and height of the panel, long side first. */
    fun panel(context: Context): Pair<Int, Int> {
        @Suppress("DEPRECATION")
        val mode = context.getSystemService(WindowManager::class.java).defaultDisplay.mode
        return maxOf(mode.physicalWidth, mode.physicalHeight) to minOf(mode.physicalWidth, mode.physicalHeight)
    }

    /** "WxH" in the panel's shape, [height] lines high; never narrower than 16:9. */
    fun fitting(panel: Pair<Int, Int>, height: Int): String {
        val shape = maxOf(panel.first.toFloat() / panel.second.coerceAtLeast(1), 16f / 9f)
        val lines = minOf(height, panel.second) and 1.inv()
        return "${(lines * shape).toInt() and 1.inv()}x$lines"
    }

    /** Lower panel-shaped resolutions (540p, 600p) that automatically engage Snapdragon GSR 1 upscaling. */
    fun performanceSizes(panel: Pair<Int, Int>): List<String> =
        listOf(540, 600).filter { it < panel.second }.map { fitting(panel, it) }.distinct()

    /** 720, 900 and the panel's own height, as far as the panel reaches, smallest first. */
    fun sizes(panel: Pair<Int, Int>): List<String> =
        listOf(720, 900, panel.second).filter { it <= panel.second }.map { fitting(panel, it) }.distinct()

    /** What "auto" stands for: the panel's shape at 720 lines. */
    fun recommended(context: Context): String = fitting(panel(context), 720)
}
