package com.orion.emu.ui

import android.os.StatFs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.orion.emu.core.StringUtils
import com.orion.emu.i18n.Text
import com.orion.emu.library.OrionFolder
import com.orion.emu.library.StorageVolumes
import com.orion.emu.library.VolumeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

private data class VolumeReading(
    val label: String,
    val description: String?,
    val kind: VolumeKind,
    val total: Long,
    val free: Long,
    val available: Boolean,
)

private class StorageReading(
    val volumes: List<VolumeReading>,
    val cacheBytes: Long,
    val logBytes: Long,
    val logFiles: Int,
    val containerBytes: Long,
    val gameBytes: Long,
    val systemBytes: Long,
)

/** Total bytes of regular files under [root], without following symbolic links. */
private fun treeSize(root: File): Long {
    if (!root.exists()) return 0L
    if (root.isFile) return root.length()
    var total = 0L
    try {
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile && !Files.isSymbolicLink(file)) total += attrs.size()
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
        })
    } catch (_: Throwable) {
    }
    return total
}

private fun readStorage(context: android.content.Context, folder: OrionFolder): StorageReading {
    val app = context.applicationContext
    val discovered = StorageVolumes.discover(app)
    val volumes = discovered.map { vol ->
        val stats = runCatching { StatFs(vol.root.path) }.getOrNull()
        val total = stats?.totalBytes ?: 0L
        val free = stats?.availableBytes ?: 0L
        VolumeReading(vol.label, vol.description, vol.kind, total, free, stats != null && total > 0)
    }

    val cacheDir = app.cacheDir
    var cacheBytes = listOf("epic-art", "gog-art", "steam-art", "image_cache").sumOf { treeSize(File(cacheDir, it)) }
    cacheDir.listFiles { file -> file.isFile && file.name.startsWith("about-") && file.name.endsWith(".json") }
        ?.forEach { cacheBytes += it.length() }

    val logDir = File(folder.path(), "logs")
    val logList = logDir.listFiles { file -> file.isFile }.orEmpty()
    val logBytes = logList.sumOf { it.length() }

    val imageFs = File(app.filesDir, "imagefs")
    val homeDir = File(imageFs, "home")
    val containerDirs = homeDir.listFiles { file -> file.isDirectory && file.name.startsWith("xuser-") }.orEmpty()
    val containerBytes = containerDirs.filter { !Files.isSymbolicLink(it.toPath()) }.sumOf { treeSize(it) }
    val imageBytes = treeSize(imageFs)
    val homeBytes = treeSize(homeDir)
    val systemBytes = (imageBytes - homeBytes).coerceAtLeast(0L)

    // A game folder on a writable volume; each folder is counted once even when a volume appears under several names.
    val gameRoots = ArrayList<Pair<String, File>>()
    fun addGames(dir: File) {
        if (!dir.isDirectory) return
        val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        for ((existing, _) in gameRoots) {
            if (key == existing || key.startsWith("$existing/") || existing.startsWith("$key/")) return
        }
        gameRoots += key to dir
    }
    discovered.forEach { vol ->
        if (vol.kind == VolumeKind.DOWNLOADS) return@forEach
        addGames(File(vol.root, "OrionGames"))
        vol.storeBase?.let { addGames(File(it, "OrionGames")) }
        vol.appDir?.let { addGames(File(it, "OrionGames")) }
    }
    val gameBytes = gameRoots.sumOf { treeSize(it.second) }

    return StorageReading(volumes, cacheBytes, logBytes, logList.size, containerBytes, gameBytes, systemBytes)
}

private fun volumeIcon(kind: VolumeKind): ImageVector = when (kind) {
    VolumeKind.DOWNLOADS -> Icons.Download
    VolumeKind.PHONE -> Icons.Monitor
    VolumeKind.SD_CARD -> Icons.Disk
    VolumeKind.USB -> Icons.Folder
    VolumeKind.APP_EXTERNAL -> Icons.Folder
}

