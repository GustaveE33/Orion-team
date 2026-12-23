package com.orion.emu.contents

import android.util.Log
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Builds made for Winlator Cmod carry its data folder in their files. Orion's replacement is the same length
 * and names the same place under Orion's own folder, as in tools/repath_assets.py.
 */
object OldPaths {
    private const val TAG = "OldPaths"
    private const val OLD_WINLATOR_PKG = "com.winlator.cmod"
    private const val OLD_ORION_PKG = "com.orion.emu"
    private const val NEW_PKG = "com.orion.mod"

    private class Rule(oldText: String, newText: String) {
        val old: ByteArray = oldText.toByteArray(Charsets.US_ASCII)
        val new: ByteArray = newText.toByteArray(Charsets.US_ASCII)
        init {
            require(old.size == new.size)
        }
    }

    private val RULES = arrayOf(
        Rule("com.winlator.cmod/", "com.orion.mod/././"),
        Rule(OLD_ORION_PKG, NEW_PKG),
    )
    private val MAX_OLD_LEN = RULES.maxOf { it.old.size }

    /** Rewrites every file and link under [folder]; links are never followed. Returns how many were changed. */
    @JvmStatic
    fun fix(folder: File): Int {
        if (!folder.exists()) return 0
        var changed = 0
        val block = ByteArray(1 shl 20)
        try {
            Files.walkFileTree(folder.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(path: Path, attributes: BasicFileAttributes): FileVisitResult {
                    if (fixOne(path, attributes, block)) changed++
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(path: Path, e: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (e: IOException) {
            Log.w(TAG, "Could not look through $folder", e)
        }
        return changed
    }

    /** Rewrites only the listed extracted files and symlinks without walking unrelated siblings. Returns how many were changed. */
    @JvmStatic
    fun fix(files: Iterable<File>): Int {
        var changed = 0
        val block = ByteArray(1 shl 20)
        for (file in files) {
            val path = file.toPath()
            try {
                if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue
                val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                if (fixOne(path, attributes, block)) changed++
            } catch (e: IOException) {
                Log.w(TAG, "Left as it is: $path", e)
            }
        }
        return changed
    }

    private fun fixOne(path: Path, attributes: BasicFileAttributes, block: ByteArray): Boolean {
        try {
            if (attributes.isSymbolicLink) {
                val target = Files.readSymbolicLink(path).toString()
                val updated = target
                    .replace(OLD_WINLATOR_PKG, NEW_PKG)
                    .replace(OLD_ORION_PKG, NEW_PKG)
                if (updated != target) {
                    Files.delete(path)
                    Files.createSymbolicLink(path, path.fileSystem.getPath(updated))
                    return true
                }
            } else if (attributes.isRegularFile && patch(path.toFile(), block)) {
                return true
            }
        } catch (e: IOException) {
            Log.w(TAG, "Left as it is: $path", e)
        }
        return false
    }

    private class PendingPatch(val offset: Long, val replacement: ByteArray)

    private fun patch(file: File, block: ByteArray): Boolean {
        val patches = ArrayList<PendingPatch>()
        file.inputStream().use { input ->
            var kept = 0
            var start = 0L
            var eof = false
            while (!eof) {
                var filled = kept
                while (filled < block.size) {
                    val read = input.read(block, filled, block.size - filled)
                    if (read < 0) {
                        eof = true
                        break
                    }
                    filled += read
                }
                if (filled == 0) break
                var at = 0
                val scanLimit = if (eof) filled else filled - (MAX_OLD_LEN - 1)
                while (at < scanLimit) {
                    val rule = matchRule(block, at, filled)
                    if (rule != null) {
                        patches.add(PendingPatch(start + at, rule.new))
                        at += rule.old.size
                    } else {
                        at++
                    }
                }
                if (!eof) {
                    kept = filled - at
                    System.arraycopy(block, at, block, 0, kept)
                    start += at.toLong()
                }
            }
        }
        if (patches.isEmpty()) return false
        val written = file.lastModified()
        RandomAccessFile(file, "rw").use { out ->
            for (p in patches) {
                out.seek(p.offset)
                out.write(p.replacement)
            }
        }
        file.setLastModified(written)
        return true
    }

    private fun matchRule(block: ByteArray, at: Int, limit: Int): Rule? {
        for (rule in RULES) {
            val old = rule.old
            if (at + old.size > limit) continue
            var ok = true
            for (i in old.indices) {
                if (block[at + i] != old[i]) {
                    ok = false
                    break
                }
            }
            if (ok) return rule
        }
        return null
    }
}
