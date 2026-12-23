package com.owo.drop

// THE PICKER (STAR, 2026-12-23, after Xender: "it makes it so easy to select your files. apps in their tab, vids and other
// categories"). Tabs: Apps · Photos · Videos · Music · Files. Everything ticked goes into ONE basket and leaves in ONE drop.
// Play-safe: Photos/Videos/Files open Android's own pickers (full in-app photo grids wait for Play's photo declaration),
// Music is a real list (audio access isn't restricted), Apps need no restricted permission.
import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

class Picker(private val a: Activity, private val onDrop: (List<Uri>) -> Unit) {
    companion object { const val REQ_PHOTOS = 13; const val REQ_VIDEOS = 14; const val REQ_FILES = 15; const val REQ_FOLDER = 16; const val REQ_MUSIC = 41
        private var apps: List<AppKit.App>? = null }       // kept while DROP is open: the second visit is instant
    private class Pick(val label: String, val size: Long, val kind: String, val split: Boolean = false)
    private val basket = LinkedHashMap<Uri, Pick>()
    private val dlg = Dialog(a, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
    private val tabs = listOf("apps" to "Apps", "photos" to "Photos", "videos" to "Videos", "music" to "Music", "files" to "Files", "folder" to "Folder")
    private var tab = a.getSharedPreferences("picker", 0).getString("tab", "apps")!!
    private lateinit var tabRow: LinearLayout; private lateinit var body: LinearLayout; private lateinit var bar: LinearLayout

    private fun dpi(v: Int) = a.dpi(v)
    private fun text(s: String, sp: Float, color: Int, tf: android.graphics.Typeface? = null) = TextView(a).apply { text = s; textSize = sp; setTextColor(color); typeface = tf ?: MED }
    private fun mb(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else if (b >= 1L shl 20) "%.0f MB".format(b / 1048576.0) else "${maxOf(1, b / 1024)} KB"

    fun show() {
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.sky); setPadding(dpi(18), dpi(40), dpi(18), dpi(18)) }
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("What are you dropping?", 22f, Pal.navy, HEAD), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(text("✕", 22f, Pal.navy, HEAD).apply { setPadding(dpi(12), dpi(4), dpi(4), dpi(4)); contentDescription = "Close"; setOnClickListener { dlg.dismiss() } })
        root.addView(head)
        tabRow = LinearLayout(a)
        root.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(tabRow) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(14) })
        body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(a).apply { addView(body); isVerticalScrollBarEnabled = false }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dpi(12) })
        bar = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
        dlg.setContentView(root); fill(); dlg.show()
    }

    private fun fill() {
        tabRow.removeAllViews()
        for ((id, name) in tabs) {
            val n = basket.values.count { it.kind == id }
            tabRow.addView(text(if (n > 0) "$name · $n" else name, 15f, if (id == tab) Pal.WHITE else Pal.navy, HEAD).apply {
                background = a.round(if (id == tab) Pal.navy else Pal.white, 99f, Pal.edge, 1f); setPadding(dpi(16), dpi(9), dpi(16), dpi(9))
                setOnClickListener { tab = id; a.getSharedPreferences("picker", 0).edit().putString("tab", id).apply(); fill() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(8) })
        }
        body.removeAllViews()
        when (tab) {
            "apps" -> appsTab()
            "photos" -> openCard("Photos from your gallery", "Pick as many as you like. They join your basket.", "Open gallery") { gallery("image/*", REQ_PHOTOS) }
            "videos" -> openCard("Videos from your gallery", "Pick as many as you like. They join your basket.", "Open videos") { gallery("video/*", REQ_VIDEOS) }
            "music" -> musicTab()
            "folder" -> openCard("A whole folder", "Notes, an album, a series… every file inside goes, sub-folders too. It lands as the same folder.", "Pick a folder") {
                a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER) }
            else -> openCard("Documents, APKs, anything", "Browse your phone's folders. Picks join your basket.", "Browse files") {
                a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, REQ_FILES) }
        }
        if (tab in listOf("photos", "videos", "files", "folder")) basket.filterValues { it.kind == tab }.let { picked ->
            if (picked.isNotEmpty()) body.addView(text("IN YOUR BASKET", 11f, Pal.ink2, MED).apply { letterSpacing = 0.12f; setPadding(0, dpi(16), 0, dpi(4)) })
            if (tab == "folder") picked.entries.groupBy { it.value.label.substringBefore('/') }.forEach { (top, es) ->      // one row per folder, not 5000
                body.addView(row("📁 $top", "${es.size} files · ${mb(es.sumOf { it.value.size })}", true, null) { es.forEach { basket.remove(it.key); Hub.paths.remove(it.key) }; fill() }) }
            else picked.forEach { (u, p) -> body.addView(row(p.label, mb(p.size), true, null) { basket.remove(u); fill() }) }
        }
        basketBar()
    }

    private fun basketBar() {
        bar.removeAllViews()
        val n = basket.size; val total = basket.values.sumOf { it.size.coerceAtLeast(0) }
        bar.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL
            addView(text(if (n == 0) "Nothing picked yet" else "$n picked · ${mb(total)}", 16f, Pal.navy, HEAD))
            if (basket.values.any { it.split }) addView(text("Some apps come in parts: their phone needs OWO DROP to install them", 11.5f, Pal.ink2))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(text("Drop ›", 16f, if (n > 0) Pal.WHITE else Pal.ink2, HEAD).apply {
            gravity = Gravity.CENTER; background = a.round(if (n > 0) Pal.dropCard else Pal.paleBlue, 99f); setPadding(dpi(26), dpi(13), dpi(26), dpi(13))
            setOnClickListener { if (n > 0) { dlg.dismiss(); onDrop(basket.keys.toList()) } }
        })
    }

    private fun openCard(title: String, sub: String, btn: String, go: () -> Unit) {
        body.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = a.round(Pal.white, 22f, Pal.edge, 1f); setPadding(dpi(18), dpi(22), dpi(18), dpi(20))
            addView(text(title, 18f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER })
            addView(text(sub, 13f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(4), 0, dpi(14)) })
            addView(text(btn, 15.5f, Pal.WHITE, HEAD).apply { background = a.round(Pal.dropCard, 99f); setPadding(dpi(24), dpi(12), dpi(24), dpi(12)); setOnClickListener { go() } })
        }, LinearLayout.LayoutParams(-1, -2))
    }
    private fun gallery(type: String, req: Int) {
        val i = Intent(MediaStore.ACTION_PICK_IMAGES).setType(type).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
        try { a.startActivityForResult(i, req) } catch (_: Exception) {
            a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { setType(type); addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, req) }
    }

    /** a list row: tap to tick / untick */
    private fun row(title: String, sub: String, on: Boolean, icon: android.graphics.drawable.Drawable?, go: () -> Unit) = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(12), dpi(10), dpi(12), dpi(10)); isClickable = true
        background = a.round(if (on) alpha(Pal.rust, 0.12f) else Pal.white, 16f, if (on) Pal.rust else Pal.edge, if (on) 1.5f else 1f)
        if (icon != null) addView(ImageView(a).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dpi(36), dpi(36)).apply { marginEnd = dpi(12) })
        addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL
            addView(text(title, 15f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            addView(text(sub, 12.5f, Pal.ink2).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }) }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(text(if (on) "✓" else "", 18f, Pal.rust, HEAD).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dpi(28), -2))
        setOnClickListener { go() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(6) }
    }

    // ---------------------------------------------------------------- apps
    private fun appsTab() {
        val list = apps
        if (list == null) {
            body.addView(text("Finding your apps…", 14f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(30), 0, 0) }, LinearLayout.LayoutParams(-1, -2))
            thread { val l = try { AppKit.list(a) } catch (_: Exception) { emptyList() }; a.runOnUiThread { apps = l; if (tab == "apps" && dlg.isShowing) fill() } }
            return
        }
        body.addView(text("Share any app, no Play Store, no data. Your friend taps Install.", 13f, Pal.ink2).apply { setPadding(dpi(2), 0, 0, dpi(8)) })
        val keyOf = HashMap<String, Uri>()
        basket.forEach { (u, p) -> if (p.kind == "apps" && !p.label.contains('+')) keyOf[p.label] = u }
        list.chunked(4).forEach { four ->
            val r = LinearLayout(a)
            for (ap in four) {
                val first = AppKit.items(ap).first(); val on = basket.containsKey(first)
                r.addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isClickable = true; setPadding(dpi(4), dpi(10), dpi(4), dpi(8))
                    background = a.round(if (on) alpha(Pal.rust, 0.12f) else Color.TRANSPARENT, 16f, if (on) Pal.rust else 0, if (on) 1.5f else 0f)
                    contentDescription = "${ap.name}, ${mb(ap.size)}" + if (on) ", picked" else ""
                    val ic = ImageView(a); addView(FrameLayout(a).apply { addView(ic, FrameLayout.LayoutParams(-1, -1))
                        if (on) addView(text("✓", 12f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER; background = a.round(Pal.rust, 99f) }, FrameLayout.LayoutParams(dpi(18), dpi(18), Gravity.END or Gravity.TOP)) },
                        LinearLayout.LayoutParams(dpi(48), dpi(48)))
                    thread { val d = AppKit.icon(a, ap.pkg); a.runOnUiThread { ic.setImageDrawable(d) } }
                    addView(text(if (ap.pkg == a.packageName) "OWO DROP ✈" else ap.name, 12f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dpi(6), 0, 0) })
                    addView(text(mb(ap.size), 10.5f, Pal.ink2).apply { gravity = Gravity.CENTER })
                    setOnClickListener {
                        val parts = AppKit.items(ap)
                        if (on) parts.forEach { basket.remove(it) }
                        else parts.forEachIndexed { i, u -> basket[u] = Pick(Hub.named[u]?.first ?: ap.name, ap.files[i].length(), "apps", ap.parts > 1) }
                        fill()
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            repeat(4 - four.size) { r.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f)) }
            body.addView(r, LinearLayout.LayoutParams(-1, -2))
        }
    }

    // ---------------------------------------------------------------- music
    private val musicPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    private fun musicTab() {
        if (a.checkSelfPermission(musicPerm) != PackageManager.PERMISSION_GRANTED) {
            openCard("Your songs, in one list", "OWO DROP asks once to see your music. Only music: never photos or other files.", "Show my music") { a.requestPermissions(arrayOf(musicPerm), REQ_MUSIC) }
            return
        }
        val songs = ArrayList<Triple<Uri, String, Pair<String, Long>>>()
        try {
            a.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.SIZE),
                "${MediaStore.Audio.Media.SIZE} > 50000", null, "${MediaStore.Audio.Media.DATE_ADDED} DESC")?.use { q ->
                while (q.moveToNext() && songs.size < 2000) {
                    val u = android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, q.getLong(0))
                    val artist = q.getString(3)?.takeIf { it != "<unknown>" } ?: ""
                    songs += Triple(u, q.getString(2) ?: q.getString(1) ?: "Song", (if (artist.isBlank()) "" else "$artist · ") to q.getLong(4))
                }
            }
        } catch (_: Exception) {}
        if (songs.isEmpty()) { body.addView(text("No songs on this phone yet. TIK can fix that 😉", 14f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(30), 0, 0) }, LinearLayout.LayoutParams(-1, -2)); return }
        for ((u, title, info) in songs) body.addView(row(title, info.first + mb(info.second), basket.containsKey(u), null) {
            if (basket.remove(u) == null) basket[u] = Pick(title, info.second, "music"); fill() })
    }
    fun musicResult() { if (tab == "music" && dlg.isShowing) fill() }

    // ---------------------------------------------------------------- results from Android's pickers
    /** walk the picked folder (and its sub-folders) on a thread; every file joins the basket under "Folder/…" */
    fun addFolder(tree: Uri) {
        val cr = a.contentResolver
        try { cr.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        android.widget.Toast.makeText(a, "Counting the folder…", android.widget.Toast.LENGTH_SHORT).show()
        kotlin.concurrent.thread {
            val got = ArrayList<Triple<Uri, String, Long>>()
            val root = android.provider.DocumentsContract.getTreeDocumentId(tree)
            fun walk(doc: String, path: String, depth: Int) {
                if (depth > 7 || got.size >= 5000) return
                val kids = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc)
                try { cr.query(kids, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID, android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE, android.provider.DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { q ->
                    while (q.moveToNext()) {
                        val id = q.getString(0); val n = q.getString(1) ?: continue
                        if (n.startsWith(".")) continue                                   // hidden files stay
                        if (q.getString(2) == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) walk(id, "$path/$n", depth + 1)
                        else got += Triple(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id), "$path/$n", if (q.isNull(3)) 0L else q.getLong(3))
                    } } } catch (_: Exception) {}
            }
            val top = try { cr.query(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, root), arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { q -> if (q.moveToFirst()) q.getString(0) else null } } catch (_: Exception) { null }
            walk(root, Saver.clean(top ?: "Folder"), 0)
            a.runOnUiThread {
                if (got.isEmpty()) { android.widget.Toast.makeText(a, "That folder is empty (or Android kept it private)", android.widget.Toast.LENGTH_LONG).show(); return@runOnUiThread }
                got.forEach { (u, path, size) -> Hub.paths[u] = path; basket[u] = Pick(path, size, "folder") }
                android.widget.Toast.makeText(a, "${got.size} files · ${mb(got.sumOf { it.third })} added", android.widget.Toast.LENGTH_LONG).show()
                if (dlg.isShowing) fill()
            }
        }
    }
    fun add(req: Int, uris: List<Uri>) {
        val kind = when (req) { REQ_PHOTOS -> "photos"; REQ_VIDEOS -> "videos"; else -> "files" }
        Server(a, {}, {}).describe(uris).forEach { basket[it.uri] = Pick(it.name, it.size, kind) }
        if (dlg.isShowing) fill()
    }
}
