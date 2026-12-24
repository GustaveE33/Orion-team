package com.orion.emu.library

import android.content.Context
import android.util.Log
import com.orion.emu.contents.ContentsManager
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Which installed Wine layers can run DirectAudio (the Wine to AAudio driver, winedirectaudio), and keeps each
 * layer on the newest bundled driver. Ported from Bannerlator.
 */
object DirectAudioSupport {
    private const val TAG = "DirectAudio"
    private const val MARKER = ".directaudio_bundled"
    private val WINE10_BUILDS = listOf("10.0-4", "10.0-34")

    const val UNSUPPORTED_NOTE = "Unsupported Proton: this Wine layer doesn't include DirectAudio. Games will use PulseAudio"

    private var known: Map<String, String>? = null

    fun layerDir(context: Context, wineVersion: String?): File? {
        if (wineVersion.isNullOrBlank()) return null
        val profile = ContentsManager(context).getProfileByEntryName(wineVersion) ?: return null
        return ContentsManager.getInstallDir(context, profile).takeIf { it.isDirectory }
    }

    private fun wineDir(layer: File) = File(layer, "lib/wine")

    private fun isArm64ec(layer: File) =
        File(wineDir(layer), "aarch64-unix").isDirectory && File(wineDir(layer), "aarch64-windows").isDirectory

    private fun shipsDriver(layer: File) =
        File(wineDir(layer), "aarch64-unix/winedirectaudio.so").isFile &&
            File(wineDir(layer), "aarch64-windows/winedirectaudio.drv").isFile

    fun bundledSet(layer: File): String? {
        if (!isArm64ec(layer)) return null
        val name = layer.name
        return when {
            name.contains("11.0-") -> if (usesSystemThreads(layer)) "wine11-systhread" else "wine11"
            WINE10_BUILDS.any { name.contains(it) } -> "wine10"
            else -> null
        }
    }

    private fun usesSystemThreads(layer: File): Boolean {
        val pulse = File(wineDir(layer), "aarch64-unix/winepulse.so")
        if (!pulse.isFile) return false
        return runCatching { String(pulse.readBytes(), Charsets.ISO_8859_1).contains("PsCreateSystemThread") }.getOrDefault(false)
    }

    @JvmStatic
    fun isSupported(context: Context, wineVersion: String?): Boolean {
        val layer = layerDir(context, wineVersion) ?: return false
        if (!isArm64ec(layer)) return false
        return shipsDriver(layer) || bundledSet(layer) != null
    }

    private fun bundledVersion(context: Context, set: String): String? =
        runCatching { context.assets.open("directaudio/$set/version.txt").bufferedReader().use { it.readText().trim() } }.getOrNull()

    private fun layerVersion(context: Context, layer: File): String? {
        val unixDir = File(wineDir(layer), "aarch64-unix")
        val so = File(unixDir, "winedirectaudio.so")
        if (!so.isFile) return null
        val marker = File(unixDir, MARKER)
        if (marker.isFile) {
            runCatching { marker.readText().trim().substringAfterLast(' ') }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return knownBuilds(context)[sha256(so)]
    }

    private fun knownBuilds(context: Context): Map<String, String> = known ?: runCatching {
        context.assets.open("directaudio/known-builds.txt").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull { line -> line.trim().split(' ').takeIf { it.size >= 2 }?.let { it[0] to it[1] } }
                .toMap()
        }
    }.getOrDefault(emptyMap()).also { known = it }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun compareVersions(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    @JvmStatic
    fun installDriver(context: Context, wineVersion: String?): Boolean {
        try {
            val layer = layerDir(context, wineVersion) ?: return false
            val set = bundledSet(layer) ?: return shipsDriver(layer)
            val want = bundledVersion(context, set) ?: return shipsDriver(layer)
            val unixDir = File(wineDir(layer), "aarch64-unix")
            val marker = File(unixDir, MARKER)
            val tag = "$set $want"
            if (marker.isFile && runCatching { marker.readText().trim() }.getOrNull() == tag) return true
            if (shipsDriver(layer)) {
                val have = layerVersion(context, layer)
                if (have == null) {
                    Log.i(TAG, "${layer.name}: keeping its own driver (build not recognised)")
                    return true
                }
                if (compareVersions(have, want) > 0 || (compareVersions(have, want) == 0 && !marker.isFile)) {
                    Log.i(TAG, "${layer.name}: keeping its own driver v$have (bundled v$want)")
                    return true
                }
            }
            val sdk = if (android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) >= 16384) "sdk35" else "sdk28"
            val src = "directaudio/$set/$sdk/"
            copyAsset(context, src + "winedirectaudio.so", File(unixDir, "winedirectaudio.so"))
            copyAsset(context, src + "winedirectaudio-aarch64.drv", File(wineDir(layer), "aarch64-windows/winedirectaudio.drv"))
            val win32Dir = File(wineDir(layer), "i386-windows")
            if (win32Dir.isDirectory) copyAsset(context, src + "winedirectaudio-i386.drv", File(win32Dir, "winedirectaudio.drv"))
            marker.writeText(tag)
            Log.i(TAG, "installed bundled driver v$want ($set/$sdk) -> ${layer.name}")
            return true
        } catch (e: Exception) {
            Log.w(TAG, "driver installation failed", e)
            return false
        }
    }

    private fun copyAsset(context: Context, asset: String, dst: File) {
        val tmp = File(dst.parentFile, dst.name + ".new")
        context.assets.open(asset).use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
        tmp.setReadable(true, false)
        tmp.setExecutable(true, false)
        if (!tmp.renameTo(dst)) {
            tmp.delete()
            throw IOException("could not replace ${dst.path}")
        }
    }
}
