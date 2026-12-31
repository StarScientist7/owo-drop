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
    private var calm = 0.0; private var calmT = 0L             // the speed without its hiccups: the time left must not jump about

    /** call often (every screen refresh): returns bytes/s right now */
    @Synchronized fun now(): Double {
        val t = SystemClock.elapsedRealtime()
        val sum = Hub.xfers.sumOf { it.done }
        val moving = Hub.xfers.any { it.state == "go" }
        if (sum < lastSum) { samples.clear(); batchT0 = 0L }      // a new session cleared the list
        if (moving && batchT0 == 0L) { batchT0 = t; batchB0 = lastSum.coerceAtMost(sum); lastMove = t; average = 0.0; calm = 0.0; calmT = t }
        if (sum > lastSum) lastMove = t
        lastSum = sum
        samples.addLast(t to sum)
        while (samples.size > 2 && t - samples.first().first > 2500) samples.removeFirst()
        val (t0, s0) = samples.first()
        live = if (moving && t - t0 >= 300) (sum - s0) * 1000.0 / (t - t0) else if (moving) live else 0.0
        if (moving && live > 0) { calm = if (calm == 0.0) live else calm + (live - calm) * (1 - Math.exp(-(t - calmT) / 6000.0)); calmT = t }
        if (!moving && batchT0 != 0L) {                         // the batch just finished: keep its average
            val span = lastMove - batchT0
            average = if (span >= 300) (sum - batchB0) * 1000.0 / span else 0.0
            batchT0 = 0L
        }
        return live
    }
    val moving get() = Hub.xfers.any { it.state == "go" }

    /** bytes still to come: what is moving, and what is waiting behind it. -1 = nobody knows (a file without a size) */
    private fun togo(): Long {
        val xs = Hub.xfers; val go = xs.filter { it.state == "go" }
        if (go.any { it.size < 0 }) return -1
        var n = go.sumOf { (it.size - it.done).coerceAtLeast(0) }
        fun behind(files: List<Pair<String, Long>>, peer: String, incoming: Boolean) { val seen = xs.filter { it.peer == peer && it.incoming == incoming && it.state != "fail" }.mapTo(HashSet()) { it.name }
            n += files.sumOf { (name, size) -> if (name in seen) 0L else size.coerceAtLeast(0) } }
        if (Hub.mode == "drop") go.filter { it.all && !it.incoming }.map { it.peer }.distinct().forEach { p -> behind(Hub.items.map { it.name to it.size }, p, false) }
        Hub.offers.values.filter { it.state == "yes" && it.ended < it.files.size && go.any { x -> x.incoming && x.peer == it.from } }.forEach { behind(it.files, it.from, true) }
        (Lan.out ?: DropService.running?.out)?.takeIf { it.open }?.let { n += it.behind }      // picked meanwhile, next in line
        return n
    }
    /** how much of it all is there, 0..1. -1 = nobody knows */
    fun part(): Float { val n = togo(); val d = Hub.xfers.filter { it.state != "fail" }.sumOf { it.done }; return if (n < 0 || n + d == 0L) -1f else (d.toDouble() / (n + d)).toFloat() }
    /** what is there and what is still to come, while files move. null = nobody knows */
    fun total(): Long? { val n = if (moving) togo() else -1; return if (n < 0) null else n + Hub.xfers.filter { it.state != "fail" }.sumOf { it.done } }
    /** "2 min left" beside the speed, once it has seen enough to be honest. Empty = say nothing */
    @Synchronized fun left(): String {
        val t = SystemClock.elapsedRealtime()
        if (!moving || batchT0 == 0L || t - batchT0 < 3000) return ""
        if (t - lastMove > 5000) return "Not moving…"
        val n = togo(); return if (n < 0 || calm < 512) "" else words(n / calm)
    }
    /** seconds in words, rounded the way a person would say it */
    fun words(sec: Double): String { val s = sec - .5; val m = Math.ceil(s / 60).toLong(); return when {
        s < 5 -> "Almost there"; s <= 55 -> "${Math.ceil(s / 5).toInt() * 5} s left"; m < 60 -> "$m min left"; m < 24 * 60 -> "${m / 60} h" + (if (m % 60 > 0) " ${m % 60} min" else "") + " left"; else -> "Over a day left" } }

    /** 1.4 MB/s, or 230 KB/s when it's slow */
    fun rate(bps: Double): String = if (bps >= 1048576) "%.1f MB/s".format(bps / 1048576) else "${(bps / 1024).roundToInt()} KB/s"
}
