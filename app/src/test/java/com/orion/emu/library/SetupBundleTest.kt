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
}
