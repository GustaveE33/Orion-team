package com.orion.emu.contents

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OldPathsTest {

    @Test
    fun `rewrites both legacy package prefixes preserving binary size`() {
        val root = Files.createTempDirectory("oldpaths-bin").toFile()
        try {
            val elfLike = File(root, "libsample.so")
            val original = ("\u0000/data/data/com.winlator.cmod/files/usr/lib\u0000" +
                "/data/data/com.orion.emu/cache\u0000com.orion.emu").toByteArray(Charsets.US_ASCII)
            elfLike.writeBytes(original)

            val changed = OldPaths.fix(root)
            assertEquals(1, changed)

            val patched = elfLike.readBytes()
            assertEquals(original.size, patched.size)
            val expected = ("\u0000/data/data/com.orion.mod/././files/usr/lib\u0000" +
                "/data/data/com.orion.mod/cache\u0000com.orion.mod").toByteArray(Charsets.US_ASCII)
            assertArrayEquals(expected, patched)

            // Idempotent when already repathed
            assertEquals(0, OldPaths.fix(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rewrites patterns spanning 1MB read buffer boundary`() {
        val root = Files.createTempDirectory("oldpaths-boundary").toFile()
        try {
            val file = File(root, "large.bin")
            val chunkSize = 1 shl 20
            val data = ByteArray(chunkSize + 64) { 'A'.code.toByte() }
            val winlator = "com.winlator.cmod/".toByteArray(Charsets.US_ASCII)
            val orion = "com.orion.emu".toByteArray(Charsets.US_ASCII)
            System.arraycopy(winlator, 0, data, chunkSize - 5, winlator.size)
            System.arraycopy(orion, 0, data, data.size - orion.size, orion.size)
            file.writeBytes(data)

            assertEquals(1, OldPaths.fix(root))

            val patched = file.readBytes()
            assertEquals(data.size, patched.size)
            val winlatorReplacement = "com.orion.mod/././".toByteArray(Charsets.US_ASCII)
            val orionReplacement = "com.orion.mod".toByteArray(Charsets.US_ASCII)
            assertArrayEquals(winlatorReplacement, patched.copyOfRange(chunkSize - 5, chunkSize - 5 + winlatorReplacement.size))
            assertArrayEquals(orionReplacement, patched.copyOfRange(patched.size - orionReplacement.size, patched.size))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rewrites targeted iterable without touching unmentioned siblings`() {
        val root = Files.createTempDirectory("oldpaths-iter").toFile()
        try {
            val included = File(root, "included.sh").apply { writeText("/data/data/com.orion.emu/bin") }
            val untouched = File(root, "untouched.sh").apply { writeText("/data/data/com.orion.emu/bin") }

            val changed = OldPaths.fix(listOf(included, File(root, "missing")))
            assertEquals(1, changed)
            assertEquals("/data/data/com.orion.mod/bin", included.readText())
            assertEquals("/data/data/com.orion.emu/bin", untouched.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rewrites symlinks for both legacy packages`() {
        val root = Files.createTempDirectory("oldpaths-links").toFile()
        try {
            val linkWin = root.toPath().resolve("link_winlator")
            val linkOrion = root.toPath().resolve("link_orion")
            try {
                Files.createSymbolicLink(linkWin, root.toPath().fileSystem.getPath("/data/data/com.winlator.cmod/files/a"))
                Files.createSymbolicLink(linkOrion, root.toPath().fileSystem.getPath("/data/data/com.orion.emu/files/b"))
            } catch (e: Exception) {
                Assume.assumeNoException("Symlinks unsupported in this test environment", e)
                return
            }

            assertEquals(2, OldPaths.fix(listOf(linkWin.toFile(), linkOrion.toFile())))
            assertEquals("/data/data/com.orion.mod/files/a", Files.readSymbolicLink(linkWin).toString())
            assertEquals("/data/data/com.orion.mod/files/b", Files.readSymbolicLink(linkOrion).toString())
        } finally {
            root.deleteRecursively()
        }
    }
}
