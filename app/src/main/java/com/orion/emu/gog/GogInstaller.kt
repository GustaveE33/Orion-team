package com.orion.emu.gog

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
import java.util.zip.InflaterInputStream

/** What an install will do: the files of the game's depots for one language. */
class GogPlan(
    val product: String, val title: String, val buildId: String, val version: String, val language: String,
    /** The folder the game lives in under the install base. */
    val folder: String, val directories: List<String>, val files: List<GogContent.FileEntry>,
) {
    val totalBytes: Long get() = files.sumOf { it.size }
}

/** The install was cancelled. */
class GogCancelled : IOException("cancelled")

/**
 * Reads GOG's build and depot lists into a plan, and puts a plan on the disk: every chunk is fetched from a secure link, checked by the
 * MD5 of its packed bytes, unpacked, and checked again by the MD5 of what it unpacked to; every file whose list gives an MD5 is checked
 * whole. A file is written beside its place and moved there when it is right, and the names of finished files are kept in a journal
 * inside the game's folder, so that an install stopped by the phone, the network or the person goes on where it was.
 */
class GogInstaller(private val session: GogSource, private val clock: () -> Long = System::currentTimeMillis) {

    /** The plan for [product]: the newest public build, its depots in the language the phone prefers (or [language]). */
    fun plan(
        product: String, title: String, preferred: List<String>, language: String? = null, cancelled: () -> Boolean = { false },
        /** DLC (their product ids) to install with the game. */
        extras: Set<String> = emptySet(),
    ): GogPlan {
        val build = GogContent.newestBuild(session.json(GogContent.buildsUrl(product), signedIn = true))
        val manifest = GogContent.parseBuildManifest(session.json(build.link, signedIn = false))
        val offered = manifest.depots.filter { it.product == product }.flatMap { it.languages }.distinct()
        val chosenLanguage = language?.takeIf { l -> offered.any { it.equals(l, ignoreCase = true) } } ?: GogContent.language(offered, preferred)
        val depots = GogContent.depots(manifest, setOf(product) + extras, chosenLanguage)
        if (depots.none { it.product == product }) throw GogContentException("GOG has no Windows download of this game.")
        // a later depot wins a path, as on Windows (case does not tell two paths apart)
        val files = LinkedHashMap<String, GogContent.FileEntry>()
        val directories = LinkedHashSet<String>()
        for (depot in depots) {
            if (cancelled()) throw GogCancelled()
            val found = GogContent.parseDepot(session.json(GogContent.depotUrl(depot.manifest, build.link), signedIn = false), depot.product)
            directories += found.directories
            found.files.forEach { files[it.path.lowercase()] = it }
        }
        val folder = folderName(manifest.installDirectory) ?: folderName(title) ?: "GOG $product"
        return GogPlan(product, title, build.id, build.version, chosenLanguage, folder, directories.toList(), files.values.toList())
    }

