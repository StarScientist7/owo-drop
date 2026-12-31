package com.owo.drop

// Three files on the way at once, over lines that stay open, and big files cut into pieces: one lost packet then slows a third of the
// drop instead of all of it, and a blip costs one piece instead of the file. Only between DROPs that both say they can ("lanes").
import android.content.Context
import android.net.Uri
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

object Lanes {
    const val N = 3
    const val PIECE = 8L shl 20
    /** file [i], [len] bytes of it from [from]. [cut] = only a piece of the file */
    class Piece(val i: Int, val from: Long, val len: Long, val cut: Boolean)
    /** a file without a known size, or not bigger than two pieces, goes whole (len -1 = whatever is in it) */
    fun cut(sizes: List<Long>, lanes: Int): List<Piece> = sizes.flatMapIndexed { i, s ->
        if (lanes < 2 || s <= 2 * PIECE) listOf(Piece(i, 0, s, false)) else (0 until s step PIECE).map { Piece(i, it, minOf(PIECE, s - it), true) } }
    /** some apps hand over a pipe: it can only be read from start to end */
    fun seeks(p: android.os.ParcelFileDescriptor) = try { android.system.Os.lseek(p.fileDescriptor, 0, android.system.OsConstants.SEEK_CUR); true } catch (_: Exception) { false }
    /** works through the pieces in order, [lanes] at a time; back when all are done or it is stopped */
    fun run(ps: List<Piece>, lanes: Int, stop: () -> Boolean, go: (Piece) -> Unit) {
        val q = ConcurrentLinkedQueue(ps)
        fun lane() { while (!stop()) { val p = q.poll() ?: break; try { go(p) } catch (_: Exception) {} } }
        if (lanes < 2) return lane()
        (1..minOf(lanes, ps.size)).map { thread(name = "lane $it") { lane() } }.forEach { it.join() }
    }
}

/** a file being put together from its pieces, wherever they come in. Ends once: whole, or dropped */
class Sink(private val c: Context, val x: Hub.Xfer, name: String, folder: String, private val alive: () -> Boolean, private val ended: (Boolean) -> Unit) {
    private val u: Uri; private val os: OutputStream; private val mime: String
    private val ch get() = (os as FileOutputStream).channel
    private val had = HashMap<Long, Long>()
    @Volatile var over = false; private set
    @Volatile private var at = System.currentTimeMillis()
    init {
        val (dir, base) = Saver.split(name, folder); val (a, b, m) = Saver.open(c, base, x.mime.ifBlank { null }, dir)
        u = a; os = b; mime = m; x.mime = m
        if (b !is FileOutputStream) { try { b.close() } catch (_: Exception) {}; Saver.drop(c, a); throw IllegalStateException("no pieces here") }
        thread(name = "sink", isDaemon = true) { while (!over) { Thread.sleep(1000); if (!alive() || System.currentTimeMillis() - at > 30_000) drop() } }      // stopped, or they left without a word
    }
    fun write(b: ByteArray, n: Int, pos: Long) {
        val bb = ByteBuffer.wrap(b, 0, n); var p = pos
        try { while (bb.hasRemaining()) { check(!over); p += ch.write(bb, p) } } catch (e: java.io.IOException) { if (!over && !Saver.fits(c, x.size - x.done)) x.full = true; throw e }
        at = System.currentTimeMillis(); x.add(n.toLong()); Hub.changed()
    }
    /** a piece is all in. True = kept; the last one makes the file whole */
    fun done(from: Long, len: Long): Boolean {
        synchronized(this) { if (over) return false
            if (had.put(from, len) != null) x.add(-len)                  // came twice: its "got it" was lost on the way
            if (had.values.sum() < x.size) return true
            over = true }
        val ok = try { os.close(); Saver.finish(c, u); true } catch (_: Exception) { Saver.drop(c, u); false }
        if (ok) { x.uri = u; x.done = x.size; x.state = "ok"; Shelf.add(c, x) } else x.state = "fail"
        ended(ok); Hub.changed(); return ok
    }
    fun drop() {
        synchronized(this) { if (over) return; over = true }
        try { os.close() } catch (_: Exception) {}; Saver.drop(c, u); x.state = "fail"; ended(false); Hub.changed()
    }
}
