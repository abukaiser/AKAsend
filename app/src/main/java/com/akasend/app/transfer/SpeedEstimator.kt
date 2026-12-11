package com.akasend.app.transfer

/**
 * Sliding-window throughput estimate. Returns null until enough data was observed for a
 * meaningful number (at least [minWindowMs] of samples and [minBytes] transferred).
 */
class SpeedEstimator(
    private val clock: () -> Long = System::currentTimeMillis,
    private val windowMs: Long = 5_000,
    private val minWindowMs: Long = 2_000,
    private val minBytes: Long = 512 * 1024,
) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    fun reset() = samples.clear()

    fun add(totalBytes: Long) {
        val now = clock()
        samples.addLast(now to totalBytes)
        while (samples.size > 2 && now - samples.first().first > windowMs) samples.removeFirst()
    }

    fun bytesPerSecond(): Long? {
        if (samples.size < 2) return null
        val (t0, b0) = samples.first()
        val (t1, b1) = samples.last()
        val dt = t1 - t0
        val db = b1 - b0
        if (dt < minWindowMs || db < minBytes) return null
        return db * 1000 / dt
    }

    fun etaSeconds(remainingBytes: Long?): Long? {
        val rate = bytesPerSecond() ?: return null
        if (remainingBytes == null || remainingBytes < 0 || rate <= 0) return null
        return (remainingBytes + rate - 1) / rate
    }
}
