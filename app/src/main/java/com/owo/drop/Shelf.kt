package com.owo.drop

// HISTORY (Round 3, 2026-12-29; grew out of the Caught shelf, DROP feature #4): every file this phone caught AND sent, by who and when.
// "Where did my files go?" is the rivals' top complaint. All/Caught/Sent, kinds, search; tap opens, apps get Install,
// tick + "Drop N ›" sends them on. A deleted file keeps its line, greyed. The list lives on this phone only and can be cleared.
// After a reinstall Android hides the old files from DROP, so "Folder ›" at the top stays as the way in.
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Shelf {
    /** from = the other side: who dropped it to me, or (out) who I dropped it to */
    class Item(val uri: Uri, val name: String, val size: Long, val mime: String, val from: String, val t: Long, val out: Boolean = false)
    private const val MAX = 5000
    @Volatile private var mem: List<Item>? = null                 // read once, then kept: a big folder adds a thousand lines in a row
    private var owed = false
    private val pen = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "history").apply { isDaemon = true } }
    private fun f(c: android.content.Context) = File(c.filesDir, "shelf.json")
    fun any(c: android.content.Context) = mem?.isNotEmpty() ?: f(c).exists()        // Home asks this on the main thread: never wait for the list to be read
    @Synchronized fun all(c: android.content.Context): List<Item> = mem ?: (try {
        val a = JSONArray(f(c).readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { Item(Uri.parse(it.getString("u")), it.optString("n"), it.optLong("b"), it.optString("m"), it.optString("f").ifBlank { "Someone" }, it.optLong("t"), it.optInt("o") == 1) }
    } catch (_: Exception) { emptyList() }).also { mem = it }
    private fun put(c: android.content.Context, i: Item) { try {
        val app = c.applicationContext
        synchronized(this) {
            // resumed or fetched twice in a row: still one line
            mem = (listOf(i) + all(app).filterNot { it.uri == i.uri && it.out == i.out && (!i.out || it.from == i.from && i.t - it.t < 600_000) }).take(MAX)
            if (owed) return; owed = true }
        pen.schedule({ save(app) }, 700, TimeUnit.MILLISECONDS)        // once per burst, not once per file
    } catch (_: Exception) {} }
    private fun save(c: android.content.Context) { try {
        val l = synchronized(this) { owed = false; mem } ?: return
        if (l.isEmpty()) { f(c).delete(); return }
        val a = JSONArray(); l.forEach { a.put(JSONObject().put("u", it.uri.toString()).put("n", it.name).put("b", it.size).put("m", it.mime).put("f", it.from).put("t", it.t).apply { if (it.out) put("o", 1) }) }
        val tmp = File(c.filesDir, "shelf.tmp"); tmp.writeText(a.toString()); tmp.renameTo(f(c))      // whole or not at all: a kill halfway can't eat the list
    } catch (_: Exception) {} }
    /** a caught file finished landing */
    fun add(c: android.content.Context, x: Hub.Xfer) { val u = x.uri ?: return; put(c, Item(u, x.name, x.size, x.mime, x.peer.ifBlank { "Someone" }, System.currentTimeMillis())) }
    /** a file I dropped arrived in full */
    fun sent(c: android.content.Context, i: Hub.Item, to: String) { Hand.landed(c, i.uri); put(c, Item(i.uri, i.name, i.size, i.mime, to.ifBlank { "Someone" }, System.currentTimeMillis(), true)) }
    /** forgets the list. The files themselves stay where they are */
    fun clear(c: android.content.Context) { val app = c.applicationContext; synchronized(this) { mem = emptyList() }; pen.execute { f(app).delete() }; Stats.forget(app) }
    fun kind(i: Item) = when {
        i.name.endsWith(".apk", true) -> "Apps"
        i.mime.startsWith("image/") -> "Photos"
        i.mime.startsWith("video/") -> "Videos"
        i.mime.startsWith("audio/") -> "Music"
        else -> "Files"
    }
    /** the newest batch in a few words, for Home: "3 photos to Bright" */
    fun line(c: android.content.Context): String { val l = all(c); val z = l.firstOrNull() ?: return ""
        val b = l.takeWhile { it.from == z.from && it.out == z.out && z.t - it.t < 600_000 }; val k = b.map { kind(it) }.distinct().singleOrNull()
        val n = if (k == "Apps") b.distinctBy { app(it) }.size else b.size
        val what = if (n == 1) short(z) else "$n " + when (k) { "Apps" -> "apps"; "Photos" -> "photos"; "Videos" -> "videos"; "Music" -> "songs"; else -> "files" }
        return what + (if (z.out) " to " else " from ") + z.from }
    /** an app's parts ("WhatsApp+config.arm64.apk") share this name */
    fun app(i: Item) = i.name.substringBefore('+').removeSuffix(".apk")
    /** one line on screen: a file, or an app with all its parts */
    fun key(i: Item) = if (kind(i) == "Apps") "${app(i)}|${i.from}|${i.out}|${i.t / 600_000}" else null
    fun short(i: Item) = if (kind(i) == "Apps") app(i) else i.name.substringAfterLast('/')
}

