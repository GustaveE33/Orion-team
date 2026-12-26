package com.orion.emu.library

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermission
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SetupBundleTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun packAndUnpackTarPreservesSymlinksPermissionsAndExcludesHome() {
        val src = tmp.newFolder("src_imagefs")
        val bin = File(src, "usr/bin").apply { mkdirs() }
        val lib = File(src, "usr/lib").apply { mkdirs() }
        val home = File(src, "home/xuser-1").apply { mkdirs() }
        File(home, "big_game.bin").writeText("skip me")

        val execFile = File(bin, "wine64").apply {
            writeText("#!/bin/sh\necho ok\n")
            setExecutable(true, false)
        }
        Files.setPosixFilePermissions(
            execFile.toPath(),
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.GROUP_EXECUTE,
                PosixFilePermission.OTHERS_READ,
                PosixFilePermission.OTHERS_EXECUTE,
            ),
        )

        val realLib = File(lib, "libtest.so.1.0").apply { writeText("so") }
        val symLib = File(lib, "libtest.so.1").toPath()
        Files.createSymbolicLink(symLib, lib.toPath().relativize(realLib.toPath()))

        val archive = File(tmp.root, "imagefs.tar")
        val packed = SetupBundle.packDirectory(src, archive, compressZstd = false, excludeTopLevel = setOf("home"))
        assertTrue(packed >= 3)
        assertTrue(archive.isFile && archive.length() > 0)

        val dst = tmp.newFolder("dst_imagefs")
        SetupBundle.unpackDirectory(archive, dst, compressedZstd = false)

        assertFalse(File(dst, "home").exists())
        val outExec = File(dst, "usr/bin/wine64")
        assertTrue(outExec.isFile)
        assertTrue(outExec.canExecute())
        val outPerms = Files.getPosixFilePermissions(outExec.toPath(), LinkOption.NOFOLLOW_LINKS)
        assertTrue(PosixFilePermission.OWNER_EXECUTE in outPerms)

        val outSym = File(dst, "usr/lib/libtest.so.1").toPath()
        assertTrue(Files.isSymbolicLink(outSym))
        assertEquals("libtest.so.1.0", Files.readSymbolicLink(outSym).toString())
        assertEquals("so", outSym.toFile().readText())
    }

    @Test
    fun packAndUnpackPlainTarHandlesPacksAndRefusesTraversal() {
        val packs = tmp.newFolder("src_packs")
        File(packs, "index.json").writeText("""{"dxvk-2.4":3}""")
        File(packs, "dxwrapper").mkdirs()
        File(packs, "dxwrapper/dxvk-2.4.tzst").writeBytes(byteArrayOf(1, 2, 3, 4))

        val tarFile = File(tmp.root, "packs.tar")
        SetupBundle.packDirectory(packs, tarFile, compressZstd = false)

        val dst = tmp.newFolder("dst_packs")
        SetupBundle.unpackDirectory(tarFile, dst, compressedZstd = false)
        assertEquals("""{"dxvk-2.4":3}""", File(dst, "index.json").readText())
        assertEquals(4, File(dst, "dxwrapper/dxvk-2.4.tzst").readBytes().size)

        // Ensure traversal entries are rejected cleanly
        val evilTar = File(tmp.root, "evil.tar")
        TarArchiveOutputStream(evilTar.outputStream()).use { tos ->
            val e = TarArchiveEntry("../escape.txt").apply { size = 2 }
            tos.putArchiveEntry(e)
            tos.write(byteArrayOf(65, 66))
            tos.closeArchiveEntry()
            tos.finish()
        }
        try {
            SetupBundle.unpackDirectory(evilTar, tmp.newFolder("dst_evil"), compressedZstd = false)
            fail("Expected IOException for path traversal entry")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun storeAndSaveExclusionFiltersKeepLinksAndSkipGameDataAndCaches() {
        // Store filter excludes cloud/ (handled by SAVES) and installed game dirs, but keeps metadata & symlinks
        assertTrue(SetupBundle.shouldExcludeStoreEntry("steam/cloud", isDirectory = true, isSymlink = false))
        assertTrue(SetupBundle.shouldExcludeStoreEntry("gog/games", isDirectory = true, isSymlink = false))
        assertTrue(SetupBundle.shouldExcludeStoreEntry("epic/games", isDirectory = true, isSymlink = false))
        assertTrue(SetupBundle.shouldExcludeStoreEntry("steam/client/steamapps/common/MyGame", isDirectory = true, isSymlink = false))
        assertFalse(SetupBundle.shouldExcludeStoreEntry("steam/client/steamapps/common/MyGame", isDirectory = false, isSymlink = true))
        assertFalse(SetupBundle.shouldExcludeStoreEntry("steam/client/steamapps/appmanifest_123.acf", isDirectory = false, isSymlink = false))

        // Save filter skips browser/shader caches and shortcuts, but keeps actual save folders
        val tempDir = tmp.newFolder("Temp")
        val saveDir = tmp.newFolder("Saved Games")
        assertTrue(SetupBundle.shouldExcludeSaveEntry("users/xuser/AppData/Local/Temp", tempDir, isSymlink = false))
        assertTrue(SetupBundle.shouldExcludeSaveEntry("users/xuser/Desktop/MyGame.desktop", saveDir, isSymlink = false))
        assertTrue(SetupBundle.shouldExcludeSaveEntry("users/xuser/Desktop/MyGame.lnk", saveDir, isSymlink = false))
        assertFalse(SetupBundle.shouldExcludeSaveEntry("users/xuser/Saved Games", saveDir, isSymlink = false))

        // ImageFs filter skips runtime sockets/locks/dev and APK-managed helper .so files
        assertTrue(SetupBundle.shouldExcludeImageFsEntry("tmp/X11-unix/X0", isSymlink = false))
        assertTrue(SetupBundle.shouldExcludeImageFsEntry("usr/tmp/.wine-1000/lock", isSymlink = false))
        assertTrue(SetupBundle.shouldExcludeImageFsEntry("dev/input/event0", isSymlink = false))
        assertTrue(SetupBundle.shouldExcludeImageFsEntry("usr/lib/libfakeinput.so", isSymlink = false))
        assertFalse(SetupBundle.shouldExcludeImageFsEntry("tmp/", isSymlink = false))
        assertFalse(SetupBundle.shouldExcludeImageFsEntry("usr/bin/box64", isSymlink = false))
    }

    @Test
    fun prepareRestoredContainerJsonClearsStaleExtractionStampsAndHandlesMainWine() {
        val saved = org.json.JSONObject()
            .put("id", 7)
            .put("name", "Default")
            .put("dxwrapper", "dxvk")
            .put(
                "extraData",
                org.json.JSONObject()
                    .put("orionDefault", "1")
                    .put("syncMode", "esync")
                    .put("imgVersion", "22")
                    .put("dxwrapper", "dxvk-2.4.1;vkd3d-2.14.1;none")
                    .put("dxwrapperVerified", "1")
                    .put("wincomponents", "direct3d=1")
                    .put("box64Version", "0.3.2")
                    .put("fexcoreVersion", "2508+1")
                    .put("appliedBox64ecVersion", "custom-1")
                    .put("startupSelection", "1:i3")
                    .put("desktopTheme", "LIGHT,1280x720")
                    .put("audioDriver", "pulseaudio"),
            )

        val installed = setOf("proton-11-arm64ec", "proton-10-4-arm64ec")
        val prepared = SetupBundle.prepareRestoredContainerJson(saved, targetId = 1, targetName = "Orion", installedWine = installed)!!
        val outJson = prepared.first
        assertEquals("proton-11-arm64ec", prepared.second)
        assertEquals(1, outJson.getInt("id"))
        assertEquals("Default", outJson.getString("name"))
        assertEquals("proton-11-arm64ec", outJson.getString("wineVersion"))
        val extra = outJson.getJSONObject("extraData")
        assertEquals("1", extra.getString("orionDefault"))
        assertEquals("esync", extra.getString("syncMode"))
        for (stamp in SetupBundle.EXTRACTION_STAMPS) {
            assertFalse("Expected extraction stamp $stamp to be cleared", extra.has(stamp))
        }
    }

    @Test
    fun packAndUnpackHandlesMinExecModesAndLongSymlinkTargets() {
        val src = tmp.newFolder("src_long")
        val deep = File(src, "very/deep/" + "segment_".repeat(16)).apply { mkdirs() }
        val libFile = File(deep, "libdummy.so").apply {
            writeText("elf")
            setExecutable(false, false)
        }
        val longTarget = "/data/user/0/com.orion.mod/files/" + "longdir/".repeat(16) + "target.so"
        val sym = File(src, "usr/lib/" + "link_".repeat(18) + ".so").apply { parentFile?.mkdirs() }.toPath()
        Files.createSymbolicLink(sym, src.toPath().fileSystem.getPath(longTarget))

        val archive = File(tmp.root, "long.tar")
        SetupBundle.packDirectory(src, archive, compressZstd = false)

        val dst = tmp.newFolder("dst_long")
        SetupBundle.unpackDirectory(archive, dst, compressedZstd = false, minFileMode = 0x1F9, minDirMode = 0x1F9)

        val outLib = File(dst, libFile.relativeTo(src).path)
        assertTrue(outLib.isFile)
        val perms = Files.getPosixFilePermissions(outLib.toPath(), LinkOption.NOFOLLOW_LINKS)
        assertTrue(PosixFilePermission.OWNER_EXECUTE in perms)
        assertTrue(PosixFilePermission.GROUP_EXECUTE in perms)

        val outSym = File(dst, sym.toFile().relativeTo(src).path).toPath()
        assertTrue(Files.isSymbolicLink(outSym))
        assertEquals(longTarget, Files.readSymbolicLink(outSym).toString())
    }

    @Test
    fun sanitizeBackupNameAndPreviewHandleInvalidCharsAndDates() {
        val def = "2026-12-26 10-47"
        assertEquals("$def.zip", SetupBundle.previewZipFileName("", def))
        assertEquals("$def.zip", SetupBundle.previewZipFileName("   ", def))
        assertEquals("Before DXVK Test.zip", SetupBundle.previewZipFileName("Before DXVK Test.zip", def))
        assertEquals("Test-1-2.zip", SetupBundle.previewZipFileName("Test:1/2*?", def))
        assertEquals("", SetupBundle.sanitizeBackupName(".."))
        assertEquals("", SetupBundle.sanitizeBackupName("/\\"))
    }

    @Test
    fun resolveZipTargetAvoidsOverwritingExistingBackups() {
        val dir = tmp.newFolder("multi_backups")
        val first = SetupBundle.resolveZipTarget(dir, "Clean Setup", now = 1_766_700_000_000L)
        assertEquals("Clean Setup.zip", first.name)
        first.writeText("zip1")

        val second = SetupBundle.resolveZipTarget(dir, "Clean Setup", now = 1_766_700_000_000L)
        assertEquals("Clean Setup (2).zip", second.name)
        second.writeText("zip2")

        val third = SetupBundle.resolveZipTarget(dir, "Clean Setup", now = 1_766_700_000_000L)
        assertEquals("Clean Setup (3).zip", third.name)
    }

    @Test
    fun writePortableZipAndInspectZipFileRoundTripMetaFirstAndStoredPayloads() {
        val stage = tmp.newFolder("zip_stage")
        val fakeImageFs = File(stage, "imagefs.tzst").apply { writeBytes(byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte(), 1, 2, 3)) }
        val fakeAccounts = File(stage, "accounts.json").apply {
            writeText("""{"steam":{"name":"lokey","token":"tok"}}""")
        }
        val meta = org.json.JSONObject()
            .put("format", 4)
            .put("created", 1_766_740_000_000L)
            .put("app", "1.0.0-beta.5")
            .put(
                "items",
                org.json.JSONArray()
                    .put(
                        org.json.JSONObject()
                            .put("id", SetupBundle.ITEM_SYSTEM_IMAGEFS)
                            .put("category", "system")
                            .put("title", "Linux system files (ImageFs)")
                            .put("detail", "Core Linux"),
                    )
                    .put(
                        org.json.JSONObject()
                            .put("id", SetupBundle.ITEM_ACCOUNTS_STEAM)
                            .put("category", "accounts")
                            .put("title", "Steam")
                            .put("detail", "Account: lokey"),
                    ),
            )
            .put("containersFull", org.json.JSONArray().put(org.json.JSONObject().put("id", 1).put("name", "Default")))

        val outZip = File(tmp.root, "lokey-test.zip")
        SetupBundle.writePortableZip(
            destFile = outZip,
            metaJsonBytes = meta.toString().toByteArray(),
            payloads = listOf(
                SetupBundle.ZipPayload("imagefs.tzst", fakeImageFs, stored = true),
                SetupBundle.ZipPayload("accounts.json", fakeAccounts, stored = false),
            ),
        )

        // Verify central directory + order (setup-meta.json first, imagefs.tzst STORED, accounts.json DEFLATED)
        org.apache.commons.compress.archivers.zip.ZipFile(outZip).use { zf ->
            val names = zf.entriesInPhysicalOrder.asSequence().map { it.name }.toList()
            assertEquals("setup-meta.json", names.first())
            assertEquals(java.util.zip.ZipEntry.STORED, zf.getEntry("imagefs.tzst").method)
            assertEquals(java.util.zip.ZipEntry.DEFLATED, zf.getEntry("accounts.json").method)
        }

        val inspected = SetupBundle.inspectZipFile(outZip)!!
        assertEquals("lokey-test", inspected.name)
        assertEquals(1_766_740_000_000L, inspected.summary.created)
        assertEquals("1.0.0-beta.5", inspected.summary.appVersion)
        assertEquals(1, inspected.summary.containers)
        assertEquals(listOf("Steam"), inspected.summary.accounts)
        assertEquals(setOf(SetupBundle.Category.SYSTEM, SetupBundle.Category.ACCOUNTS), inspected.summary.available)
        assertEquals(2, inspected.items.size)

        // Unrelated zip without setup-meta or Orion entries returns null
        val trueOther = File(tmp.root, "other.zip")
        org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream(trueOther).use { zos ->
            zos.putArchiveEntry(org.apache.commons.compress.archivers.zip.ZipArchiveEntry("hello.txt"))
            zos.write("world".toByteArray())
            zos.closeArchiveEntry()
            zos.finish()
        }
        assertEquals(null, SetupBundle.inspectZipFile(trueOther))
    }

    @Test
    fun shouldIncludeContentPathFiltersSpecificWineBuildsDriversAndLayers() {
        val selected = setOf(
            "${SetupBundle.ITEM_SYSTEM_WINE_PREFIX}Proton/proton-11-arm64ec",
            SetupBundle.ITEM_SYSTEM_LAYERS,
        )
        assertTrue(SetupBundle.shouldIncludeContentPath("Proton", selected))
        assertTrue(SetupBundle.shouldIncludeContentPath("Proton/proton-11-arm64ec/bin/wine", selected))
        assertFalse(SetupBundle.shouldIncludeContentPath("Wine", selected))
        assertFalse(SetupBundle.shouldIncludeContentPath("Proton/proton-10-4-arm64ec/bin/wine", selected))
        assertFalse(SetupBundle.shouldIncludeContentPath("adrenotools/turnip/meta.json", selected))
        assertTrue(SetupBundle.shouldIncludeContentPath("DXVK/dxvk-2.4/profile.json", selected))
    }

    @Test
    fun filterBackupZipEntriesSeparatesPrefsLibraryControlsAndBlocksStorePrefsLeak() {
        val raw = linkedMapOf(
            "manifest.json" to """{"format":1,"created":123,"app":"beta","containers":[1],"games":["g1"]}""".toByteArray(),
            "settings/default.json" to """{"k":["b",true]}""".toByteArray(),
            "settings/steam.json" to """{"secret":["s","x"]}""".toByteArray(),
            "containers/1/config.json" to """{"id":1}""".toByteArray(),
            "library/g1/info.json" to """{"name":"Game"}""".toByteArray(),
            "profiles/pad.icp" to """{}""".toByteArray(),
        )
        val controlsOnly = SetupBundle.filterBackupZipEntries(raw, includeLibrary = false, includeControls = true, includePrefs = false)
        assertTrue("manifest.json" in controlsOnly)
        assertTrue("profiles/pad.icp" in controlsOnly)
        assertFalse("containers/1/config.json" in controlsOnly)
        assertFalse("library/g1/info.json" in controlsOnly)
        assertFalse("settings/default.json" in controlsOnly)
        assertFalse("settings/steam.json" in controlsOnly)
    }

    @Test
    fun deleteBackupsRemovesOnlySelectedZipArchivesAndPreservesOthers() {
        val dir = tmp.newFolder("delete_select")
        val f1 = File(dir, "keep-me.zip").apply { writeText("z1") }
        val f2 = File(dir, "drop-one.zip").apply { writeText("z2") }
        val f3 = File(dir, "drop-two.zip").apply { writeText("z3") }
        val ext = File(tmp.root, "external-keep.zip").apply { writeText("ext") }

        fun entry(file: File, external: Boolean = false) = SetupBundle.BackupEntry(
            id = file.absolutePath,
            name = file.nameWithoutExtension,
            file = file,
            legacyDir = null,
            isExternal = external,
            summary = SetupBundle.Summary(100L, "beta", 0, 0, file.length(), emptySet(), emptyList()),
            items = emptyList(),
        )

        SetupBundle.deleteEntries(
            listOf(
                entry(f2),
                entry(f3),
                entry(ext, external = true),
            ),
        )
        assertTrue(f1.isFile)
        assertFalse(f2.exists())
        assertFalse(f3.exists())
        assertTrue(ext.isFile)
    }
}
