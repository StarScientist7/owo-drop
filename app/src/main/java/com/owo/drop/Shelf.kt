package com.owo.drop

// CAUGHT SHELF (STAR, 2026-12-23; DROP feature #4): every file this phone caught, by who sent it and when.
// Fixes rivals' top complaint "where did my files go?". Chips Apps/Photos/Videos/Music/Files + search; tap opens,
// apps get Install, tick + "Pass it on ›" sends them on. Files deleted elsewhere quietly leave the shelf.
// After a reinstall Android hides the old files from DROP, so "Open the OWO DROP folder" stays as the way in.
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

object Shelf {
    class Item(val uri: Uri, val name: String, val size: Long, val mime: String, val from: String, val t: Long)
    private const val MAX = 3000
    private fun f(c: android.content.Context) = File(c.filesDir, "shelf.json")
    @Synchronized fun all(c: android.content.Context): List<Item> = try {
        val a = JSONArray(f(c).readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { Item(Uri.parse(it.getString("u")), it.optString("n"), it.optLong("b"), it.optString("m"), it.optString("f"), it.optLong("t")) }
    } catch (_: Exception) { emptyList() }
    @Synchronized private fun save(c: android.content.Context, l: List<Item>) {
        val a = JSONArray(); l.take(MAX).forEach { a.put(JSONObject().put("u", it.uri.toString()).put("n", it.name).put("b", it.size).put("m", it.mime).put("f", it.from).put("t", it.t)) }
        f(c).writeText(a.toString())
    }
    /** a caught file finished landing */
    fun add(c: android.content.Context, x: Hub.Xfer) {
        val u = x.uri ?: return
        try { synchronized(this) { save(c, listOf(Item(u, x.name, x.size, x.mime, x.peer.ifBlank { "Someone" }, System.currentTimeMillis())) + all(c).filter { it.uri != u }) } } catch (_: Exception) {}
    }
    /** files deleted in the gallery or Files app leave the shelf */
    fun prune(c: android.content.Context): List<Item> {
        val l = all(c)
        val keep = l.filter { i -> try { c.contentResolver.openFileDescriptor(i.uri, "r")?.close(); true } catch (_: SecurityException) { false } catch (_: Exception) { false } }
        if (keep.size != l.size) save(c, keep)
        return keep
    }
    fun kind(i: Item) = when {
        i.name.endsWith(".apk", true) -> "Apps"
        i.mime.startsWith("image/") -> "Photos"
        i.mime.startsWith("video/") -> "Videos"
        i.mime.startsWith("audio/") -> "Music"
        else -> "Files"
    }
}

class ShelfView(private val a: Activity, private val install: (List<Hub.Xfer>) -> Unit, private val passOn: (List<Uri>) -> Unit, private val openFolder: () -> Unit) {
    private val dlg = android.app.Dialog(a, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
    private var items: List<Shelf.Item>? = null
    private var tab = "All"; private var q = ""
    private val ticked = LinkedHashSet<Uri>()
    private lateinit var list: LinearLayout; private lateinit var chips: LinearLayout; private lateinit var bar: TextView
    private fun dpi(v: Int) = a.dpi(v)
    private fun text(s: String, sp: Float, color: Int, tf: android.graphics.Typeface? = null) = TextView(a).apply { text = s; textSize = sp; setTextColor(color); typeface = tf ?: MED }
    private fun mb(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else if (b >= 1L shl 20) "%.1f MB".format(b / 1048576.0) else "${maxOf(1, b / 1024)} KB"
    private val listen: () -> Unit = { a.runOnUiThread { if (dlg.isShowing && ::list.isInitialized) fill() } }   // thumbnails arriving

    fun show() {
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.sky); setPadding(dpi(18), dpi(36), dpi(18), dpi(12)) }
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("Caught ✋", 24f, Pal.navy, HEAD), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(text("✕", 22f, Pal.navy, HEAD).apply { setPadding(dpi(12), dpi(4), dpi(4), dpi(4)); contentDescription = "Close"; setOnClickListener { dlg.dismiss() } })
        root.addView(head)
        root.addView(EditText(a).apply {
            hint = "Search caught files"; textSize = 15f; setSingleLine(); setTextColor(Pal.navy); setHintTextColor(Pal.ink2)
            background = a.round(Pal.white, 18f, Pal.edge, 1f); setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
            addTextChangedListener(object : TextWatcher { override fun afterTextChanged(s: Editable?) { q = s?.toString()?.trim() ?: ""; fill() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}; override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {} })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
        chips = LinearLayout(a)
        root.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
        list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        root.addView(android.widget.ScrollView(a).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dpi(8) })
        bar = text("", 16f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER; background = a.round(Pal.dropCard, 99f); setPadding(0, dpi(14), 0, dpi(14))
            setOnClickListener { val l = ticked.toList(); if (l.isNotEmpty()) { dlg.dismiss(); passOn(l) } } }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(8) })
        dlg.setContentView(root); dlg.setOnDismissListener { Hub.unlisten(listen) }; Hub.listen(listen)
        fill(); dlg.show()
        thread { val l = Shelf.prune(a); a.runOnUiThread { items = l; if (dlg.isShowing) fill() } }
    }

