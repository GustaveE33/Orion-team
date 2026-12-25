package com.orion.emu

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.orion.emu.i18n.Tr
import com.orion.emu.library.Reports
import com.orion.emu.ui.covers
import com.orion.emu.ui.headers
import com.orion.emu.ui.initializeAccent
import com.orion.emu.ui.initializeAppearance
import com.orion.emu.ui.initializeLook
import java.io.File

class OrionApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        com.orion.emu.library.Downloader.load(this)
        instance = this
        Reports.install(this)
        initializeAccent(this)
        initializeLook(this)
        initializeAppearance(this)
        Tr.init(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.15)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "image_cache"))
                .maxSizeBytes(64L * 1024 * 1024)
                .build()
        }
        .respectCacheHeaders(false)
        .build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            headers.evictAll()
            covers.evictAll()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        headers.evictAll()
        covers.evictAll()
    }

    companion object {
        @Volatile
        var instance: OrionApplication? = null
            private set
    }
}
