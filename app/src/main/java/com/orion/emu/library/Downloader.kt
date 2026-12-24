package com.orion.emu.library

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException
import kotlin.random.Random
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLongArray

/**
 * One file to bring to the phone. [urls] are the same file on different servers, in the order to try; the first is
 * the main one. [size] and [sha256] are what the file must be (0 and null when not known), and [spare] is the room
 * that is needed beyond the file itself, for what is made from it.
 */
class Download(
    val urls: List<String>,
    val target: File,
    val size: Long = 0,
    val sha256: String? = null,
    val spare: Long = 0,
    /** The most a file may be when [size] is not known; 0 for no limit worth speaking of. */
    val limit: Long = 0,
)

/**
 * Downloads that a bad connection does not spoil. A download that stops is taken up again where it stopped, a server
 * that is busy or down is waited for and then left for the next one in the list, and nothing is used that is not
 * the file that was asked for. Only https is allowed, also after a redirect.
 *
 * [allowHttp] and [pause] exist for the tests.
 */
class Downloader(
    private val allowHttp: Boolean = false,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    /** An address that will not do, however often it is asked: the next server is tried. */
    private class Refused(message: String) : IOException(message)

    /** A server that is busy: it may say for how long. */
    private class Busy(message: String, val after: Long) : IOException(message)

    /**
     * Brings [download] to its target and tells the bytes done and in all (0 when unknown) as it goes. [progress] may
     * throw to stop; what was downloaded stays, so that the next call goes on from it. Throws an [IOException] with a
     * message a player can read when no server could give the file. Call off the main thread.
     */
    fun fetch(download: Download, progress: (Long, Long) -> Unit = { _, _ -> }) {
        require(download.urls.isNotEmpty()) { "No address to download from" }
        download.target.parentFile?.mkdirs()
        // a file that is there and is the right one is not downloaded again; with nothing to check it by, it is
        if (download.target.isFile && (download.size > 0 || download.sha256 != null) && matches(download.target, download)) {
            progress(download.target.length(), download.target.length())
            return
        }
        if (inPieces(download, progress)) return
        var last: IOException? = null
        for (address in download.urls) {
            try {
                fromAddress(address, download, progress)
                return
            } catch (e: IOException) {
                last = e
            }
        }
        throw last ?: IOException("The download did not work")
    }

    private class SplitFailed : IOException("The download in pieces did not work")

    /**
     * Brings a big file in [PIECES] ranges at once. Only for a file with a checksum, so that nothing wrong is ever
     * used. False means: take it the ordinary way. What [progress] throws comes through, and the pieces stay.
     */
    private fun inPieces(download: Download, progress: (Long, Long) -> Unit): Boolean {
        val size = download.size
        val target = download.target
        val part = File(target.path + ".part")
        // a part begun the ordinary way is finished the ordinary way
        if (!parallel || download.sha256 == null || size < SPLIT_FROM || part.exists()) return false
        val data = File(target.path + ".parts")
        val map = File(target.path + ".map")
        if (!data.exists() && size + download.spare > target.parentFile!!.usableSpace) return false

        val step = size / PIECES
        val starts = LongArray(PIECES) { it * step }
        val ends = LongArray(PIECES) { if (it == PIECES - 1) size else (it + 1) * step }
        val saved = if (data.length() == size && map.isFile) map.readText().split(',').mapNotNull { it.toLongOrNull() } else emptyList()
        val done = AtomicLongArray(PIECES)
        if (saved.size == PIECES) saved.forEachIndexed { i, n -> done.set(i, n.coerceIn(0, ends[i] - starts[i])) }
        RandomAccessFile(data, "rw").use { it.setLength(size) }

        val stop = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        fun piece(i: Int) {
            var failures = 0
            RandomAccessFile(data, "rw").use { output ->
                val block = ByteArray(1 shl 16)
                while (!stop.get() && starts[i] + done.get(i) < ends[i]) {
                    if (!connections.tryAcquire(200, TimeUnit.MILLISECONDS)) continue
                    try {
                        var at = starts[i] + done.get(i)
                        val connection = open(download.urls.first(), at, ends[i] - 1)
                        try {
                            val whole = connection.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                            // a server that does not do ranges, or has another file
                            if (connection.responseCode != 206 || rangeStart(connection) != at || whole != size) throw SplitFailed()
                            output.seek(at)
                            connection.inputStream.use { input ->
                                while (!stop.get() && at < ends[i]) {
                                    val read = input.read(block, 0, minOf(block.size.toLong(), ends[i] - at).toInt())
                                    if (read < 0) throw IOException("The download was cut short")
                                    output.write(block, 0, read)
                                    at += read
                                    done.addAndGet(i, read.toLong())
                                }
                            }
                        } finally {
                            connection.disconnect()
                        }
                    } catch (e: IOException) {
                        if (e is SplitFailed || e is Refused || ++failures >= ATTEMPTS) {
                            failed.set(true)
                            stop.set(true)
                        } else pause(FIRST_WAIT)
                    } finally {
                        connections.release()
                    }
                }
            }
        }

        fun total() = (0 until PIECES).sumOf { done.get(it) }
        fun save() = map.writeText((0 until PIECES).joinToString(",") { done.get(it).toString() })

        val pool = Executors.newFixedThreadPool(PIECES)
        try {
            repeat(PIECES) { i ->
                pool.execute {
                    try {
                        piece(i)
                    } catch (e: Throwable) {
                        failed.set(true)
                        stop.set(true)
                    }
                }
            }
            pool.shutdown()
            // progress is told from this thread only, as it is without pieces
            while (!pool.awaitTermination(200, TimeUnit.MILLISECONDS)) {
                save()
                progress(total(), size)
            }
        } finally {
            stop.set(true)
            pool.shutdown()
            pool.awaitTermination(45, TimeUnit.SECONDS)
            if (data.exists()) save()
        }

        if (!failed.get() && total() == size && data.renameTo(part)) {
            try {
                finish(part, target, download)
                progress(size, size)
                return true
            } catch (e: Refused) {
                // not the right file: finish has thrown it away
            }
        }
        // the ordinary way needs the room
        if (size + download.spare > target.parentFile!!.usableSpace) {
            data.delete()
            map.delete()
        }
        return false
    }

    /** Several tries on one server, with a longer wait after each. */
    private fun fromAddress(address: String, download: Download, progress: (Long, Long) -> Unit) {
        var wait = FIRST_WAIT
        for (attempt in 1..ATTEMPTS) {
            try {
                transfer(address, download, progress)
                return
            } catch (e: Refused) {
                throw e
            } catch (e: IOException) {
                if (attempt == ATTEMPTS) throw e
                val asked = (e as? Busy)?.after ?: 0
                // a little chance in the wait, so that many phones do not all come back at the same moment
                pause(maxOf(asked, wait + Random.nextLong(0, wait / 2 + 1)).coerceAtMost(MAX_WAIT))
                wait = (wait * 2).coerceAtMost(MAX_WAIT)
            }
        }
    }

    private fun transfer(address: String, download: Download, progress: (Long, Long) -> Unit) {
        val target = download.target
        val part = File(target.path + ".part")
        // with nothing to check the file by, nothing says that a part is a piece of this file: it is not gone on from
        val verifiable = download.size > 0 || download.sha256 != null
        if (!verifiable) part.delete()
        var have = if (part.isFile) part.length() else 0L
        // more than the file can be is not a piece of it
        if (download.size > 0 && have > download.size) {
            part.delete()
            have = 0
        }
        val needed = (if (download.size > 0) download.size - have else 0) + download.spare
        if (needed > target.parentFile!!.usableSpace) throw Refused("There is not enough free space")

        if (download.size > 0 && have == download.size) {
            // all of it is already here
            finish(part, target, download)
            progress(download.size, download.size)
            return
        }

        val connection = open(address, have)
        try {
            val code = connection.responseCode
            when {
                code == 429 || code == 503 -> throw Busy("The server is busy", retryAfter(connection))
                code == 416 -> {
                    // the part is not a piece of this file: start again
                    part.delete()
                    throw IOException("The download had to start again")
                }
                code == 408 || code in 500..599 -> throw IOException("The server answered $code")
                code != 200 && code != 206 -> throw Refused("The server answered $code")
            }
            // a server that does not do ranges sends it all, and then it is taken from the start
            val resumed = code == 206 && have > 0 && rangeStart(connection) == have
            if (code == 206 && !resumed) {
                part.delete()
                throw IOException("The download had to start again")
            }
            val start = if (resumed) have else 0L
            val stated = connection.contentLengthLong.coerceAtLeast(0)
            val total = if (stated > 0) start + stated else 0L
            if (download.size > 0 && total > 0 && total != download.size) throw Refused("This is not the file Orion expected")
            if (download.size == 0L && download.limit > 0 && total > download.limit) throw Refused("The file is bigger than it should be")

            val digest = download.sha256?.let { MessageDigest.getInstance("SHA-256") }
            if (resumed && digest != null) part.inputStream().use { feed(it, digest) }
            var done = start
            val expected = if (download.size > 0) download.size else total
            FileOutputStream(part, resumed).use { output ->
                connection.inputStream.use { input ->
                    val block = ByteArray(1 shl 16)
                    while (true) {
                        val read = input.read(block)
                        if (read < 0) break
                        output.write(block, 0, read)
                        digest?.update(block, 0, read)
                        done += read
                        if (expected == 0L && done > (if (download.limit > 0) download.limit else MAX_UNKNOWN)) throw Refused("The file is far bigger than it should be")
                        if (expected > 0 && done > expected) throw Refused("The file is bigger than it should be")
                        progress(done, expected)
                    }
                }
            }
            // what is here stays, and the next try goes on from it
            if (expected > 0 && done < expected) throw IOException("The download was cut short")
            finish(part, target, download, digest)
        } finally {
            connection.disconnect()
        }
    }

    /** Checks the finished part, and makes it the file. A part that is not the file is thrown away. */
    private fun finish(part: File, target: File, download: Download, digest: MessageDigest? = null) {
        if (download.size > 0 && part.length() != download.size) {
            part.delete()
            throw Refused("This is not the file Orion expected")
        }
        if (download.sha256 != null) {
            val sum = (digest ?: MessageDigest.getInstance("SHA-256").also { part.inputStream().use { input -> feed(input, it) } })
                .digest().toHex()
            if (!sum.equals(download.sha256, true)) {
                part.delete()
                throw Refused("This is not the file Orion expected, so it was not used")
            }
        }
        target.delete()
        // what a download in pieces left is of no use once the file is here
        File(target.path + ".parts").delete()
        File(target.path + ".map").delete()
        if (!part.renameTo(target)) throw IOException("The file could not be saved")
    }

    private fun open(start: String, from: Long, to: Long? = null): HttpURLConnection {
        var address = start
        for (hop in 0..MAX_HOPS) {
            val secure = acceptable(address) || (allowHttp && address.startsWith("http://"))
            if (!secure) throw Refused("The server sent Orion to an address that is not secure")
            val connection = URL(address).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 20_000
            // a server that squeezes what it sends would state a length that is not the file's
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("User-Agent", "OrionEmu")
            if (from > 0 || to != null) connection.setRequestProperty("Range", "bytes=$from-${to ?: ""}")
            val code = connection.responseCode
            if (code in REDIRECTS) {
                val where = connection.getHeaderField("Location") ?: throw Refused("The server gave no address")
                connection.disconnect()
                address = URL(URL(address), where).toString()
                continue
            }
            return connection
        }
        throw Refused("The server sent Orion round in circles")
    }

    private fun rangeStart(connection: HttpURLConnection): Long =
        connection.getHeaderField("Content-Range")?.substringAfter("bytes ", "")?.substringBefore('-')?.trim()?.toLongOrNull() ?: -1

    private fun retryAfter(connection: HttpURLConnection): Long =
        (connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 0) * 1000

    private fun matches(file: File, download: Download): Boolean {
        if (download.size > 0 && file.length() != download.size) return false
        val wanted = download.sha256 ?: return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { feed(it, digest) }
        return digest.digest().toHex().equals(wanted, true)
    }

    private fun feed(input: java.io.InputStream, digest: MessageDigest) {
        val block = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(block)
            if (read < 0) break
            digest.update(block, 0, read)
        }
    }

    companion object {
        /**
         * Whether an address may be fetched: https always. A debug build also takes this phone's own loopback address,
         * on port 8765, which is how a test server on the computer is reached (adb reverse); a release build never does.
         */
        fun acceptable(address: String): Boolean =
            address.startsWith("https://") || (com.orion.emu.BuildConfig.DEBUG && address.startsWith("http://127.0.0.1:8765/"))


        /** "Faster downloads" in Settings: off unless the player turns it on. */
        @Volatile var parallel = false
        private const val PREFS = "orion_downloads"

        fun load(context: android.content.Context) {
            parallel = context.getSharedPreferences(PREFS, 0).getBoolean("parallel", false)
        }

        fun choose(context: android.content.Context, on: Boolean) {
            parallel = on
            context.getSharedPreferences(PREFS, 0).edit().putBoolean("parallel", on).apply()
        }

        private const val PIECES = 4
        private const val SPLIT_FROM = 32L shl 20
        /** Connections for pieces, across all downloads at once. */
        private val connections = Semaphore(8)
        private const val ATTEMPTS = 4
        private const val FIRST_WAIT = 2_000L
        private const val MAX_WAIT = 60_000L
        private const val MAX_HOPS = 5
        private const val MAX_UNKNOWN = 2L shl 30
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

        /** What went wrong on the way, in words a player can act on. */
        fun explain(e: IOException): String = when (e) {
            is UnknownHostException -> "Orion could not reach the download server. Check the internet connection and try again"
            is SocketTimeoutException -> "The download server took too long to answer. Try again"
            is SSLException -> "The connection to the download server could not be made safely, so nothing was downloaded"
            is SocketException -> "The connection dropped. Check the internet connection and try again"
            else -> e.message?.takeIf { it.isNotBlank() } ?: "The download did not work"
        }
    }
}
