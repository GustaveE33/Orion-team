package com.orion.emu.core

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * Manages the user-supplied `Lossless.dll` and its device-compiled SPIR-V cache for LSFG Native.
 */
object LosslessManager {
    private const val DLL_DIR = "lsfg-vk"
    private const val DLL_NAME = "Lossless.dll"
    private const val CACHE_DIR = "lsfg-native"
    private const val CACHE_NAME = "shaders.cache"

    data class Status(
        val dllInstalled: Boolean,
        val cacheReady: Boolean,
        val variantName: String,
        val steamDllAvailable: Boolean,
        val detail: String,
    )

    sealed class ImportResult {
        data class Ready(val variantName: String) : ImportResult()
        data class Error(val message: String) : ImportResult()
    }

    @JvmStatic
    fun dllFile(context: Context): File = File(File(context.filesDir, DLL_DIR), DLL_NAME)

    @JvmStatic
    fun cacheFile(context: Context): File = File(File(context.filesDir, CACHE_DIR), CACHE_NAME)

    @JvmStatic
    fun findSteamDll(context: Context): File? {
        val steamCommon = File(context.filesDir, "steam/client/steamapps/common")
        val direct = File(File(steamCommon, "Lossless Scaling"), DLL_NAME)
        if (direct.isFile && direct.length() > 0L) return direct
        val listed = steamCommon.listFiles()?.firstOrNull { dir ->
            dir.isDirectory && File(dir, DLL_NAME).isFile
        }?.let { File(it, DLL_NAME) }
        return listed?.takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Returns the cache path if LSFG Native has usable compiled shaders (building from `Lossless.dll` or Steam if present).
     */
    @JvmStatic
    fun resolveReadyCachePath(context: Context): String {
        val dll = dllFile(context)
        val cache = cacheFile(context)
        if (cache.isFile && cache.length() > 0L) {
            if (dll.isFile && LsfgNative.nativeCacheMatchesSource(cache.absolutePath, dll.absolutePath)) {
                return cache.absolutePath
            }
            if (!dll.isFile && LsfgNative.nativeCacheVariant(cache.absolutePath) != LsfgNative.VARIANT_NONE) {
                return cache.absolutePath
            }
        }
        val source = when {
            dll.isFile -> dll
            else -> findSteamDll(context)
        } ?: return ""
        return if (buildCache(source, cache)) cache.absolutePath else ""
    }

    @JvmStatic
    fun status(context: Context): Status {
        val dll = dllFile(context)
        val cache = cacheFile(context)
        val steamDll = findSteamDll(context)
        val dllOk = dll.isFile && dll.length() > 0L
        val variant = if (cache.isFile) LsfgNative.nativeCacheVariant(cache.absolutePath) else LsfgNative.VARIANT_NONE
        val cacheOk = cache.isFile && variant != LsfgNative.VARIANT_NONE &&
            (!dllOk || LsfgNative.nativeCacheMatchesSource(cache.absolutePath, dll.absolutePath))
        val variantLabel = if (cacheOk) LsfgNative.nativeVariantName(variant).orEmpty() else ""
        val detail = when {
            cacheOk && dllOk -> "Ready ($variantLabel)"
            cacheOk -> "Cache ready ($variantLabel)"
            dllOk -> "DLL imported; shader cache needs rebuild"
            steamDll != null -> "Found in Orion Steam library; ready to import"
            else -> "Not imported (required only for LSFG Native)"
        }
        return Status(
            dllInstalled = dllOk,
            cacheReady = cacheOk,
            variantName = variantLabel,
            steamDllAvailable = steamDll != null,
            detail = detail,
        )
    }

    fun importFromUri(context: Context, uri: Uri): ImportResult {
        val target = dllFile(context)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "$DLL_NAME.tmp")
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return ImportResult.Error("Could not open the selected file.")
            stream.use { input ->
                FileOutputStream(temp).use { out -> input.copyTo(out) }
            }
            return finalizeImport(temp, target, cacheFile(context))
        } catch (t: Throwable) {
            temp.delete()
            return ImportResult.Error(t.message ?: "Failed to read Lossless.dll.")
        }
    }

    fun importFromFile(context: Context, source: File): ImportResult {
        if (!source.isFile) return ImportResult.Error("Lossless.dll was not found at that location.")
        val target = dllFile(context)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "$DLL_NAME.tmp")
        return try {
            source.inputStream().use { input ->
                FileOutputStream(temp).use { out -> input.copyTo(out) }
            }
            finalizeImport(temp, target, cacheFile(context))
        } catch (t: Throwable) {
            temp.delete()
            ImportResult.Error(t.message ?: "Failed to copy Lossless.dll.")
        }
    }

    fun rebuildCache(context: Context): ImportResult {
        val dll = dllFile(context)
        if (!dll.isFile) return ImportResult.Error("No Lossless.dll installed.")
        val cache = cacheFile(context)
        if (!buildCache(dll, cache)) {
            val status = LsfgNative.nativeValidateDll(dll.absolutePath)
            val name = LsfgNative.nativeStatusName(status) ?: "status $status"
            return ImportResult.Error("Could not extract shaders ($name).")
        }
        val variant = LsfgNative.nativeCacheVariant(cache.absolutePath)
        return ImportResult.Ready(LsfgNative.nativeVariantName(variant) ?: "compiled")
    }

    fun remove(context: Context) {
        dllFile(context).delete()
        cacheFile(context).delete()
    }

    private fun finalizeImport(tempDll: File, finalDll: File, finalCache: File): ImportResult {
        val status = LsfgNative.nativeValidateDll(tempDll.absolutePath)
        if (status != LsfgNative.STATUS_OK) {
            tempDll.delete()
            val reason = LsfgNative.nativeStatusName(status) ?: "status $status"
            return ImportResult.Error("Not a valid Lossless.dll ($reason). Pick Lossless.dll from Lossless Scaling.")
        }
        if (finalDll.exists()) finalDll.delete()
        if (!tempDll.renameTo(finalDll)) {
            tempDll.copyTo(finalDll, overwrite = true)
            tempDll.delete()
        }
        if (!buildCache(finalDll, finalCache)) {
            return ImportResult.Error("Lossless.dll opened, but shader translation failed.")
        }
        val variant = LsfgNative.nativeCacheVariant(finalCache.absolutePath)
        return ImportResult.Ready(LsfgNative.nativeVariantName(variant) ?: "compiled")
    }

    private fun buildCache(dll: File, cache: File): Boolean {
        cache.parentFile?.mkdirs()
        val temp = File(cache.parentFile, "$CACHE_NAME.tmp")
        temp.delete()
        val status = LsfgNative.nativeBuildCache(dll.absolutePath, temp.absolutePath, false)
        if (status != LsfgNative.STATUS_OK || !temp.isFile || temp.length() <= 0L) {
            temp.delete()
            return false
        }
        if (cache.exists()) cache.delete()
        if (!temp.renameTo(cache)) {
            temp.copyTo(cache, overwrite = true)
            temp.delete()
        }
        return true
    }
}
