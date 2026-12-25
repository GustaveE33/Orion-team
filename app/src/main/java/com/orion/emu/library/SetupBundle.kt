package com.orion.emu.library

import android.content.Context
import android.os.Environment
import android.system.Os
import androidx.preference.PreferenceManager
import com.orion.emu.container.Container
import com.orion.emu.container.ContainerManager
import com.orion.emu.contents.ContentsManager
import com.orion.emu.core.Packs
import com.orion.emu.core.WineInfo
import com.orion.emu.core.WineThemeManager
import com.orion.emu.epic.EpicAccount
import com.orion.emu.epic.EpicAuth
import com.orion.emu.gog.GogAccount
import com.orion.emu.gog.GogAuth
import com.orion.emu.midi.MidiManager
import com.orion.emu.steam.SafeFiles
import com.orion.emu.steam.SteamAccount
import com.orion.emu.steam.SteamLibrary
import com.orion.emu.steam.SteamPlay
import com.orion.emu.xenvironment.ImageFs
import com.orion.emu.xenvironment.ImageFsInstaller
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermission
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Full, selective backup and restore in `/sdcard/Orion/SetupBackup` (which survives uninstalls).
 * Supports choosing what to back up and what to restore across settings, system files/Proton,
 * store logins/libraries (Steam, GOG, Epic), and game saves/cloud state.
 */
object SetupBundle {
    private const val FOLDER_NAME = "SetupBackup"
    private const val META_FILE = "setup-meta.json"
    private const val BACKUP_FILE = "orion-backup.zip"
    private const val IMAGEFS_ARCHIVE = "imagefs.tzst"
    private const val CONTENTS_ARCHIVE = "contents.tzst"
    private const val PACKS_ARCHIVE = "packs.tar"
    private const val MANIFEST_ARCHIVE = "manifest.tar"
    private const val EXTRAS_ARCHIVE = "extras.tar"
    private const val ACCOUNTS_FILE = "accounts.json"
    private const val STORES_ARCHIVE = "stores.tar"
    private const val SAVES_ARCHIVE = "saves.tzst"
    private const val FORMAT = 3
    private const val IO_BUF = 64 * 1024

    enum class Category(val key: String, val title: String, val detail: String) {
        SETTINGS(
            "settings",
            "Settings, library & controls",
            "App preferences, containers, shortcuts, collections, soundfonts and control profiles",
        ),
        SYSTEM(
            "system",
            "System files & Proton / Wine",
            "Linux system files (imagefs), Proton/Wine builds, DXVK, VKD3D, Box64, drivers and packs",
        ),
        ACCOUNTS(
            "accounts",
            "Store logins & libraries",
            "Steam, GOG and Epic sign-ins, store game lists and achievements (keep SetupBackup private)",
        ),
        SAVES(
            "saves",
            "Game saves & cloud state",
            "Save backups, save locations, store cloud states and container user save folders",
        ),
    }

    private val SETTINGS_PREF_FILES = listOf(
        "default",
        "playtime_stats",
        "orion_downloads",
        "orion_setup",
        "contents_manager_prefs",
        "saves",
        "stores",
        "manifest",
    )

    private val STORE_PREF_FILES = listOf("steam", "gog", "epic")

    private val TRANSIENT_DEFAULT_PREFS = setOf("orion_return_to_game", "orion_played", "orion_return_to_setup")

    private val SAVE_CACHE_DIRS = setOf("Temp", "tmp", "Cache", "Code Cache", "GPUCache", "ShaderCache", "CrashDumps", "DawnCache", "GrShaderCache")

    internal val APK_MANAGED_IMAGEFS_LIBS = setOf(
        "usr/lib/libfakeinput.so",
        "usr/lib/libdirshim.so",
        "usr/lib/libforce_ssbs.so",
        "usr/lib/libaudiotap.so",
    )

    /**
     * Container `extraData` keys that track runtime DLL/component extractions into `.wine/drive_c` or `imagefs`.
     * Clearing these on export/restore forces Orion to re-verify & extract required emulator, DXVK/VKD3D, WinComponent,
     * audio, and registry files onto newly created or restored containers instead of falsely skipping them.
     */
    internal val EXTRACTION_STAMPS = listOf(
        "imgVersion",
        "dxwrapper",
        "dxwrapperVerified",
        "wincomponents",
        "box64Version",
        "fexcoreVersion",
        "appliedBox64ecVersion",
        "startupSelection",
        "desktopTheme",
        "audioDriver",
        "graphicsDriver",
    )

    data class Summary(
        val created: Long,
        val appVersion: String,
        val containers: Int,
        val games: Int,
        val sizeBytes: Long,
        val available: Set<Category>,
        val accounts: List<String>,
    )

    data class ExportResult(val categories: Set<Category>, val packages: Int, val packs: Int, val path: String)
    data class ImportResult(
        val categories: Set<Category>,
        val packages: Int,
        val packs: Int,
        val settingsRestored: Boolean,
        val systemRestored: Boolean,
        val accountsRestored: Int,
        val savesRestored: Int,
    )

    fun folder(context: Context): File {
        val base = Environment.getExternalStorageDirectory()
        return File(File(base, "Orion"), FOLDER_NAME)
    }

    fun hasBackup(context: Context): Boolean {
        val dir = folder(context)
        return File(dir, META_FILE).isFile ||
            File(dir, BACKUP_FILE).isFile ||
            File(dir, IMAGEFS_ARCHIVE).isFile ||
            File(dir, PACKS_ARCHIVE).isFile ||
            File(dir, CONTENTS_ARCHIVE).isFile ||
            File(dir, ACCOUNTS_FILE).isFile ||
            File(dir, STORES_ARCHIVE).isFile ||
            File(dir, SAVES_ARCHIVE).isFile
    }

