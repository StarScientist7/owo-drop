package com.owo.drop

// FILES IN HAND (STAR, 2026-12-31): whatever you picked or shared to DROP stays with you until it lands on someone or you
// tap ✕. Back, Stop, a lost network or Android closing DROP must never cost you your selection.
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object Hand {
    private const val KEEP = 24 * 3600_000L      // yesterday's files would only surprise you
    @Volatile var uris: List<Uri> = emptyList(); private set
    @Volatile var note = ""; private set
    /** shared files Android no longer lets us read (their app took them back): said once, plainly */
    @Volatile var lost = 0
    @Volatile private var ready = CountDownLatch(0)
    private var loaded = false
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "hand") }
    val empty get() = uris.isEmpty() && note.isEmpty()

    /** a new selection takes the place of the old one: yesterday's picture must never tag along to somebody else */
    fun take(c: Context, us: List<Uri>, text: String = "", shared: Boolean = false) {
        if (us == uris && text == note && !shared) return
        loaded = true; uris = us; note = text; lost = 0
        val app = c.applicationContext; val l = CountDownLatch(1); ready = l
        if (shared) us.forEach { Hub.known.remove(it) }      // the same photo, edited since: ask for its size again
        io.execute { try { if (shared) check(app, us); save(app) } catch (_: Exception) {} finally { l.countDown() } }
    }
    fun clear(c: Context) { if (empty) return; uris = emptyList(); note = ""; val app = c.applicationContext; io.execute { save(app) } }
    /** this one is theirs now */
    fun landed(c: Context, u: Uri) { if (note.isNotEmpty() && u.scheme == "file" && u.path?.startsWith(File(c.cacheDir, "note").path) == true) return clear(c)
        if (u in uris || uris.any { Hub.known[it]?.uri == u }) { uris = uris.filter { it != u && Hub.known[it]?.uri != u }; val app = c.applicationContext; io.execute { save(app) } } }

    /** background threads only: shared files are still being measured */
    fun settle() { if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) ready.await(120, TimeUnit.SECONDS) }

    /** Some apps say a wrong size, or none. The real one is asked for here, or the file would arrive empty (LocalSend #3574) */
    private fun check(c: Context, us: List<Uri>) {
        val old = File(c.cacheDir, "hand"); if (Hub.mode == "" && !Lan.busy()) old.deleteRecursively()      // copies of an earlier share, unless they are still flying
        val spool = File(old, System.currentTimeMillis().toString())
        us.forEachIndexed { i, u -> if (u !in uris) return@forEachIndexed      // dropped with ✕, or a newer share came
            val it = Server(c, {}, {}).describe1(u)
            val real = try { c.contentResolver.openFileDescriptor(u, "r")?.use { p -> p.statSize } ?: -1L } catch (_: Exception) { -1L }
            if (real > 0) Hub.known[u] = it.copy(size = real)
            else if (it.size <= 0) try {      // a stream with no size: keep a copy we can measure and send
                val f = File(File(spool, "$i").apply { mkdirs() }, Saver.clean(it.name).ifBlank { "file" })
                val n = c.contentResolver.openInputStream(u)?.use { s -> f.outputStream().use { o -> s.copyTo(o, 256 * 1024) } } ?: -1L
                if (n > 0) Hub.known[u] = Hub.Item(Uri.fromFile(f), it.name, n, it.mime) else f.delete()
            } catch (_: Exception) {} }
    }

    private fun file(c: Context) = File(c.filesDir, "hand.json")
    private fun save(c: Context) { val us = uris; val t = note
        if (us.isEmpty() && t.isEmpty()) { file(c).delete(); return }
        val a = JSONArray(); Server(c, {}, {}).describe(us, wait = false).forEachIndexed { i, it -> a.put(JSONObject().put("k", us[i].toString()).put("u", it.uri.toString()).put("n", it.name).put("s", it.size).put("m", it.mime)) }
        val tmp = File(c.filesDir, "hand.tmp"); tmp.writeText(JSONObject().put("at", System.currentTimeMillis()).put("note", t).put("files", a).toString()); tmp.renameTo(file(c)) }

    /** once per start: what was in hand when DROP was closed. Files that can't be read any more are left out and counted in [lost] */
    fun load(c: Context, then: () -> Unit) { if (loaded) return; loaded = true
        val app = c.applicationContext
        io.execute { try {
            val j = JSONObject(file(app).readText())
            if (System.currentTimeMillis() - j.optLong("at") > KEEP) { file(app).delete(); return@execute }
            val a = j.getJSONArray("files"); val ok = ArrayList<Uri>()
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); val k = Uri.parse(o.getString("k")); val u = Uri.parse(o.getString("u"))
                if (readable(app, u)) { ok += k; Hub.known[k] = Hub.Item(u, o.getString("n"), o.getLong("s"), o.getString("m")) } }
            if (!empty) return@execute      // something newer is already in hand
            uris = ok; note = j.optString("note"); lost = a.length() - ok.size
            if (!empty || lost > 0) then()
        } catch (_: Exception) {} } }
    /** the screen was closed: files another app lent us may have gone back with it */
    fun recheck(c: Context, then: () -> Unit) { val us = uris; if (us.isEmpty()) return; val app = c.applicationContext
        io.execute { val ok = us.filter { readable(app, Hub.known[it]?.uri ?: it) }
            if (ok.size < us.size && uris == us) { uris = ok; lost = us.size - ok.size; save(app); then() } } }
    private fun readable(c: Context, u: Uri) = try { c.contentResolver.openFileDescriptor(u, "r")?.use { true } ?: false } catch (_: Exception) { false }

    /** the service doing the work borrows the files too: closing the app halfway must not take them away from it */
    fun lend(i: Intent): Intent { val us = uris.filter { it.scheme == "content" }
        if (us.isEmpty() || us.size > 500) return i        // shortcut: a longer list doesn't fit in one Android message; photos DROP may read by itself don't need this
        i.clipData = ClipData.newRawUri("files", us[0]).apply { us.drop(1).forEach { addItem(ClipData.Item(it)) } }
        return i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    /** starts [i] with the files lent to it, or without when an app forbids passing them on */
    fun start(c: Context, i: Intent) { try { c.startForegroundService(lend(Intent(i))) } catch (_: SecurityException) { c.startForegroundService(i) } }

    /** what another app shared: files however they are packed, or words. Never DROP's own private files (a bad app could ask for them by path) */
    fun shared(c: Context, i: Intent): Pair<List<Uri>, String>? {
        if (i.action != Intent.ACTION_SEND && i.action != Intent.ACTION_SEND_MULTIPLE) return null
        val out = LinkedHashSet<Uri>()
        try { @Suppress("DEPRECATION") when (val s = i.extras?.get(Intent.EXTRA_STREAM)) { is Uri -> out += s; is List<*> -> out += s.filterIsInstance<Uri>() } } catch (_: Exception) {}
        i.clipData?.let { cd -> for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { out += it } }
        val mine = listOfNotNull(c.dataDir, c.getExternalFilesDir(null)).map { it.canonicalPath }
        val ok = out.filter { u -> u.scheme == "content" || u.scheme == "file" && u.path?.let { p -> File(p).canonicalPath.let { x -> mine.none { x.startsWith(it) } } } == true }
        val words = if (ok.isEmpty()) try { i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim() } catch (_: Exception) { null }.orEmpty() else ""
        return ok to words }

    /** words as a little file, for phones and browsers that can't take a note */
    fun noteFile(c: Context, t: String): Uri { val d = File(c.cacheDir, "note").apply { mkdirs() }
        val link = Regex("https?://\\S+").matches(t.trim()); return Uri.fromFile(File(d, if (link) "Link.txt" else "Note.txt").apply { writeText(t) }) }
}
