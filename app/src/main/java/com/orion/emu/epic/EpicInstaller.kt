package com.orion.emu.epic

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import com.orion.emu.library.StoreFiles
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** What an install will do: the files of one build of one game. */
class EpicPlan(
    val app: String, val namespace: String, val catalogItemId: String, val title: String, val buildVersion: String,
    val manifest: EpicManifest, val bases: List<String>,
    /** The folder the game lives in under the install base. */
    val folder: String,
    /** The files to write (symlinks left out), with their cleaned paths. */
    val files: List<Entry>,
    /** The online anti-cheat the files carry, if any: the game may not start online. */
    val antiCheat: String?,
    val manifestHash: String,
) {
    class Entry(val path: String, val file: EpicManifest.FileEntry)

    val totalBytes: Long get() = files.sumOf { it.file.size }
    val downloadBytes: Long get() = manifest.downloadBytes
    val program: String? get() = EpicInstaller.cleanPath(manifest.launchExe.replace('\\', '/').trimStart('.', '/'))
}

/** The install was cancelled. */
class EpicCancelled : IOException("cancelled")

/**
 * Reads Epic's asset pointer and manifest into a plan, and puts a plan on the disk: every chunk is fetched from a CDN folder, unpacked,
 * and checked by its SHA-1; every file is checked whole. A file is written beside its place and moved there when it is right, and the names
 * of finished files are kept in a journal in the game's folder, so that an install stopped by the phone, the network or the person goes on
 * where it was.
 */
class EpicInstaller(private val source: EpicSource) {

    /** The plan for [app]: its newest Windows build from the asset service. */
    fun plan(app: String, namespace: String, catalogItem: String, title: String, folderName: String?, cancelled: () -> Boolean = { false }): EpicPlan {
        val build = EpicContent.parseAsset(source.api(EpicContent.assetUrl(namespace, catalogItem, app)))
        var failed = 0
        var mismatched = 0
        for ((index, url) in build.manifestUrls.withIndex()) {
            if (cancelled()) throw EpicCancelled()
            val data = try { source.file(url, EpicManifest.MAX_BODY) } catch (e: IOException) { failed++; continue }
            val hash = EpicManifest.hex(MessageDigest.getInstance("SHA-1").digest(data))
            if (build.manifestHash != null && build.manifestHash != hash) { mismatched++; continue }
            val manifest = EpicManifest.parse(data)
            val rest = build.bases.filterIndexed { i, _ -> i != index }
            val entries = ArrayList<EpicPlan.Entry>()
            val seen = HashSet<String>()
            for (file in manifest.files) {
                if (file.symlinkTarget.isNotEmpty()) continue
                val path = cleanPath(file.name.replace('\\', '/')) ?: throw IOException("Epic's file list holds a path Orion will not write: ${file.name.take(60)}")
                if (!seen.add(path.lowercase())) throw IOException("Epic's file list names a file twice: ${file.name.take(60)}")
                entries += EpicPlan.Entry(path, file)
            }
            val folder = folderName(folderName ?: "") ?: folderName(title) ?: "Epic $app"
            return EpicPlan(app, namespace, catalogItem, title, build.buildVersion, manifest, listOf(build.bases[index]) + rest, folder, entries, antiCheat(entries.map { it.path }), hash)
        }
        throw IOException(
            if (mismatched > 0 && failed == 0) "The game's file list from Epic's servers did not match its checksum. Try again later."
            else "Orion could not download the game's file list from any of Epic's servers. Check the connection and try again.",
        )
    }