/** Space on the phone, SD cards and USB drives, and what Orion keeps in it. Only cache and logs can be cleared here. */
@Composable
fun StorageScreen(model: LibraryViewModel) {
    val context = LocalContext.current
    val folder = remember { OrionFolder(context) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var reading by remember { mutableStateOf<StorageReading?>(null) }
    var confirmCache by remember { mutableStateOf(false) }
    var confirmLogs by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(folder, model.storageRevision, revision) {
        reading = withContext(Dispatchers.IO) { readStorage(context, folder) }
    }

    val list = rememberLazyListState()
    val screen = LocalScreenful.current
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val page = PaddingValues(
        start = safe.calculateStartPadding(direction) + screen.gutter,
        end = safe.calculateEndPadding(direction) + screen.gutter,
        top = safe.calculateTopPadding() + 10.dp,
        bottom = safe.calculateBottomPadding() + 16.dp,
    )
    val wide = Modifier.widthIn(max = 620.dp)

    PinnedPage(
        page,
        scrolled = { list.canScrollBackward },
        header = {
            ScreenTitle(
                "Storage",
                modifier = wide,
                onBack = { model.back() },
                actions = { RoundButton(Icons.Sync, "Scan again", onClick = { revision++ }) },
            )
        },
    ) { inner ->
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = inner,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val current = reading
            if (current == null) {
                item {
                    Text("Reading storage…", Modifier.padding(horizontal = 8.dp), color = InkSoft, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                item {
                    SettingsGroup("Volumes", wide) {
                        current.volumes.forEach { vol ->
                            val detail = buildString {
                                append(vol.description ?: when (vol.kind) {
                                    VolumeKind.DOWNLOADS -> "Downloaded files"
                                    VolumeKind.PHONE -> "Internal storage"
                                    VolumeKind.SD_CARD -> "Removable SD card"
                                    VolumeKind.USB -> "USB OTG drive"
                                    VolumeKind.APP_EXTERNAL -> "Orion's folder on a removable drive"
                                })
                                if (vol.available) {
                                    append(" - ")
                                    append(StringUtils.formatBytes((vol.total - vol.free).coerceAtLeast(0L)))
                                    append(" used of ")
                                    append(StringUtils.formatBytes(vol.total))
                                }
                            }
                            SettingRow(
                                title = vol.label,
                                value = if (vol.available) "${StringUtils.formatBytes(vol.free)} free" else "Unavailable",
                                detail = detail,
                                icon = volumeIcon(vol.kind),
                                trailing = {},
                            )
                        }
                    }
                }
                item {
                    SettingsGroup("Orion's use of space", wide) {
                        SettingRow(
                            "Temporary cache",
                            value = StringUtils.formatBytes(current.cacheBytes),
                            detail = "Covers, store art and image cache. Installed games, saves and downloads stay.",
                            icon = Icons.Trash,
                            onClick = if (current.cacheBytes > 0L) ({ confirmCache = true }) else null,
                        )
                        SettingRow(
                            "Logs",
                            value = StringUtils.formatBytes(current.logBytes),
                            detail = if (current.logFiles == 0) "No log files." else "${current.logFiles} log files in the Orion folder. They may show file names; look before sharing one.",
                            icon = Icons.Terminal,
                            onClick = if (current.logFiles > 0) ({ confirmLogs = true }) else null,
                        )
                        SettingRow(
                            "Containers",
                            value = StringUtils.formatBytes(current.containerBytes),
                            detail = "Wine containers and their drives. They are never deleted here.",
                            icon = Icons.Wine,
                            trailing = {},
                        )
                        SettingRow(
                            "Installed games",
                            value = StringUtils.formatBytes(current.gameBytes),
                            detail = "Games under OrionGames on your volumes. Games and saves are never deleted here.",
                            icon = Icons.Play,
                            trailing = {},
                        )
                        SettingRow(
                            "System files",
                            value = StringUtils.formatBytes(current.systemBytes),
                            detail = "Unpacked Linux files, Wine and system packages.",
                            icon = Icons.Cube,
                            trailing = {},
                        )
                    }
                }
            }
            note?.let { message ->
                item {
                    Text(
                        message,
                        Modifier.padding(horizontal = 8.dp),
                        color = InkSoft,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    if (confirmCache) {
        GlassDialog(
            "Clear cache?",
            { confirmCache = false },
            actions = {
                ButtonRow {
                    GlassButton("Cancel") { confirmCache = false }
                    GlassButton("Clear", tint = Danger) {
                        confirmCache = false
                        model.clearCache { result ->
                            note = result
                            revision++
                        }
                    }
                }
            },
        ) {
            Text(
                "Temporary covers, store art and image cache are removed. Installed games, saves and downloads stay.",
                Modifier.padding(horizontal = 6.dp),
                color = InkSoft,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (confirmLogs) {
        GlassDialog(
            "Delete the logs?",
            { confirmLogs = false },
            actions = {
                ButtonRow {
                    GlassButton("Cancel") { confirmLogs = false }
                    GlassButton("Delete", tint = Danger) {
                        confirmLogs = false
                        scope.launch {
                            val done = withContext(Dispatchers.IO) {
                                val logDir = File(folder.path(), "logs")
                                val files = logDir.listFiles { file -> file.isFile }.orEmpty()
                                val bytes = files.sumOf { it.length() }
                                val count = files.count { it.delete() }
                                count to bytes
                            }
                            note = "Removed ${done.first} log files (${StringUtils.formatBytes(done.second)}). Games and saves are not touched."
                            revision++
                        }
                    }
                }
            },
        ) {
            Text(
                "Log files in the Orion folder are deleted. Games and saves are not touched.",
                Modifier.padding(horizontal = 6.dp),
                color = InkSoft,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}