/** A little coloured chip saying what kind of file it is */
private const val PEACH = 0xFFCB6E4B.toInt()      // DROP's own sunset, for everything else. Same colours in index.html (TINT)
fun kindOf(mime: String?, name: String): Pair<String, Int> {
    val m = mime ?: ""; val e = name.substringAfterLast('.', "").lowercase()
    return when {
        m.startsWith("image") || e in setOf("jpg", "jpeg", "png", "webp", "heic", "gif") || name.endsWith(" photos") || name.endsWith(" party pics") -> "PIC" to 0xFF3D8BD9.toInt()
        name.endsWith(" videos") -> "VID" to 0xFFD9541A.toInt()
        name.endsWith(" songs") -> "MP3" to 0xFF8B5CF6.toInt()
        m.startsWith("video") || e in setOf("mp4", "mkv", "mov", "3gp", "webm", "avi") -> "VID" to 0xFFD9541A.toInt()
        m.startsWith("audio") || e in setOf("mp3", "m4a", "aac", "ogg", "wav", "flac", "opus") -> "MP3" to 0xFF8B5CF6.toInt()
        e == "apk" || m == "application/vnd.android.package-archive" -> "APP" to 0xFF2F9E6A.toInt()
        e == "zip" || e == "rar" || e == "7z" -> "ZIP" to 0xFFB97E3C.toInt()
        name.endsWith(" files") -> "ALL" to PEACH
        e.isNotEmpty() && e.length <= 4 -> e.uppercase() to when (e) {      // the colours people know from their office apps
            "pdf" -> 0xFFD0383B.toInt()
            "doc", "docx", "odt", "rtf", "txt", "md" -> 0xFF2456A6.toInt()
            "xls", "xlsx", "ods", "csv" -> 0xFF1E7F4F.toInt()
            "ppt", "pptx", "odp" -> 0xFFC77700.toInt()
            else -> PEACH }
        else -> "FILE" to PEACH
    }
}