    /**
     * Puts the plan under [target] (the game's folder). [progress] is told the bytes of files finished so far.
     * A file already there that matches Epic's checksum is kept, not fetched again, so an update only fetches what
     * changed. Before going on with what the journal calls done, each such file is looked at (there, and the right length), and
     * one that is not is fetched again. With [verify] the journal is not trusted, which makes this a repair: every file is checked
     * first ([checking] is told how far), then only what is wrong is fetched. A file that was half written goes on from where it
     * stopped; what is already in it is checked with the rest, when it is whole.
     */
    fun install(
        plan: EpicPlan, target: File, threads: Int = if (com.orion.emu.library.Downloader.parallel) 8 else 4, progress: (Long) -> Unit = {}, cancelled: () -> Boolean = { false }, verify: Boolean = false,
        checking: (checked: Int, total: Int) -> Unit = { _, _ -> },
    ): StoreFiles.Result {
        target.mkdirs()
        val journal = File(target, JOURNAL)
        val done = HashSet<String>()
        // a journal of another build is not trusted: its files may be of that build
        val header = "build:${plan.manifestHash}"
        val lines = if (journal.isFile) journal.readLines() else emptyList()
        val trusted = !verify && lines.firstOrNull() == header
        if (trusted) done += lines.drop(1) else journal.writeText(header + "\n")
        // the cheap look before going on: a file the journal calls done that is gone or the wrong length is fetched again
        if (trusted) done.removeAll(plan.files.filter { it.path in done && !StoreFiles.present(File(target, it.path), it.file.size) }.map { it.path }.toSet())
        val finished = AtomicLong(plan.files.filter { it.path in done }.sumOf { it.file.size })
        progress(finished.get())
        val chunks = ChunkCache()
        val pool = Executors.newFixedThreadPool(threads.coerceIn(1, 8))
        val lock = Any()
        val written = AtomicInteger(0)
        val fetched = AtomicLong(0)
        try {
            var todo = plan.files.filter { it.path !in done }
            if (verify) {
                // every file is looked at before anything is fetched, so that the person sees how much is wrong
                val total = todo.size
                val checked = AtomicInteger(0)
                val bad = ConcurrentHashMap.newKeySet<String>()
                checking(0, total)
                await(todo.map { entry ->
                    pool.submit(Callable {
                        if (cancelled()) throw EpicCancelled()
                        if (intact(entry, target)) {
                            finished.addAndGet(entry.file.size)
                            synchronized(lock) { journal.appendText(entry.path + "\n") }
                        } else bad.add(entry.path)
                        checking(checked.incrementAndGet(), total)
                    })
                })
                todo = todo.filter { it.path in bad }
                progress(finished.get())
            }
            await(todo.map { entry ->
                pool.submit(Callable {
                    if (cancelled()) throw EpicCancelled()
                    if (!verify && intact(entry, target)) finished.addAndGet(entry.file.size).also(progress)
                    else {
                        written.incrementAndGet()
                        writeFile(plan, entry, target, chunks, cancelled) { n ->
                            finished.addAndGet(n).also(progress)
                            if (n > 0) fetched.addAndGet(n)
                        }
                    }
                    synchronized(lock) { journal.appendText(entry.path + "\n") }
                })
            })
        } finally {
            pool.shutdownNow()
        }
        return StoreFiles.Result(plan.files.size, if (verify) written.get() else 0, fetched.get())
    }

    private fun await(futures: List<java.util.concurrent.Future<*>>) {
        try {
            futures.forEach { f ->
                try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
            }
        } catch (e: Throwable) {
            futures.forEach { it.cancel(true) }
            throw e
        }
    }

    /** Whether the file is already in place, whole, and matches the checksum Epic gives for it. */
    private fun intact(entry: EpicPlan.Entry, target: File): Boolean {
        val file = entry.file
        val place = File(target, entry.path)
        if (!place.isFile || place.length() != file.size) return false
        // an empty file, or one Epic gives no checksum for, can be told no better than by its length
        if (!file.hasSha1 || file.size == 0L) return true
        val digest = MessageDigest.getInstance("SHA-1")
        place.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().contentEquals(file.sha1)
    }

    private fun writeFile(plan: EpicPlan, entry: EpicPlan.Entry, target: File, chunks: ChunkCache, cancelled: () -> Boolean, count: (Long) -> Unit) {
        val place = File(target, entry.path)
        place.parentFile?.mkdirs()
        val part = File(place.path + ".orion-part")
        val mark = StoreFiles.mark(place)
        val file = entry.file
        // a file that was half written goes on from its note; if it then does not add up, it is written again from the start
        // (a file with no checksum cannot be told right afterwards, so it is always written whole)
        var resume = if (file.hasSha1) StoreFiles.resumeAt(part, mark, file.size, file.parts.size) else null
        while (true) {
            var counted = 0L
            var ok = true
            RandomAccessFile(part, "rw").use { out ->
                val digest = if (file.hasSha1) MessageDigest.getInstance("SHA-1") else null
                var first = 0
                var at = 0L
                val back = resume
                if (back != null) {
                    first = back.first
                    at = back.second
                    StoreFiles.rehash(part, at, digest)
                    counted = at
                    count(at)
                } else out.setLength(file.size)
                var parts = first
                try {
                    // parts come in file order, so the whole-file check runs as they are written
                    for (i in first until file.parts.size) {
                        if (cancelled()) throw EpicCancelled()
                        val p = file.parts[i]
                        if (p.size > 0) {
                            val chunk = plan.manifest.chunks[p.chunk]
                            val bytes = chunks.get(p.chunk) { fetch(plan, chunk, cancelled) }
                            out.seek(at)
                            out.write(bytes, p.offset.toInt(), p.size.toInt())
                            digest?.update(bytes, p.offset.toInt(), p.size.toInt())
                            at += p.size
                            counted += p.size
                            count(p.size)
                        }
                        parts = i + 1
                        if (parts % 64 == 0) StoreFiles.note(mark, parts, at)
                    }
                } finally {
                    // however it ended (a dropped line, a pause, the app closed), the next try knows how far this one got
                    if (parts < file.parts.size) StoreFiles.note(mark, parts, at)
                }
                if (digest != null && !digest.digest().contentEquals(file.sha1)) ok = false
            }
            if (ok) break
            if (resume == null) throw IOException("A downloaded file did not match Epic's checksum: ${entry.path}")
            // what the note vouched for was not right: start this file over, and take back what was counted
            count(-counted)
            resume = null
            part.delete()
            mark.delete()
        }
        place.delete()
        if (!part.renameTo(place)) throw IOException("Could not put ${entry.path} in place")
        mark.delete()
    }

