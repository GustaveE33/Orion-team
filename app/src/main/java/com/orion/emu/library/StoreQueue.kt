package com.orion.emu.library

import android.content.Context
import android.net.ConnectivityManager
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex

/**
 * What the Epic and GOG downloads share: they take turns (one at a time, in the order they were asked for), a download that loses the
 * network waits and tries again by itself, and the pace and the time left are measured the same way.
 */
object StoreQueue {
    /** One download works at a time; the rest wait here, first come first served. */
    val gate = Mutex()

    /** How long to wait before each new try after a failure that may pass. */
    val WAITS = longArrayOf(3_000, 6_000, 12_000, 30_000, 60_000, 60_000, 120_000, 120_000)

    /** The disk or the account does not allow this: waiting would not help. */
    class Hopeless(message: String) : IOException(message)

    /** Waits until the phone has a network again (or [stop] says so). */
    suspend fun waitForNetwork(context: Context, stop: () -> Boolean) {
        val network = context.getSystemService(ConnectivityManager::class.java)
        while (network.activeNetwork == null && !stop()) delay(3_000)
    }

    /** Whether the internet is really reachable, not only a network joined. */
    fun online(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val can = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return can.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Whether a failure is the kind a new try can cure: the connection, a busy server. */
    fun passing(e: Throwable): Boolean = when {
        e is Hopeless -> false
        e is IOException -> {
            val text = e.message.orEmpty()
            !(text.contains("No space left") || text.contains("ENOSPC") || text.contains("Read-only file system"))
        }
        else -> false
    }

    /**
     * Runs [attempt] until it works, trying again after a failure that may pass. Each wait is longer; a try that got further than the one
     * before starts the waits over, so a slow line that keeps moving is never given up on. A check ([verify]) is only asked for the
     * first time: once files have been touched ([attempt] calls `began`) a new try goes on from what is done. Anything [hopeless] says is
     * so, or the end of the waits, ends it with that failure.
     */
    suspend fun retrying(
        verify: Boolean,
        done: () -> Long,
        stopped: () -> Boolean,
        stop: () -> Throwable,
        hopeless: (Throwable) -> Boolean,
        offline: (Throwable) -> Unit,
        network: suspend () -> Unit,
        waits: LongArray = WAITS,
        online: () -> Boolean = { true },
        attempt: suspend (verify: Boolean, began: () -> Unit) -> Unit,
    ) {
        var tries = 0
        var reached = 0L
        var again = verify
        while (true) {
            try {
                attempt(again) { again = false }
                return
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val now = done()
                if (now > reached) tries = 0
                reached = maxOf(reached, now)
                // without internet it is never given up: the download carries on by itself when the connection returns
                if (hopeless(e) || !passing(e) || (tries >= waits.size && online())) throw e
                offline(e)
                delay(waits[minOf(tries++, waits.lastIndex)])
                network()
                if (stopped()) throw stop()
            }
        }
    }

    /** The speed over the last few seconds and the time left at that speed. */
    class Pace(private val window: Int = 10, private val every: Long = 500_000_000L) {
        private val seen = ArrayDeque<Pair<Long, Long>>()
        /** Bytes a second; 0 while it cannot be told. */
        var speed = 0L
            private set
        /** Seconds left at [speed]; 0 while it cannot be told. */
        var left = 0L
            private set

        fun feed(done: Long, total: Long, nanos: Long) {
            if (seen.isNotEmpty() && nanos - seen.last().first < every) return
            // a count that went down (a new try that counts again) starts the measure over
            if (seen.isNotEmpty() && done < seen.last().second) seen.clear()
            seen.addLast(nanos to done)
            if (seen.size > window) seen.removeFirst()
            val (then, had) = seen.first()
            val span = nanos - then
            speed = if (seen.size > 1 && span > 0) ((done - had) * 1e9 / span).toLong().coerceAtLeast(0) else 0
            left = if (speed > 0 && total > done) (total - done) / speed else 0
        }

        fun reset() {
            seen.clear()
            speed = 0
            left = 0
        }
    }
}