class ShelfView(private val a: Activity, private val install: (List<Hub.Xfer>) -> Unit, private val passOn: (List<Uri>) -> Unit, private val askClear: (() -> Unit) -> Unit, private val onClose: () -> Unit, private val openFolder: () -> Unit) {
    companion object {
        private val minis = object : android.util.LruCache<Uri, android.graphics.Bitmap>(16 shl 20) { override fun sizeOf(k: Uri, v: android.graphics.Bitmap) = v.byteCount }
        private val io = Executors.newFixedThreadPool(2) { r -> Thread(r, "history-pics").apply { priority = Thread.MIN_PRIORITY } }
    }
    private class Group(val from: String, val out: Boolean, val day: Long, val t: Long) { var n = 0; var bytes = 0L }
    private class Line(val i: Shelf.Item, val parts: MutableList<Shelf.Item>)
    private val dlg = android.app.Dialog(a, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
    fun close() = dlg.dismiss()
    private var items: List<Shelf.Item>? = null
    private var way = "All"; private var tab = "All"; private var q = ""
    private val ticked = LinkedHashSet<Uri>()
    private val state = ConcurrentHashMap<Uri, Boolean>()       // can it still be opened? looked up only for lines on screen
    private var rows: List<Any> = emptyList()
    private lateinit var wipe: View; private lateinit var chips: LinearLayout; private lateinit var ways: LinearLayout; private lateinit var bar: TextView; private lateinit var note: TextView; private lateinit var list: ListView
    private fun dpi(v: Int) = a.dpi(v)
    private fun text(s: String, sp: Float, color: Int, tf: android.graphics.Typeface? = null) = TextView(a).apply { text = s; textSize = sp; setTextColor(color); typeface = tf ?: MED }
    private fun mb(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else if (b >= 1L shl 20) "%.1f MB".format(b / 1048576.0) else "${maxOf(1, b / 1024)} KB"
    private fun toast(s: String) = android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_LONG).show()

    fun show() {
        paint(); dlg.setOnDismissListener { onClose() }; dlg.show()
        io.execute { val l = Shelf.all(a); a.runOnUiThread { items = l; if (dlg.isShowing) fill() } }
    }
    /** day turned to night (or back) while it was open */
    fun repaint() { if (dlg.isShowing) paint() }

    private fun paint() {
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.sky); setPadding(dpi(18), dpi(36), dpi(18), dpi(12)) }
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("History", 24f, Pal.navy, HEAD), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(text("Folder ›", 14f, Pal.navy, HEAD).apply { background = a.round(Pal.glass, 99f, Pal.edge, 1f); setPadding(dpi(14), dpi(7), dpi(14), dpi(7)); contentDescription = "Open the OWO DROP folder"; setOnClickListener { openFolder() } }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(6) })
        head.addView(text("✕", 22f, Pal.navy, HEAD).apply { setPadding(dpi(12), dpi(4), dpi(4), dpi(4)); contentDescription = "Close"; setOnClickListener { dlg.dismiss() } })
        root.addView(head)
        ways = LinearLayout(a).apply { background = a.round(Pal.glass, 99f, Pal.edge, 1f); setPadding(dpi(4), dpi(4), dpi(4), dpi(4)) }
        root.addView(ways, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(12) })
        root.addView(EditText(a).apply {
            hint = "Search files or names"; textSize = 15f; setSingleLine(); setTextColor(Pal.navy); setHintTextColor(Pal.ink2); setText(q)
            background = a.round(Pal.white, 18f, Pal.edge, 1f); setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
            addTextChangedListener(object : TextWatcher { override fun afterTextChanged(s: Editable?) { q = s?.toString()?.trim() ?: ""; fill() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}; override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {} })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
        chips = LinearLayout(a)
        root.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
        note = text("", 14.5f, Pal.ink2).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f); setPadding(dpi(16), dpi(50), dpi(16), 0) }
        list = LongList(a).apply { divider = null; selector = android.graphics.drawable.ColorDrawable(0); isVerticalScrollBarEnabled = true
            addFooterView(LinearLayout(a).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(12))
                addView(text("Clear history", 13.5f, Pal.ink2, HEAD).apply { setPadding(dpi(10), dpi(8), dpi(10), dpi(8)); setOnClickListener { askClear { Shelf.clear(a); ticked.clear(); items = emptyList(); fill() } } }.also { wipe = it }) }, null, false)
            adapter = ad }
        root.addView(FrameLayout(a).apply { addView(list, FrameLayout.LayoutParams(-1, -1)); addView(note, FrameLayout.LayoutParams(-1, -2)) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dpi(4) })
        bar = text("", 16f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER; background = a.round(Pal.dropCard, 99f); setPadding(0, dpi(14), 0, dpi(14))
            setOnClickListener { val l = ticked.toList(); if (l.isNotEmpty()) {
                // an app from this phone is "base.apk" on disk: give it its real name back, or that is what they'd catch
                items?.forEach { if (it.uri.scheme == "file" && it.uri in ticked) Hub.named.putIfAbsent(it.uri, it.name to it.mime) }
                dlg.dismiss(); passOn(l) } } }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(8) })
        root.clearNav(); dlg.setContentView(root)
        dlg.window?.wearSky()
        fill()
    }

    private fun dayOf(t: Long) = (t + java.util.TimeZone.getDefault().getOffset(t)) / 86_400_000
    private fun dayName(d: Long, t: Long): String { val now = System.currentTimeMillis(); val ago = dayOf(now) - d
        return if (ago == 0L) "Today" else if (ago == 1L) "Yesterday" else java.text.SimpleDateFormat(if (ago in 0..300) "EEE d MMM" else "d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(t)) }

    private fun fill() {
        val all = items
        ways.removeAllViews()
        for (w in listOf("All", "Caught", "Sent")) ways.addView(text(w, 14.5f, if (w == way) Pal.WHITE else Pal.navy, HEAD).apply { gravity = Gravity.CENTER; setPadding(0, dpi(8), 0, dpi(8)); isSelected = w == way
            if (w == way) background = a.round(Pal.dropCard, 99f); setOnClickListener { way = w; tab = "All"; fill(); list.setSelection(0) } }, LinearLayout.LayoutParams(0, -2, 1f))
        val mine = all?.filter { way == "All" || it.out == (way == "Sent") } ?: emptyList()
        chips.removeAllViews(); val counts = mine.groupingBy { Shelf.kind(it) }.eachCount().toMutableMap(); if ("Apps" in counts) counts["Apps"] = mine.mapNotNullTo(HashSet()) { Shelf.key(it) }.size
        if (counts.size > 1) for (k in listOf("All", "Apps", "Photos", "Videos", "Music", "Files")) {
            val n = counts[k] ?: 0; if (k != "All" && n == 0) continue
            chips.addView(text(if (k == "All") k else "$k $n", 13f, if (k == tab) Pal.WHITE else Pal.navy, HEAD).apply { isSelected = k == tab
                background = if (k == tab) a.round(Pal.RUST, 99f) else a.round(Pal.white, 99f, Pal.edge, 1f); setPadding(dpi(12), dpi(7), dpi(12), dpi(7))
                setOnClickListener { tab = k; fill(); list.setSelection(0) } }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(6) })
        } else tab = "All"
        val out = ArrayList<Any>(); var g: Group? = null; val seen = HashMap<String, Line>()
        for (i in mine) {
            if (tab != "All" && Shelf.kind(i) != tab || q.isNotEmpty() && !i.name.contains(q, true) && !i.from.contains(q, true)) continue
            val d = dayOf(i.t)
            if (g == null || g.from != i.from || g.out != i.out || g.day != d) { g = Group(i.from, i.out, d, i.t); out += g }
            g.bytes += i.size.coerceAtLeast(0)
            val key = Shelf.key(i)
            if (key != null) {      // one line per app, its parts together
                val l = seen[key]; if (l != null) { l.parts += i; continue }
                g.n++; out += Line(i, arrayListOf(i)).also { seen[key] = it } }
            else { g.n++; out += Line(i, arrayListOf(i)) }
        }
        rows = out; ad.notifyDataSetChanged()
        note.visibility = if (out.isEmpty()) View.VISIBLE else View.GONE; list.visibility = if (all == null) View.INVISIBLE else View.VISIBLE; wipe.visibility = if (all.isNullOrEmpty()) View.GONE else View.VISIBLE
        note.text = if (all == null) "Looking…" else if (all.isEmpty()) "Nothing here yet. Whatever you catch or drop shows up here, sorted by who." else if (mine.isEmpty()) (if (way == "Sent") "Nothing sent yet. OWO's cargo bay is empty and he's bored." else "Nothing caught yet. Tap Catch and get a friend to drop you something.") else "Nothing matches."
        barText()
    }
    private fun barText() { bar.text = if (ticked.isEmpty()) "Tick files to drop them again" else "Drop ${ticked.size} ›"; bar.alpha = if (ticked.isEmpty()) 0.5f else 1f }

    private val ad = object : BaseAdapter() {
        override fun getCount() = rows.size; override fun getItem(i: Int) = rows[i]; override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2; override fun getItemViewType(i: Int) = if (rows[i] is Group) 0 else 1
        override fun isEnabled(i: Int) = false
        override fun getView(i: Int, v: View?, p: ViewGroup?): View = when (val r = rows[i]) { is Group -> ((v as? Head) ?: Head()).apply { set(r) }; else -> ((v as? Card) ?: Card()).apply { set(r as Line) } }
    }
    private inner class Head : LinearLayout(a) {
        private val who = text("", 13f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }; private val sum = text("", 12f, Pal.ink2)
        private val inn = Icon(a, "down", Pal.green, 15); private val outt = Icon(a, "up", Pal.rust, 15)
        init { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(4), dpi(16), dpi(4), dpi(6)); addView(inn); addView(outt); addView(who, LayoutParams(0, -2, 1f).apply { marginStart = dpi(6); marginEnd = dpi(8) }); addView(sum) }
        fun set(g: Group) { inn.visibility = if (g.out) GONE else VISIBLE; outt.visibility = if (g.out) VISIBLE else GONE
            who.text = "${if (g.out) "To" else "From"} ${g.from} · ${dayName(g.day, g.t)}"; sum.text = "${g.n} ${if (g.n == 1) "file" else "files"} · ${mb(g.bytes)}" }
    }
    private inner class Card : LinearLayout(a) {
        private var art: android.graphics.Bitmap? = null           // its picture, already faded for the tile
        private val badge = View(a)
        private val name = text("", 15f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }; private val sub = text("", 12f, Pal.ink2)
        private val inst = text("Install", 13.5f, Pal.WHITE, HEAD).apply { background = a.round(Pal.dropCard, 99f); setPadding(dpi(14), dpi(7), dpi(14), dpi(7)) }
        private val tick = text("", 14f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER }
        private val box = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; background = a.round(Pal.white, 18f, Pal.edge, 1f); setPadding(dpi(10), 0, 0, 0); clipToOutline = true }
        private var line: Line? = null
        private lateinit var hit: View
        init {
            setPadding(0, 0, 0, dpi(6)); addView(box, LayoutParams(-1, -2))
            box.addView(FrameLayout(a).apply { addView(badge, FrameLayout.LayoutParams(-1, -1)) }, LayoutParams(dpi(46), dpi(46)).apply { topMargin = dpi(7); bottomMargin = dpi(7) })
            box.addView(LinearLayout(a).apply { orientation = VERTICAL; setPadding(dpi(12), 0, dpi(6), 0); addView(name); addView(sub) }, LayoutParams(0, -2, 1f))
            box.addView(inst); box.addView(FrameLayout(a).apply { addView(tick, FrameLayout.LayoutParams(dpi(24), dpi(24), Gravity.CENTER)); setOnClickListener { flip() } }.also { hit = it }, LayoutParams(dpi(54), -1))        // the whole right end of the card ticks: a near miss must not open the file
            inst.setOnClickListener { open() }; box.setOnClickListener { open() }
        }
        fun set(l: Line) {
            val same = line?.i?.uri == l.i.uri && line?.parts?.size == l.parts.size; line = l; val i = l.i; val k = Shelf.kind(i); val title = Shelf.short(i)
            name.text = title; box.contentDescription = "Open $title"; inst.visibility = if (k == "Apps" && !i.out && state[i.uri] != false) VISIBLE else GONE
            val (b, tint) = kindOf(i.mime, i.name); badge.background = FileTile.Sign(a, b, tint)
            val seen = k == "Photos" || k == "Videos" || k == "Music"
            val hitPic = if (seen) minis.get(i.uri) else null
            art = hitPic ?: if (same) art else null; marks()
            if (state.containsKey(i.uri) && (hitPic != null || !seen || state[i.uri] == false || same)) return
            io.execute { if (line !== l || !dlg.isShowing) return@execute                              // already scrolled past
                val ok = state.getOrPut(i.uri) { try { a.contentResolver.openFileDescriptor(i.uri, "r")!!.close(); true } catch (_: Exception) { false } }
                val pic = if (ok && seen) (minis.get(i.uri) ?: Thumbs.local(a, i.uri, i.mime, 320)?.let { FileTile.fade(it, dpi(176), dpi(60)) }?.also { minis.put(i.uri, it) }) else null
                a.runOnUiThread { if (line === l) { if (pic != null) art = pic; marks(); if (!ok) inst.visibility = GONE } } }
        }
        private fun marks() { val l = line ?: return; val gone = state[l.i.uri] == false; val on = l.parts.all { it.uri in ticked }
            sub.text = mb(l.parts.sumOf { it.size }) + (if (l.parts.size > 1) " · ${l.parts.size} parts" else "") + if (gone) (if (l.i.out) " · can't open it from here" else " · no longer on this phone") else ""
            box.background = FileTile.dress(a, art ?: FileTile.glow(l.i.mime, l.i.name, dpi(176), dpi(60)), Pal.white, Pal.edge, 18f)
            alpha = if (gone) 0.55f else 1f; hit.visibility = if (gone) INVISIBLE else VISIBLE
            tick.text = if (on) "✓" else ""; tick.background = if (on) a.round(Pal.RUST, 99f) else if (art != null) a.round(0x4014324A, 99f, Pal.WHITE, 1.8f) else a.round(Color.TRANSPARENT, 99f, Pal.ink2, 1.5f); hit.contentDescription = (if (on) "Untick " else "Tick ") + name.text }
        private fun flip() { val l = line ?: return; if (l.parts.all { it.uri in ticked }) l.parts.forEach { ticked.remove(it.uri) } else l.parts.forEach { ticked.add(it.uri) }; ad.notifyDataSetChanged(); barText() }
        private fun open() { val l = line ?: return; val i = l.i
            if (state[i.uri] == false) { toast(if (i.out) "Android only lent DROP this one for the drop, or it's been deleted. Look in your Gallery or Files." else "This one was deleted or moved after it landed."); return }
            if (Shelf.kind(i) == "Apps") { if (i.out) { toast("That's an app from this phone. It's already here 😄"); return }
                dlg.dismiss(); install(l.parts.map { p -> Hub.Xfer(p.name, p.size, p.from, true).apply { uri = p.uri; mime = p.mime; state = "ok"; done = p.size } }); return }
            try { a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(i.uri, i.mime.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            catch (_: android.content.ActivityNotFoundException) { toast("No app here opens that kind of file") }
            catch (_: Exception) { toast("Android won't let another app open this one from here. Look in your Gallery or Files.") } }
    }
}