    /** One chunk's unpacked bytes: fetched from the CDN folders in order, unpacked and checked. */
    private fun fetch(plan: EpicPlan, chunk: EpicManifest.Chunk, cancelled: () -> Boolean): ByteArray {
        val locator = plan.manifest.chunkPath(chunk)
        if (!EpicContent.validLocator(locator)) throw IOException("A piece of the game has a name Orion will not fetch")
        var last: Exception? = null
        for (round in 0 until 3) {
            if (round > 0) try { Thread.sleep(500L * (1 shl round)) } catch (_: InterruptedException) { throw EpicCancelled() }
            for (base in plan.bases) {
                if (cancelled()) throw EpicCancelled()
                try {
                    val packed = source.file("$base/$locator", (chunk.fileSize + 4096).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    val bytes = EpicContent.decodeChunk(packed, chunk.window)
                    if (chunk.hasSha1 && !MessageDigest.getInstance("SHA-1").digest(bytes).contentEquals(chunk.sha1)) {
                        throw IOException("A downloaded piece did not match Epic's checksum")
                    }
                    return bytes
                } catch (e: EpicCancelled) {
                    throw e
                } catch (e: IOException) {
                    last = e
                    // a game Epic encrypted will not get better by asking again
                    if (e.message?.contains("encrypted") == true) throw e
                }
            }
        }
        throw last ?: IOException("A piece of the game could not be fetched")
    }

    /** The few chunks most recently unpacked: files cut from the same chunk ask for it one after another. */
    private class ChunkCache(private val maxBytes: Int = 16 * 1024 * 1024) {
        private val map = LinkedHashMap<Int, ByteArray>(16, 0.75f, true)
        private var totalBytes = 0L

        fun get(key: Int, make: () -> ByteArray): ByteArray {
            synchronized(map) { map[key] }?.let { return it }
            val created = make()
            if (created.size > maxBytes / 2) return created
            synchronized(map) {
                if (key !in map) {
                    map[key] = created
                    totalBytes += created.size
                    val it = map.entries.iterator()
                    while ((totalBytes > maxBytes || map.size > 8) && it.hasNext()) {
                        val oldest = it.next()
                        if (oldest.key == key) continue
                        totalBytes -= oldest.value.size
                        it.remove()
                    }
                }
            }
            return created
        }
    }

    companion object {
        const val JOURNAL = ".orion-epic-done"

        /** A path under the game's folder: forward slashes, no empty, `.` or `..` parts, no drive letter, nothing a phone's storage refuses. Null when it cannot be one. */
        fun cleanPath(text: String): String? {
            if (text.isEmpty() || text.length > 400 || text.startsWith("/") || text.any { it.code < 0x20 || it == ':' || it == '*' || it == '?' || it == '"' || it == '<' || it == '>' || it == '|' }) return null
            val parts = text.split('/')
            if (parts.any { it.isEmpty() || it == "." || it == ".." || it.length > 200 || it.endsWith(" ") || it.endsWith(".") }) return null
            return parts.joinToString("/")
        }

        /** A folder name made of [text]: the characters a phone's storage and Windows both accept; null when nothing is left. */
        fun folderName(text: String): String? {
            val cleaned = text.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ").replace(Regex("\\s+"), " ").trim().trim('.')
            return cleaned.take(80).takeIf { it.isNotEmpty() && it != ".." }
        }

        /** The online anti-cheat the file names show. Orion cannot run these under Wine, so the game may refuse to start online. */
        fun antiCheat(paths: List<String>): String? {
            val names = paths.map { it.substringAfterLast('/').lowercase() }
            return when {
                names.any { it == "easyanticheat.exe" || it.startsWith("easyanticheat_") || it == "easyanticheat_eos_setup.exe" } -> "Easy Anti-Cheat"
                names.any { it == "beservice.exe" || it == "beclient.dll" || it.startsWith("beservice_") } -> "BattlEye"
                else -> null
            }
        }
    }
}
