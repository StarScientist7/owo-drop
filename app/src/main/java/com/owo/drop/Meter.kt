package com.owo.drop

// How fast files are moving, for every kind of transfer: phone to phone, Same Wi-Fi and computers.
// Live speed over the last couple of seconds while something moves; afterwards, the average of that batch.
// Slow transfers read in KB/s, so a working transfer never shows a flat 0.0.
import android.os.SystemClock
import kotlin.math.roundToInt

object Meter {
    private val samples = ArrayDeque<Pair<Long, Long>>()      // (time ms, bytes moved so far)
    private var batchT0 = 0L; private var batchB0 = 0L; private var lastMove = 0L; private var lastSum = 0L
    @Volatile var average = 0.0; private set                   // bytes/s of the last finished batch (0 = none yet)
    @Volatile var live = 0.0; private set

    /** call often (every screen refresh): returns bytes/s right now */
    @Synchronized fun now(): Double {
        val t = SystemClock.elapsedRealtime()
        val sum = Hub.xfers.sumOf { it.done }
        val moving = Hub.xfers.any { it.state == "go" }
        if (sum < lastSum) { samples.clear(); batchT0 = 0L }      // a new session cleared the list
        if (moving && batchT0 == 0L) { batchT0 = t; batchB0 = lastSum.coerceAtMost(sum); lastMove = t; average = 0.0 }
        if (sum > lastSum) lastMove = t
        lastSum = sum
        samples.addLast(t to sum)
        while (samples.size > 2 && t - samples.first().first > 2500) samples.removeFirst()
        val (t0, s0) = samples.first()
        live = if (moving && t - t0 >= 300) (sum - s0) * 1000.0 / (t - t0) else if (moving) live else 0.0
        if (!moving && batchT0 != 0L) {                         // the batch just finished: keep its average
            val span = lastMove - batchT0
            average = if (span >= 300) (sum - batchB0) * 1000.0 / span else 0.0
            batchT0 = 0L
        }
        return live
    }
    val moving get() = Hub.xfers.any { it.state == "go" }

    /** 1.4 MB/s, or 230 KB/s when it's slow */
    fun rate(bps: Double): String = if (bps >= 1048576) "%.1f MB/s".format(bps / 1048576) else "${(bps / 1024).roundToInt()} KB/s"
}