    private fun fill() {
        val all = items
        chips.removeAllViews()
        listOf("All", "Apps", "Photos", "Videos", "Music", "Files").forEach { k ->
            val n = all?.count { k == "All" || Shelf.kind(it) == k } ?: 0
            if (k != "All" && n == 0) return@forEach
            chips.addView(text(if (k == "All") k else "$k $n", 14f, if (k == tab) Pal.WHITE else Pal.navy, HEAD).apply {
                background = if (k == tab) a.round(Pal.navy, 99f) else a.round(Pal.white, 99f, Pal.edge, 1f); setPadding(dpi(14), dpi(7), dpi(14), dpi(7))
                setOnClickListener { tab = k; fill() } }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8) })
        }
        list.removeAllViews()
        if (all == null) { list.addView(text("Looking…", 14f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(30), 0, 0) }); bar(); return }
        val shown = all.filter { (tab == "All" || Shelf.kind(it) == tab) && (q.isEmpty() || it.name.contains(q, true) || it.from.contains(q, true)) }
        if (shown.isEmpty()) {
            list.addView(text(if (all.isEmpty()) "Nothing caught yet. When someone drops to you, it all lands here, sorted by who sent it." else "Nothing matches.", 14.5f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(dpi(10), dpi(30), dpi(10), dpi(10)) })
        }
        // apps: one row per app (split parts together)
        val apps = shown.filter { Shelf.kind(it) == "Apps" }.groupBy { it.name.substringBefore('+').removeSuffix(".apk") + "|" + it.from + "|" + it.t / 600_000 }
        val seenApp = HashSet<String>()
        val fmt = java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault())
        var lastHead = ""
        shown.take(400).forEach { i ->
            val h = "${i.from} · ${fmt.format(java.util.Date(i.t))}"
            if (h != lastHead) { lastHead = h; list.addView(text(h.uppercase(), 11f, Pal.ink2, MED).apply { letterSpacing = 0.1f; setPadding(dpi(4), dpi(16), 0, dpi(4)) }) }
            var parts: List<Shelf.Item> = listOf(i)
            if (Shelf.kind(i) == "Apps") { val key = i.name.substringBefore('+').removeSuffix(".apk") + "|" + i.from + "|" + i.t / 600_000
                if (!seenApp.add(key)) return@forEach; parts = apps[key] ?: parts }
            list.addView(row(i, parts), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(6) })
        }
        list.addView(text("Open the OWO DROP folder ›", 14f, Pal.rust, MED).apply { gravity = Gravity.CENTER; setPadding(0, dpi(18), 0, dpi(12)); setOnClickListener { openFolder() } })
        bar()
    }
    private fun bar() { bar.text = if (ticked.isEmpty()) "Tick files to pass them on" else "Pass ${ticked.size} on ›"; bar.alpha = if (ticked.isEmpty()) 0.5f else 1f }

    private fun row(i: Shelf.Item, parts: List<Shelf.Item>) = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; background = a.round(Pal.white, 18f, Pal.edge, 1f); setPadding(dpi(10), dpi(8), dpi(8), dpi(8))
        val k = Shelf.kind(i)
        val img = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = a.round(Pal.paleBlue, 12f); clipToOutline = true }
        val bm = if (k == "Photos" || k == "Videos") Thumbs.get("shelf:" + i.uri) { Thumbs.local(a, i.uri, i.mime) } else null
        if (bm != null) img.setImageBitmap(bm)
        addView(if (bm != null) img else text(when (k) { "Apps" -> "📦"; "Music" -> "🎵"; "Videos" -> "🎬"; "Photos" -> "🖼"; else -> "📄" }, 22f, Pal.navy).apply { gravity = Gravity.CENTER; background = a.round(Pal.paleBlue, 12f) }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
        val name = if (k == "Apps") i.name.substringBefore('+').removeSuffix(".apk") else i.name.substringAfterLast('/')
        addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(12), 0, dpi(6), 0)
            addView(text(name, 15f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
            addView(text(mb(parts.sumOf { it.size }) + if (parts.size > 1) " · ${parts.size} parts" else "", 12f, Pal.ink2)) }, LinearLayout.LayoutParams(0, -2, 1f))
        if (k == "Apps") addView(text("Install", 13.5f, Pal.WHITE, HEAD).apply { background = a.round(Pal.dropCard, 99f); setPadding(dpi(14), dpi(7), dpi(14), dpi(7))
            setOnClickListener { dlg.dismiss(); install(parts.map { p -> Hub.Xfer(p.name, p.size, p.from, true).apply { uri = p.uri; mime = p.mime; state = "ok"; done = p.size } }) } },
            LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(6) })
        val on = parts.all { it.uri in ticked }
        addView(text(if (on) "✓" else "◯", 20f, if (on) Pal.dropCard else Pal.ink2, HEAD).apply { setPadding(dpi(8), dpi(4), dpi(6), dpi(4)); contentDescription = if (on) "Untick $name" else "Tick $name"
            setOnClickListener { if (on) parts.forEach { ticked.remove(it.uri) } else parts.forEach { ticked.add(it.uri) }; fill() } })
        isClickable = true; contentDescription = "Open $name"
        setOnClickListener {
            if (k == "Apps") { dlg.dismiss(); install(parts.map { p -> Hub.Xfer(p.name, p.size, p.from, true).apply { uri = p.uri; mime = p.mime; state = "ok"; done = p.size } }); return@setOnClickListener }
            try { a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(i.uri, i.mime.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            catch (_: Exception) { android.widget.Toast.makeText(a, "No app here opens that kind of file", android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
}
