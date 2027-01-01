package io.github.krlooo.nebula.transfer

import java.io.IOException
import kotlin.math.ceil

/** Token bucket. [bytesPerSecond] may be changed from any thread during a run; null is no limit. */
class RateLimiter(
    @Volatile var bytesPerSecond: Long?,
    private val nanoTime: () -> Long = System::nanoTime,
    private val sleep: (nanos: Long) -> Unit = { Thread.sleep(it / 1_000_000, (it % 1_000_000).toInt()) },
) {
    private var tokens = 0.0
    private var refilled = nanoTime()

    /** Blocks until [bytes] may pass. Sleeps in short slices to notice cancellation and rate changes. */
    fun acquire(bytes: Int, cancelled: () -> Boolean = { false }) {
        while (true) {
            if (cancelled()) throw IOException("cancelled")
            val now = nanoTime()
            val rate = bytesPerSecond
            if (rate == null) {
                refilled = now
                tokens = 0.0
                return
            }
            tokens = minOf(tokens + (now - refilled).toDouble() * rate / 1e9, maxOf(bytes, CHUNK_BYTES).toDouble())
            refilled = now
            if (tokens >= bytes) {
                tokens -= bytes
                return
            }
            sleep(minOf(ceil((bytes - tokens) * 1e9 / rate).toLong(), 50_000_000))
        }
    }
}