    fun inspect(context: Context): Summary? {
        val dir = folder(context)
        if (!hasBackup(context)) return null
        val meta = File(dir, META_FILE).takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val available = LinkedHashSet<Category>()
        if (File(dir, BACKUP_FILE).isFile || meta?.optJSONObject("prefs") != null) available += Category.SETTINGS
        if (File(dir, IMAGEFS_ARCHIVE).isFile || File(dir, PACKS_ARCHIVE).isFile || File(dir, CONTENTS_ARCHIVE).isFile) available += Category.SYSTEM
        if (File(dir, ACCOUNTS_FILE).isFile || File(dir, STORES_ARCHIVE).isFile || meta?.optJSONObject("storePrefs") != null) available += Category.ACCOUNTS
        if (File(dir, SAVES_ARCHIVE).isFile) available += Category.SAVES

        val accountsJson = File(dir, ACCOUNTS_FILE).takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val accounts = ArrayList<String>().apply {
            if (accountsJson?.has("steam") == true) add("Steam")
            if (accountsJson?.has("gog") == true) add("GOG")
            if (accountsJson?.has("epic") == true) add("Epic")
        }

        val zipSummary = File(dir, BACKUP_FILE).takeIf { it.isFile }?.let { f ->
            runCatching { f.inputStream().use { Backup.summary(Backup.read(it)) } }.getOrNull()
        }

        val sizeBytes = dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        val created = meta?.optLong("created")?.takeIf { it > 0L }
            ?: zipSummary?.created
            ?: File(dir, META_FILE).takeIf { it.isFile }?.lastModified()
            ?: dir.lastModified()
        val appVersion = meta?.optString("app").orEmpty().ifEmpty { zipSummary?.appVersion.orEmpty() }
        val containers = meta?.optJSONArray("containersFull")?.length() ?: zipSummary?.containers ?: 0
        val games = zipSummary?.games ?: 0

        return Summary(created, appVersion, containers, games, sizeBytes, available, accounts)
    }

    fun deleteBackup(context: Context) {
        val dir = folder(context)
        if (dir.exists()) SafeFiles.delete(dir)
    }

    // ---- Tar / Zstd helpers (preserving symlinks & POSIX modes cleanly across /sdcard boundaries) ----