    /**
     * Puts the plan under [target] (the game's folder). [progress] is told the bytes of files finished so far.
     * A file already there that matches GOG's checksum is kept, not fetched again, so an update only fetches what
     * changed. Before going on with what the journal calls done, each such file is looked at (there, and the right length), and
     * one that is not is fetched again. With [verify] the journal is not trusted, which makes this a repair: every file is checked
     * first ([checking] is told how far), then only what is wrong is fetched. A file that was half written goes on from where it
     * stopped; what is already in it is checked with the rest, when it is whole.
     */
    fun install(
        plan: GogPlan, target: File, threads: Int = if (com.orion.emu.library.Downloader.parallel) 8 else 4, progress: (Long) -> Unit = {}, cancelled: () -> Boolean = { false }, verify: Boolean = false,
        checking: (checked: Int, total: Int) -> Unit = { _, _ -> },
    ): StoreFiles.Result {
        target.mkdirs()
        val journal = File(target, JOURNAL)
        val done = HashSet<String>()
        // a journal of another build is not trusted: its files may be of that build
        val header = "build:${plan.buildId}"
        val lines = if (journal.isFile) journal.readLines() else emptyList()
        val trusted = !verify && lines.firstOrNull() == header
        if (trusted) done += lines.drop(1) else journal.writeText(header + "\n")
        plan.directories.forEach { File(target, it).mkdirs() }
        // the cheap look before going on: a file the journal calls done that is gone or the wrong length is fetched again
        if (trusted) done.removeAll(plan.files.filter { it.path in done && !StoreFiles.present(File(target, it.path), it.size) }.map { it.path }.toSet())
        val finished = AtomicLong(plan.files.filter { it.path in done }.sumOf { it.size })
        progress(finished.get())
        val links = LinkCache(plan.product)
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
                        if (cancelled()) throw GogCancelled()
                        if (intact(entry, target)) {
                            finished.addAndGet(entry.size)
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
                    if (cancelled()) throw GogCancelled()
                    if (!verify && intact(entry, target)) finished.addAndGet(entry.size).also(progress)
                    else {
                        written.incrementAndGet()
                        writeFile(entry, target, links, chunks, cancelled) { n ->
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

    /** Whether the file is already in place, whole, and matches the checksum GOG gives for it. */
    private fun intact(entry: GogContent.FileEntry, target: File): Boolean {
        val place = File(target, entry.path)
        if (!place.isFile || place.length() != entry.size) return false
        // an empty file, or one GOG gives no checksum for, can be told no better than by its length
        val md5 = entry.md5 ?: return true
        if (entry.size == 0L) return true
        val digest = MessageDigest.getInstance("MD5")
        place.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return hex(digest.digest()) == md5
    }

    private fun writeFile(entry: GogContent.FileEntry, target: File, links: LinkCache, chunks: ChunkCache, cancelled: () -> Boolean, count: (Long) -> Unit) {
        val place = File(target, entry.path)
        place.parentFile?.mkdirs()
        val part = File(place.path + ".orion-part")
        val mark = StoreFiles.mark(place)
        var counted = 0L
        // a file that was half written goes on from its note; if it then does not add up, it is written again from the start
        // (a file with no checksum cannot be told right afterwards, so it is always written whole)
        var resume = if (entry.md5 != null) StoreFiles.resumeAt(part, mark, entry.size, entry.parts.size) else null
        while (true) {
            counted = 0L
            var ok = true
            RandomAccessFile(part, "rw").use { out ->
                val digest = entry.md5?.let { MessageDigest.getInstance("MD5") }
                var first = 0
                var at = 0L
                val back = resume
                if (back != null) {
                    first = back.first
                    at = back.second
                    StoreFiles.rehash(part, at, digest)
                    counted = at
                    count(at)
                } else out.setLength(entry.size)
                var parts = first
                try {
                    // parts come in file order, so the whole-file check runs as they are written
                    for (i in first until entry.parts.size) {
                        if (cancelled()) throw GogCancelled()
                        val p = entry.parts[i]
                        val unpacked = chunks.get(p.chunk.md5) { fetch(p.chunk, entry.product, links, cancelled) }
                        out.seek(p.fileOffset)
                        out.write(unpacked, p.chunkOffset.toInt(), p.length.toInt())
                        digest?.update(unpacked, p.chunkOffset.toInt(), p.length.toInt())
                        at += p.length
                        counted += p.length
                        count(p.length)
                        parts = i + 1
                        if (parts % 64 == 0) StoreFiles.note(mark, parts, at)
                    }
                } finally {
                    // however it ended (a dropped line, a pause, the app closed), the next try knows how far this one got
                    if (parts < entry.parts.size) StoreFiles.note(mark, parts, at)
                }
                if (digest != null && hex(digest.digest()) != entry.md5) ok = false
            }
            if (ok) break
            if (resume == null) throw IOException("A downloaded file did not match GOG's checksum: ${entry.path}")
            // what the note vouched for was not right: start this file over, and take back what was counted
            count(-counted)
            resume = null
            part.delete()
            mark.delete()
        }
        place.delete()
        if (!part.renameTo(place)) throw IOException("Could not put ${entry.path} in place")
        mark.delete()
        // a file with no parts (an empty one) counted nothing above
        if (counted == 0L && entry.size > 0) count(entry.size)
    }

    /** One chunk's unpacked bytes: fetched from the endpoints in order, checked before and after unpacking. */
    private fun fetch(chunk: GogContent.Chunk, product: String, links: LinkCache, cancelled: () -> Boolean): ByteArray {
        var last: Exception? = null
        for (round in 0 until 3) {
            if (round > 0) {
                // a link that lapsed, or a host that refused, is asked for again
                links.drop()
                try { Thread.sleep(500L * (1 shl round)) } catch (_: InterruptedException) { throw GogCancelled() }
            }
            val endpoints = try { links.endpoints(session, clock) } catch (e: IOException) { last = e; continue }
            for (endpoint in endpoints) {
                if (cancelled()) throw GogCancelled()
                val url = GogContent.chunkUrl(endpoint, chunk.packedMd5) ?: continue
                try {
                    val packed = session.chunk(url, (chunk.packedSize + 4096).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    if (hex(MessageDigest.getInstance("MD5").digest(packed)) != chunk.packedMd5) throw IOException("A downloaded piece did not match GOG's checksum")
                    val unpacked = inflate(packed, chunk.size)
                    if (hex(MessageDigest.getInstance("MD5").digest(unpacked)) != chunk.md5) throw IOException("An unpacked piece did not match GOG's checksum")
                    return unpacked
                } catch (e: GogCancelled) {
                    throw e
                } catch (e: IOException) {
                    last = e
                }
            }
        }
        throw last ?: IOException("A piece of the game could not be fetched")
    }

    /** A product's secure link, fetched when first needed and again when under two minutes are left or a round failed. */
    private inner class LinkCache(private val product: String) {
        private var held: GogContent.SecureLink? = null

        @Synchronized fun endpoints(session: GogSource, clock: () -> Long): List<GogContent.Endpoint> {
            held?.takeIf { it.expires - clock() > 120_000 }?.let { return it.endpoints }
            val made = GogContent.parseSecureLink(session.json(GogContent.secureLinkUrl(product), signedIn = true), clock())
            held = made
            return made.endpoints
        }

        @Synchronized fun drop() { held = null }
    }

    /** The few chunks most recently unpacked: small files cut from one container ask for the same chunk one after another. */
    private class ChunkCache(private val maxBytes: Int = 24 * 1024 * 1024) {
        private val map = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
        private var totalBytes = 0L

        fun get(key: String, make: () -> ByteArray): ByteArray {
            synchronized(map) { map[key] }?.let { return it }
            val created = make()
            if (created.size > maxBytes / 2) return created
            synchronized(map) {
                if (key !in map) {
                    map[key] = created
                    totalBytes += created.size
                    val it = map.entries.iterator()
                    while ((totalBytes > maxBytes || map.size > 6) && it.hasNext()) {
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
        const val JOURNAL = ".orion-gog-done"

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        /** zlib data unpacked; it must come to exactly [size] bytes. */
        fun inflate(packed: ByteArray, size: Long): ByteArray {
            val out = ByteArray(size.toInt())
            var read = 0
            InflaterInputStream(packed.inputStream()).use { input ->
                while (read < out.size) {
                    val n = input.read(out, read, out.size - read)
                    if (n < 0) break
                    read += n
                }
                if (read != out.size || input.read() != -1) throw IOException("A piece unpacked to the wrong size")
            }
            return out
        }

        /** A folder name made of [text]: the characters a phone's storage and Windows both accept; null when nothing is left. */
        fun folderName(text: String): String? {
            val cleaned = text.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ").replace(Regex("\\s+"), " ").trim().trim('.')
            return cleaned.take(80).takeIf { it.isNotEmpty() && it != ".." }
        }
    }
}