    internal fun packDirectory(
        srcDir: File,
        destFile: File,
        compressZstd: Boolean,
        excludeTopLevel: Set<String> = emptySet(),
        shouldExclude: (relPath: String, file: File, isSymlink: Boolean) -> Boolean = { _, _, _ -> false },
    ): Int {
        if (!srcDir.isDirectory) return 0
        destFile.parentFile?.mkdirs()
        val part = File(destFile.path + ".part")
        var count = 0
        try {
            val rawOut = BufferedOutputStream(FileOutputStream(part), IO_BUF)
            val stream: OutputStream = if (compressZstd) ZstdCompressorOutputStream(rawOut, 1) else rawOut
            TarArchiveOutputStream(stream).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                val children = srcDir.listFiles().orEmpty().sortedBy { it.name }
                for (child in children) {
                    if (child.name in excludeTopLevel) continue
                    count += writeTarNode(tar, child, child.name, ByteArray(IO_BUF), shouldExclude)
                }
                tar.finish()
            }
            if (destFile.exists()) destFile.delete()
            if (!part.renameTo(destFile)) throw IOException("Could not save ${destFile.name}")
            return count
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    private fun writeTarNode(
        tar: TarArchiveOutputStream,
        file: File,
        relPath: String,
        buf: ByteArray,
        shouldExclude: (relPath: String, file: File, isSymlink: Boolean) -> Boolean,
    ): Int {
        val path = file.toPath()
        val isSym = Files.isSymbolicLink(path)
        if (shouldExclude(relPath, file, isSym)) return 0
        if (isSym) {
            val target = Files.readSymbolicLink(path).toString()
            val entry = TarArchiveEntry(relPath, TarConstants.LF_SYMLINK).apply { linkName = target }
            tar.putArchiveEntry(entry)
            tar.closeArchiveEntry()
            return 1
        }
        if (file.isDirectory) {
            val dirPath = if (relPath.endsWith('/')) relPath else "$relPath/"
            val entry = TarArchiveEntry(file, dirPath).apply {
                val m = readPosixMode(file)
                if (m != 0) mode = m
            }
            tar.putArchiveEntry(entry)
            tar.closeArchiveEntry()
            var n = 0
            for (child in file.listFiles().orEmpty().sortedBy { it.name }) {
                n += writeTarNode(tar, child, dirPath + child.name, buf, shouldExclude)
            }
            return n
        }
        if (file.isFile) {
            val entry = TarArchiveEntry(file, relPath).apply {
                val m = readPosixMode(file)
                if (m != 0) mode = m
            }
            tar.putArchiveEntry(entry)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    tar.write(buf, 0, read)
                }
            }
            tar.closeArchiveEntry()
            return 1
        }
        return 0
    }

    internal fun unpackDirectory(
        archiveFile: File,
        destDir: File,
        compressedZstd: Boolean,
        minFileMode: Int = 0x180,
        minDirMode: Int = 0x1C0,
    ): Int {
        if (!archiveFile.isFile) return 0
        destDir.mkdirs()
        val destCanonical = destDir.canonicalFile
        val destPrefix = destCanonical.path + File.separator
        val dirModes = ArrayList<Pair<File, Int>>()
        var count = 0
        val buf = ByteArray(IO_BUF)

        val rawIn = BufferedInputStream(FileInputStream(archiveFile), IO_BUF)
        val stream = if (compressedZstd) ZstdCompressorInputStream(rawIn) else rawIn
        TarArchiveInputStream(stream).use { tar ->
            while (true) {
                val entry = tar.nextEntry as? TarArchiveEntry ?: break
                if (!tar.canReadEntryData(entry)) continue
                val cleanName = entry.name.trimEnd('/')
                if (cleanName.isEmpty()) continue
                if (!Backup.safeName(cleanName)) throw IOException("Unsafe archive entry: ${entry.name}")
                val target = File(destCanonical, cleanName)
                val targetCanonical = target.canonicalFile
                if (targetCanonical.path != destCanonical.path && !targetCanonical.path.startsWith(destPrefix)) {
                    throw IOException("Entry escapes destination: ${entry.name}")
                }
                if (entry.isDirectory) {
                    if (Files.isSymbolicLink(target.toPath())) target.delete()
                    target.mkdirs()
                    val dirMode = ((entry.mode and 0x1FF).takeIf { it != 0 } ?: 0x1ED) or minDirMode
                    applyPosixMode(target, dirMode)
                    dirModes.add(target to dirMode)
                } else if (entry.isSymbolicLink) {
                    target.parentFile?.mkdirs()
                    deleteNode(target)
                    createSymlink(entry.linkName, target)
                    count++
                } else {
                    target.parentFile?.mkdirs()
                    deleteNode(target)
                    FileOutputStream(target).use { out ->
                        while (true) {
                            val read = tar.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                        }
                    }
                    val mode = (entry.mode and 0x1FF).takeIf { it != 0 } ?: 0x1ED
                    applyPosixMode(target, mode or minFileMode)
                    count++
                }
            }
        }
        for ((dir, mode) in dirModes.asReversed()) {
            applyPosixMode(dir, mode or minDirMode)
        }
        return count
    }

    private fun deleteNode(file: File) {
        val path = file.toPath()
        if (Files.isSymbolicLink(path) || file.isFile) {
            file.delete()
        } else if (file.isDirectory) {
            SafeFiles.delete(file)
        }
    }

    private fun createSymlink(target: String, linkFile: File) {
        try {
            val linkPath = linkFile.toPath()
            Files.createSymbolicLink(linkPath, linkPath.fileSystem.getPath(target))
        } catch (_: Throwable) {
            Os.symlink(target, linkFile.path)
        }
    }

    private fun readPosixMode(file: File): Int = runCatching {
        val path = file.toPath()
        val perms = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
        var mode = 0
        if (PosixFilePermission.OWNER_READ in perms) mode = mode or 0x100
        if (PosixFilePermission.OWNER_WRITE in perms) mode = mode or 0x080
        if (PosixFilePermission.OWNER_EXECUTE in perms) mode = mode or 0x040
        if (PosixFilePermission.GROUP_READ in perms) mode = mode or 0x020
        if (PosixFilePermission.GROUP_WRITE in perms) mode = mode or 0x010
        if (PosixFilePermission.GROUP_EXECUTE in perms) mode = mode or 0x008
        if (PosixFilePermission.OTHERS_READ in perms) mode = mode or 0x004
        if (PosixFilePermission.OTHERS_WRITE in perms) mode = mode or 0x002
        if (PosixFilePermission.OTHERS_EXECUTE in perms) mode = mode or 0x001
        mode
    }.getOrElse {
        runCatching { Os.lstat(file.path).st_mode and 0x1FF }.getOrDefault(0)
    }

    private fun applyPosixMode(file: File, mode: Int) {
        val clean = mode and 0x1FF
        val applied = runCatching {
            val perms = HashSet<PosixFilePermission>()
            if (clean and 0x100 != 0) perms.add(PosixFilePermission.OWNER_READ)
            if (clean and 0x080 != 0) perms.add(PosixFilePermission.OWNER_WRITE)
            if (clean and 0x040 != 0) perms.add(PosixFilePermission.OWNER_EXECUTE)
            if (clean and 0x020 != 0) perms.add(PosixFilePermission.GROUP_READ)
            if (clean and 0x010 != 0) perms.add(PosixFilePermission.GROUP_WRITE)
            if (clean and 0x008 != 0) perms.add(PosixFilePermission.GROUP_EXECUTE)
            if (clean and 0x004 != 0) perms.add(PosixFilePermission.OTHERS_READ)
            if (clean and 0x002 != 0) perms.add(PosixFilePermission.OTHERS_WRITE)
            if (clean and 0x001 != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE)
            Files.setPosixFilePermissions(file.toPath(), perms)
        }.isSuccess
        if (!applied) {
            runCatching { Os.chmod(file.path, clean) }
        }
    }

    internal fun shouldExcludeImageFsEntry(relPath: String, isSymlink: Boolean): Boolean {
        val norm = relPath.trimEnd('/')
        if (norm.startsWith("tmp/") || norm.startsWith("usr/tmp/") || norm.startsWith("dev/")) return true
        if (!isSymlink && norm in APK_MANAGED_IMAGEFS_LIBS) return true
        return false
    }

    internal fun shouldExcludeStoreEntry(relPath: String, isDirectory: Boolean, isSymlink: Boolean): Boolean {
        if (isSymlink) return false
        val norm = relPath.trimEnd('/')
        if (norm == "steam/cloud" || norm == "gog/cloud" || norm == "epic/cloud") return true
        if (norm == "gog/games" || norm == "epic/games") return true
        if (norm.startsWith("steam/client/steamapps/common/") && isDirectory) return true
        if (norm == "steam/client/logs" || norm == "steam/client/dumps") return true
        return false
    }

    internal fun shouldExcludeSaveEntry(relPath: String, file: File, isSymlink: Boolean): Boolean {
        if (isSymlink) return false
        if (file.isDirectory && file.name in SAVE_CACHE_DIRS) return true
        val lower = relPath.lowercase()
        if (lower.endsWith(".desktop") || lower.endsWith(".lnk")) return true
        return false
    }

    internal fun resolveEffectiveWine(saved: JSONObject): String =
        saved.optString("wineVersion").ifBlank { WineInfo.MAIN_WINE_VERSION.identifier() }

    internal fun clearExtractionStamps(container: Container) {
        for (key in EXTRACTION_STAMPS) {
            container.putExtra(key, null)
        }
    }

    internal fun clearExtractionStamps(extraData: JSONObject?) {
        if (extraData == null) return
        for (key in EXTRACTION_STAMPS) {
            extraData.remove(key)
        }
    }

    internal fun prepareRestoredContainerJson(
        saved: JSONObject,
        targetId: Int,
        targetName: String,
        installedWine: Set<String>,
    ): Pair<JSONObject, String>? {
        val effectiveWine = resolveEffectiveWine(saved)
        if (effectiveWine !in installedWine) return null
        val copy = JSONObject(saved.toString())
        copy.put("id", targetId)
        if (copy.optString("name").isBlank()) copy.put("name", targetName)
        copy.put("wineVersion", effectiveWine)
        clearExtractionStamps(copy.optJSONObject("extraData"))
        return copy to effectiveWine
    }

    // ---- Export & Import ----

    fun exportAll(
        context: Context,
        categories: Set<Category> = Category.entries.toSet(),
        onProgress: (percent: Int, status: String) -> Unit = { _, _ -> },
    ): ExportResult {
        require(categories.isNotEmpty()) { "Select at least one category to back up" }
        val app = context.applicationContext
        val target = folder(app)
        if (!target.isDirectory && !target.mkdirs()) {
            throw IOException("Cannot write to ${target.path}. Check file access permission.")
        }

        val appVersion = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty()
        val meta = JSONObject().apply {
            put("format", FORMAT)
            put("created", System.currentTimeMillis())
            put("app", appVersion)
            put("baseLevel", ImageFsInstaller.LATEST_VERSION.toInt())
            put("categories", JSONArray(categories.map { it.key }))
        }

        // 1. Settings, library, containers & controls
        if (Category.SETTINGS in categories) {
            onProgress(8, "Backing up settings, library & controls…")
            val backupPart = File(target, "$BACKUP_FILE.part")
            val backupDest = File(target, BACKUP_FILE)
            try {
                backupPart.outputStream().use { Backup.write(it, Backup.snapshot(app)) }
                if (backupDest.exists()) backupDest.delete()
                if (!backupPart.renameTo(backupDest)) throw IOException("Could not save $BACKUP_FILE")
            } catch (t: Throwable) {
                backupPart.delete()
                throw t
            }

            val extrasStage = File(app.cacheDir, "setup_extras_stage").apply {
                SafeFiles.delete(this)
                mkdirs()
            }
            try {
                val collectionsFile = File(app.filesDir, "collections.json")
                if (collectionsFile.isFile) collectionsFile.copyTo(File(extrasStage, "collections.json"), overwrite = true)
                val wallpaper = WineThemeManager.getUserWallpaperFile(app)
                if (wallpaper.isFile) wallpaper.copyTo(File(extrasStage, "user-wallpaper.png"), overwrite = true)
                val sfDir = MidiManager.getSoundFontDir(app)
                if (sfDir.isDirectory && sfDir.listFiles()?.isNotEmpty() == true) {
                    sfDir.copyRecursively(File(extrasStage, "soundfonts"), overwrite = true)
                }
                if (extrasStage.listFiles()?.isNotEmpty() == true) {
                    packDirectory(extrasStage, File(target, EXTRAS_ARCHIVE), compressZstd = false)
                } else {
                    File(target, EXTRAS_ARCHIVE).delete()
                }
            } finally {
                SafeFiles.delete(extrasStage)
            }

            val prefsObj = JSONObject()
            for (name in SETTINGS_PREF_FILES) {
                val p = if (name == "default") PreferenceManager.getDefaultSharedPreferences(app)
                else app.getSharedPreferences(name, Context.MODE_PRIVATE)
                val j = Backup.prefsToJson(p.all)
                if (j.length() > 0) prefsObj.put(name, j)
            }
            meta.put("prefs", prefsObj)
            val containersArr = JSONArray()
            for (c in ContainerManager(app).containers) {
                runCatching {
                    val cfg = JSONObject(c.configFile.readText())
                    if (cfg.optString("wineVersion").isBlank()) {
                        cfg.put("wineVersion", c.wineVersion.ifBlank { WineInfo.MAIN_WINE_VERSION.identifier() })
                    }
                    clearExtractionStamps(cfg.optJSONObject("extraData"))
                    containersArr.put(cfg)
                }
            }
            meta.put("containersFull", containersArr)
        } else {
            File(target, BACKUP_FILE).delete()
            File(target, EXTRAS_ARCHIVE).delete()
        }

        // 2. System files, Proton/Wine, drivers & cached packs
        var contentsCount = 0
        var packFiles = 0
        if (Category.SYSTEM in categories) {
            onProgress(25, "Archiving system files…")
            val imageFs = ImageFs.find(app)
            if (imageFs.isValid) {
                packDirectory(
                    imageFs.rootDir,
                    File(target, IMAGEFS_ARCHIVE),
                    compressZstd = true,
                    excludeTopLevel = setOf("home"),
                    shouldExclude = { rel, _, sym -> shouldExcludeImageFsEntry(rel, sym) },
                )
            }

            onProgress(52, "Archiving Proton, Wine & drivers…")
            val contentsDir = ContentsManager.getContentDir(app)
            contentsCount = contentsDir.listFiles()?.count { it.isDirectory || it.isFile } ?: 0
            if (contentsDir.isDirectory) {
                packDirectory(contentsDir, File(target, CONTENTS_ARCHIVE), compressZstd = true)
            }

            onProgress(68, "Archiving cached packages & manifest…")
            val packsDir = Packs.folder(app)
            packFiles = if (packsDir.isDirectory) {
                packDirectory(packsDir, File(target, PACKS_ARCHIVE), compressZstd = false)
            } else 0

            val manifestDir = File(app.filesDir, "manifest")
            if (manifestDir.isDirectory) {
                packDirectory(manifestDir, File(target, MANIFEST_ARCHIVE), compressZstd = false)
            }
        } else {
            File(target, IMAGEFS_ARCHIVE).delete()
            File(target, CONTENTS_ARCHIVE).delete()
            File(target, PACKS_ARCHIVE).delete()
            File(target, MANIFEST_ARCHIVE).delete()
        }

        // 3. Store logins (Steam, GOG, Epic) & store library caches/manifests
        if (Category.ACCOUNTS in categories) {
            onProgress(78, "Backing up Steam, GOG & Epic accounts…")
            val accountsJson = JSONObject()
            SteamAccount(app).read()?.let { saved ->
                accountsJson.put("steam", JSONObject().put("name", saved.name).put("token", saved.token))
            }
            GogAccount(app).read()?.let { tokens ->
                accountsJson.put("gog", JSONObject().put("tokens", tokens.toJson()))
            }
            EpicAccount(app).read()?.let { tokens ->
                accountsJson.put("epic", JSONObject().put("tokens", tokens.toJson()))
            }
            val accountsPart = File(target, "$ACCOUNTS_FILE.part")
            val accountsDest = File(target, ACCOUNTS_FILE)
            accountsPart.writeText(accountsJson.toString())
            if (accountsDest.exists()) accountsDest.delete()
            if (!accountsPart.renameTo(accountsDest)) throw IOException("Could not save $ACCOUNTS_FILE")

            val storePrefsObj = JSONObject()
            for (name in STORE_PREF_FILES) {
                val j = Backup.prefsToJson(app.getSharedPreferences(name, Context.MODE_PRIVATE).all)
                if (j.length() > 0) storePrefsObj.put(name, j)
            }
            meta.put("storePrefs", storePrefsObj)

            val storeStage = File(app.cacheDir, "setup_stores_stage").apply {
                SafeFiles.delete(this)
                mkdirs()
            }
            try {
                for (dirName in listOf("steam", "gog", "epic")) {
                    val src = File(app.filesDir, dirName)
                    if (!src.isDirectory) continue
                    val dst = File(storeStage, dirName)
                    copyFiltered(src, dst, dirName) { rel, file, sym ->
                        shouldExcludeStoreEntry(rel, file.isDirectory, sym)
                    }
                }
                if (storeStage.listFiles()?.isNotEmpty() == true) {
                    packDirectory(storeStage, File(target, STORES_ARCHIVE), compressZstd = false)
                } else {
                    File(target, STORES_ARCHIVE).delete()
                }
            } finally {
                SafeFiles.delete(storeStage)
            }
        } else {
            File(target, ACCOUNTS_FILE).delete()
            File(target, STORES_ARCHIVE).delete()
        }

        // 4. Game saves, cloud sync metadata & container user saves
        if (Category.SAVES in categories) {
            onProgress(88, "Archiving game saves & cloud state…")
            val savesStage = File(app.cacheDir, "setup_saves_stage").apply {
                SafeFiles.delete(this)
                mkdirs()
            }
            try {
                val savesDir = File(app.filesDir, "saves")
                if (savesDir.isDirectory) {
                    copyFiltered(savesDir, File(savesStage, "files"), "saves") { rel, file, sym ->
                        shouldExcludeSaveEntry(rel, file, sym)
                    }
                }
                for (storeName in listOf("steam", "gog", "epic")) {
                    val cloudDir = File(app.filesDir, "$storeName/cloud")
                    if (cloudDir.isDirectory) {
                        copyFiltered(cloudDir, File(savesStage, "cloud/$storeName"), storeName) { rel, file, sym ->
                            shouldExcludeSaveEntry(rel, file, sym)
                        }
                    }
                }
                val saveContainerNames = JSONObject()
                for (c in ContainerManager(app).containers) {
                    val usersDir = File(c.rootDir, ".wine/drive_c/users")
                    if (usersDir.isDirectory) {
                        saveContainerNames.put(c.id.toString(), c.name)
                        copyFiltered(usersDir, File(savesStage, "containers/${c.id}/users"), "users") { rel, file, sym ->
                            shouldExcludeSaveEntry(rel, file, sym)
                        }
                    }
                }
                meta.put("saveContainers", saveContainerNames)
                if (savesStage.listFiles()?.isNotEmpty() == true) {
                    packDirectory(savesStage, File(target, SAVES_ARCHIVE), compressZstd = true) { rel, file, sym ->
                        shouldExcludeSaveEntry(rel, file, sym)
                    }
                } else {
                    File(target, SAVES_ARCHIVE).delete()
                }
            } finally {
                SafeFiles.delete(savesStage)
            }
        } else {
            File(target, SAVES_ARCHIVE).delete()
        }

        onProgress(96, "Finalizing backup index…")
        val metaPart = File(target, "$META_FILE.part")
        val metaDest = File(target, META_FILE)
        metaPart.writeText(meta.toString())
        if (metaDest.exists()) metaDest.delete()
        if (!metaPart.renameTo(metaDest)) throw IOException("Could not save $META_FILE")

        onProgress(100, "Backup complete")
        return ExportResult(categories, contentsCount, packFiles, target.absolutePath)
    }

    suspend fun importAll(
        context: Context,
        games: GameLibrary,
        categories: Set<Category>? = null,
        onProgress: (percent: Int, status: String) -> Unit = { _, _ -> },
    ): ImportResult {
        val app = context.applicationContext
        val source = folder(app)
        val summary = inspect(app) ?: throw IOException("No backup found in ${source.path}")
        val wanted = (categories ?: summary.available).intersect(summary.available).ifEmpty {
            throw IOException("None of the selected categories are present in this backup")
        }

        val meta = File(source, META_FILE).takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        var restoredPacks = 0
        var systemRestored = false

        // 1. System files & packages
        if (Category.SYSTEM in wanted) {
            onProgress(12, "Restoring cached packages & manifest…")
            val manifestArchive = File(source, MANIFEST_ARCHIVE)
            if (manifestArchive.isFile) {
                val manifestDir = File(app.filesDir, "manifest")
                val stage = File(app.filesDir, "manifest-import").apply { SafeFiles.delete(this); mkdirs() }
                try {
                    unpackDirectory(manifestArchive, stage, compressedZstd = false)
                    SafeFiles.delete(manifestDir)
                    if (!stage.renameTo(manifestDir)) {
                        stage.copyRecursively(manifestDir, overwrite = true)
                        SafeFiles.delete(stage)
                    }
                } catch (t: Throwable) {
                    SafeFiles.delete(stage)
                    throw t
                }
            }

            val packsArchive = File(source, PACKS_ARCHIVE)
            if (packsArchive.isFile) {
                val packsDir = Packs.folder(app)
                val stage = File(app.filesDir, "packs-import").apply { SafeFiles.delete(this); mkdirs() }
                try {
                    restoredPacks = unpackDirectory(packsArchive, stage, compressedZstd = false)
                    SafeFiles.delete(packsDir)
                    if (!stage.renameTo(packsDir)) {
                        stage.copyRecursively(packsDir, overwrite = true)
                        SafeFiles.delete(stage)
                    }
                } catch (t: Throwable) {
                    SafeFiles.delete(stage)
                    throw t
                }
            }

            onProgress(32, "Restoring Proton, Wine & drivers…")
            val contentsArchive = File(source, CONTENTS_ARCHIVE)
            val contentsDir = ContentsManager.getContentDir(app)
            if (contentsArchive.isFile) {
                val stage = File(app.filesDir, "contents-import").apply { SafeFiles.delete(this); mkdirs() }
                try {
                    unpackDirectory(contentsArchive, stage, compressedZstd = true, minFileMode = 0x1F9, minDirMode = 0x1F9)
                    SafeFiles.delete(contentsDir)
                    if (!stage.renameTo(contentsDir)) throw IOException("Could not place restored contents directory")
                    ContentsManager(app).syncContents()
                } catch (t: Throwable) {
                    SafeFiles.delete(stage)
                    throw t
                }
            }

            onProgress(54, "Restoring system files…")
            val imageFsArchive = File(source, IMAGEFS_ARCHIVE)
            val imageFs = ImageFs.find(app)
            if (imageFsArchive.isFile) {
                val stage = File(app.filesDir, "imagefs-import").apply { SafeFiles.delete(this); mkdirs() }
                try {
                    unpackDirectory(imageFsArchive, stage, compressedZstd = true, minFileMode = 0x1F9, minDirMode = 0x1F9)
                    val root = imageFs.rootDir
                    val keptHome = File(app.filesDir, "imagefs-home-keep")
                    SafeFiles.delete(keptHome)
                    val existingHome = File(root, "home")
                    if (existingHome.isDirectory) {
                        existingHome.renameTo(keptHome)
                    }
                    SafeFiles.delete(root)
                    if (!stage.renameTo(root)) {
                        if (keptHome.isDirectory && !existingHome.exists()) keptHome.renameTo(File(root, "home"))
                        throw IOException("Could not place restored system files")
                    }
                    val newHome = File(root, "home")
                    if (keptHome.isDirectory) {
                        SafeFiles.delete(newHome)
                        keptHome.renameTo(newHome)
                    } else {
                        newHome.mkdirs()
                    }
                    for (sub in listOf("tmp", "usr/tmp", "dev")) {
                        val d = File(root, sub)
                        SafeFiles.delete(d)
                        d.mkdirs()
                        applyPosixMode(d, 0x1F9)
                    }
                    for (libRel in APK_MANAGED_IMAGEFS_LIBS) {
                        deleteNode(File(root, libRel))
                    }
                    systemRestored = imageFs.isValid
                } catch (t: Throwable) {
                    SafeFiles.delete(stage)
                    throw t
                }
            }
        }
        val contentsCount = ContentsManager.getContentDir(app).listFiles()?.count { it.isDirectory || it.isFile } ?: 0

        // 2. Store logins & store libraries (before settings restore finishes so store prefs & tokens match cleanly)
        var accountsRestored = 0
        if (Category.ACCOUNTS in wanted) {
            onProgress(68, "Restoring Steam, GOG & Epic logins…")
            val accountsJson = File(source, ACCOUNTS_FILE).takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
            if (accountsJson != null) {
                accountsJson.optJSONObject("steam")?.let { s ->
                    val name = s.optString("name")
                    val token = s.optString("token")
                    if (name.isNotEmpty() && token.isNotEmpty()) {
                        SteamAccount(app).save(name, token)
                        accountsRestored++
                    }
                }
                accountsJson.optJSONObject("gog")?.optString("tokens")?.takeIf { it.isNotEmpty() }?.let { raw ->
                    GogAuth.Tokens.fromJson(raw)?.let {
                        GogAccount(app).save(it)
                        accountsRestored++
                    }
                }
                accountsJson.optJSONObject("epic")?.optString("tokens")?.takeIf { it.isNotEmpty() }?.let { raw ->
                    EpicAuth.Tokens.fromJson(raw)?.let {
                        EpicAccount(app).save(it)
                        accountsRestored++
                    }
                }
            }

            val storesArchive = File(source, STORES_ARCHIVE)
            if (storesArchive.isFile) {
                val stage = File(app.cacheDir, "setup_stores_unpack").apply { SafeFiles.delete(this); mkdirs() }
                try {
                    unpackDirectory(storesArchive, stage, compressedZstd = false)
                    for (dirName in listOf("steam", "gog", "epic")) {
                        val srcDir = File(stage, dirName)
                        if (srcDir.isDirectory) mergeTree(srcDir, File(app.filesDir, dirName))
                    }
                } finally {
                    SafeFiles.delete(stage)
                }
            }

            val storePrefs = meta?.optJSONObject("storePrefs")
            if (storePrefs != null) {
                restorePrefsObject(app, storePrefs, STORE_PREF_FILES)
            }
        }

        // 3. Settings, containers, library, profiles & extras
        var restoredSettings = false
        if (Category.SETTINGS in wanted) {
            onProgress(78, "Restoring settings, containers & profiles…")
            val extrasArchive = File(source, EXTRAS_ARCHIVE)
            if (extrasArchive.isFile) {
                val stage = File(app.cacheDir, "setup_extras_unpack").apply { SafeFiles.delete(this); mkdirs() }
                try {
                    unpackDirectory(extrasArchive, stage, compressedZstd = false)
                    File(stage, "collections.json").takeIf { it.isFile }?.copyTo(File(app.filesDir, "collections.json"), overwrite = true)
                    File(stage, "user-wallpaper.png").takeIf { it.isFile }?.let { wp ->
                        WineThemeManager.getUserWallpaperFile(app).apply { parentFile?.mkdirs() }.also { wp.copyTo(it, overwrite = true) }
                    }
                    val sfSrc = File(stage, "soundfonts")
                    if (sfSrc.isDirectory) {
                        mergeTree(sfSrc, MidiManager.getSoundFontDir(app))
                    }
                } finally {
                    SafeFiles.delete(stage)
                }
            }

            val srcZip = File(source, BACKUP_FILE)
            val savedStorePrefs = if (Category.ACCOUNTS !in wanted) snapshotPrefs(app, STORE_PREF_FILES) else null
            if (srcZip.isFile) {
                Backup.restore(app, srcZip, games)
                restoredSettings = true
                if (Category.ACCOUNTS in wanted) {
                    restoreSteamShortcuts(app, srcZip)
                }
            }

            meta?.optJSONObject("prefs")?.let { prefsObj ->
                restorePrefsObject(app, prefsObj, SETTINGS_PREF_FILES)
                restoredSettings = true
            } ?: run {
                if (srcZip.isFile) PreferenceManager.getDefaultSharedPreferences(app).edit().commit()
            }

            if (savedStorePrefs != null) {
                restorePrefsSnapshot(app, savedStorePrefs)
            }

            val fullContainers = meta?.optJSONArray("containersFull")
            val manager = ContainerManager(app)
            if (fullContainers != null) {
                val installedWine = games.wineVersions().toSet()
                val contents = ContentsManager(app).apply { syncContents() }
                val handled = HashSet<Int>()
                for (i in 0 until fullContainers.length()) {
                    val saved = fullContainers.optJSONObject(i) ?: continue
                    val name = saved.optString("name")
                    val isDefault = saved.optJSONObject("extraData")?.optString("orionDefault") == "1"
                    val savedId = saved.optInt("id", -1)
                    val target = manager.containers.firstOrNull { name.isNotEmpty() && it.name == name && it.id !in handled }
                        ?: (if (isDefault) manager.containers.firstOrNull { it.getExtra("orionDefault") == "1" && it.id !in handled } else null)
                        ?: manager.containers.firstOrNull { it.id == savedId && it.id !in handled }
                        ?: continue
                    handled += target.id
                    runCatching {
                        val prepared = prepareRestoredContainerJson(saved, target.id, target.name, installedWine)
                        if (prepared != null) {
                            val (cleanJson, effectiveWine) = prepared
                            val prevWine = target.wineVersion.ifBlank { WineInfo.MAIN_WINE_VERSION.identifier() }
                            val wineChanged = !prevWine.equals(effectiveWine, ignoreCase = true)
                            if (!wineChanged || layContainerWine(manager, contents, target, effectiveWine)) {
                                target.loadData(cleanJson)
                            }
                        }
                        clearExtractionStamps(target)
                        target.saveData()
                    }
                }
            }
            for (c in manager.containers) {
                clearExtractionStamps(c)
                c.saveData()
            }

            // Force synchronous flush on all restored store prefs too if accounts were also chosen
            if (Category.ACCOUNTS in wanted) {
                meta?.optJSONObject("storePrefs")?.let { restorePrefsObject(app, it, STORE_PREF_FILES) }
            }
        } else if (Category.SYSTEM in wanted) {
            for (c in ContainerManager(app).containers) {
                clearExtractionStamps(c)
                c.saveData()
            }
        }

        // 4. Game saves, cloud sync metadata & container user saves
        var savesRestored = 0
        if (Category.SAVES in wanted) {
            onProgress(90, "Restoring game saves & cloud state…")
            val savesArchive = File(source, SAVES_ARCHIVE)
            if (savesArchive.isFile) {
                val stage = File(app.cacheDir, "setup_saves_unpack").apply { SafeFiles.delete(this); mkdirs() }
                try {
                    unpackDirectory(savesArchive, stage, compressedZstd = true)
                    val filesSrc = File(stage, "files")
                    if (filesSrc.isDirectory) {
                        mergeTree(filesSrc, File(app.filesDir, "saves"))
                        savesRestored++
                    }
                    for (storeName in listOf("steam", "gog", "epic")) {
                        val cloudSrc = File(stage, "cloud/$storeName")
                        if (cloudSrc.isDirectory) {
                            mergeTree(cloudSrc, File(app.filesDir, "$storeName/cloud"))
                            savesRestored++
                        }
                    }
                    val containersSrc = File(stage, "containers")
                    if (containersSrc.isDirectory) {
                        val saveNames = meta?.optJSONObject("saveContainers")
                        val manager = ContainerManager(app)
                        for (cDir in containersSrc.listFiles().orEmpty()) {
                            if (!cDir.isDirectory) continue
                            val usersSrc = File(cDir, "users")
                            if (!usersSrc.isDirectory) continue
                            val savedId = cDir.name.toIntOrNull()
                            val savedName = saveNames?.optString(cDir.name).orEmpty()
                            val target: Container = manager.containers.firstOrNull { savedName.isNotEmpty() && it.name == savedName }
                                ?: savedId?.let { id -> manager.getContainerById(id) }
                                ?: manager.containers.firstOrNull { it.getExtra("orionDefault") == "1" }
                                ?: manager.containers.singleOrNull()
                                ?: continue
                            val usersDst = File(target.rootDir, ".wine/drive_c/users").apply { mkdirs() }
                            mergeTree(usersSrc, usersDst)
                            savesRestored++
                        }
                    }
                } finally {
                    SafeFiles.delete(stage)
                }
            }
        }

        if (Category.SYSTEM in wanted) {
            app.getSharedPreferences("orion_setup", Context.MODE_PRIVATE).edit().putBoolean("agreed", true).commit()
        }

        onProgress(100, "Restore complete")
        return ImportResult(wanted, contentsCount, restoredPacks, restoredSettings, systemRestored, accountsRestored, savesRestored)
    }

    private fun layContainerWine(manager: ContainerManager, contents: ContentsManager, c: Container, wine: String): Boolean {
        val player = listOf(".wine/drive_c/users", ".wine/user.reg", ".wine/userdef.reg", ".wine/system.reg", ".wine/dosdevices")
        val root = c.rootDir.absolutePath + File.separator
        return runCatching {
            manager.extractContainerPatternFile(c, wine, contents, c.rootDir, true) { file, _ ->
                val inside = file.absolutePath.removePrefix(root).replace(File.separatorChar, '/')
                if (player.any { inside == it || inside.startsWith("$it/") }) null else file
            }
        }.getOrDefault(false)
    }

    /** Restores custom Steam shortcut cards & artwork skipped by Backup.restore when accounts are also restored. */
    private fun restoreSteamShortcuts(app: Context, backupZip: File) {
        val entries = runCatching { backupZip.inputStream().use { Backup.read(it) } }.getOrNull() ?: return
        val meta = runCatching { JSONObject(String(entries.getValue("manifest.json"))) }.getOrNull() ?: return
        if (meta.optInt("format", 0) > Backup.FORMAT) return

        val installedIds = runCatching { SteamLibrary(app).installed().keys }.getOrDefault(emptySet())
        val manager = ContainerManager(app)
        val mapped = HashMap<Int, Container>()
        for (id in entries.keys.mapNotNull { Regex("""containers/(\d+)/config\.json""").matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }) {
            val saved = runCatching { JSONObject(String(entries.getValue("containers/$id/config.json"))) }.getOrNull() ?: continue
            val name = saved.optString("name").ifBlank { "Container-$id" }
            val existing = manager.containers.firstOrNull { it.name == name } ?: manager.containers.minByOrNull { it.id } ?: continue
            mapped[id] = existing
        }

        val libraryRoot = File(app.filesDir, "library")
        for ((name, bytes) in entries) {
            val m = Regex("""containers/(\d+)/desktop/(.+\.desktop)""").matchEntire(name) ?: continue
            val container = mapped[m.groupValues[1].toInt()] ?: continue
            val text = String(bytes)
            val steamId = text.lineSequence().firstOrNull { it.startsWith("${SteamPlay.EXTRA_APP}=") }
                ?.substringAfter('=')?.trim()?.toIntOrNull() ?: continue
            if (steamId !in installedIds) continue
            val uuid = text.lineSequence().firstOrNull { it.startsWith("uuid=") }?.removePrefix("uuid=")?.trim().orEmpty()
            if (uuid.isEmpty() || !uuid.all { it.isLetterOrDigit() || it == '-' }) continue
            val desktop = container.desktopDir.apply { mkdirs() }
            val target = File(desktop, m.groupValues[2])
            if (!target.exists()) target.writeBytes(bytes)
            val gameDir = File(libraryRoot, uuid).apply { mkdirs() }
            for ((entry, data) in entries) {
                if (entry.startsWith("library/$uuid/")) {
                    val out = gameDir.resolve(entry.removePrefix("library/$uuid/"))
                    if (!out.exists()) out.writeBytes(data)
                }
            }
        }
    }

    private fun restorePrefsObject(app: Context, prefsObj: JSONObject, allowed: List<String>) {
        for (name in allowed) {
            val json = prefsObj.optJSONObject(name) ?: continue
            val prefs = if (name == "default") PreferenceManager.getDefaultSharedPreferences(app)
            else app.getSharedPreferences(name, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            for ((key, v) in Backup.prefsFromJson(json)) {
                if (name == "default" && key in TRANSIENT_DEFAULT_PREFS) continue
                when (v.type) {
                    'b' -> editor.putBoolean(key, v.value as Boolean)
                    'i' -> editor.putInt(key, v.value as Int)
                    'l' -> editor.putLong(key, v.value as Long)
                    'f' -> editor.putFloat(key, v.value as Float)
                    's' -> editor.putString(key, v.value as String)
                }
            }
            if (name == "default") {
                for (transientKey in TRANSIENT_DEFAULT_PREFS) editor.remove(transientKey)
            }
            editor.commit()
        }
    }

    private fun snapshotPrefs(app: Context, names: List<String>): Map<String, Map<String, Any?>> =
        names.associateWith { name -> HashMap(app.getSharedPreferences(name, Context.MODE_PRIVATE).all) }

    private fun restorePrefsSnapshot(app: Context, snapshot: Map<String, Map<String, Any?>>) {
        for ((name, values) in snapshot) {
            val editor = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            for ((k, v) in values) {
                when (v) {
                    is Boolean -> editor.putBoolean(k, v)
                    is Int -> editor.putInt(k, v)
                    is Long -> editor.putLong(k, v)
                    is Float -> editor.putFloat(k, v)
                    is String -> editor.putString(k, v)
                }
            }
            editor.commit()
        }
    }

    private fun copyFiltered(
        src: File,
        dst: File,
        relBase: String,
        shouldExclude: (relPath: String, file: File, isSymlink: Boolean) -> Boolean,
    ) {
        val isSym = Files.isSymbolicLink(src.toPath())
        if (shouldExclude(relBase, src, isSym)) return
        if (isSym) {
            dst.parentFile?.mkdirs()
            deleteNode(dst)
            createSymlink(Files.readSymbolicLink(src.toPath()).toString(), dst)
            return
        }
        if (src.isDirectory) {
            dst.mkdirs()
            for (child in src.listFiles().orEmpty()) {
                copyFiltered(child, File(dst, child.name), "$relBase/${child.name}", shouldExclude)
            }
        } else if (src.isFile) {
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
        }
    }

    private fun mergeTree(src: File, dst: File) {
        val path = src.toPath()
        if (Files.isSymbolicLink(path)) {
            dst.parentFile?.mkdirs()
            deleteNode(dst)
            createSymlink(Files.readSymbolicLink(path).toString(), dst)
            return
        }
        if (src.isDirectory) {
            dst.mkdirs()
            for (child in src.listFiles().orEmpty()) {
                mergeTree(child, File(dst, child.name))
            }
        } else if (src.isFile) {
            dst.parentFile?.mkdirs()
            deleteNode(dst)
            src.copyTo(dst, overwrite = true)
            applyPosixMode(dst, readPosixMode(src).takeIf { it != 0 } ?: 0x1A4)
        }
    }
}
