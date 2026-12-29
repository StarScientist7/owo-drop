package com.owo.drop

// THE PICKER (STAR, 2026-12-23, after Xender: "it makes it so easy to select your files. apps in their tab, vids and other
// categories"). Tabs: Apps · Photos · Videos · Music · Files. Everything ticked goes into ONE basket and leaves in ONE drop.
// Play-safe: Photos/Videos are Android's own gallery drawn inside the tab (Gallery.kt; older phones open it as a card), Files opens
// Android's file picker, Music is a real list (audio access isn't restricted), Apps need no restricted permission.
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
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

class Picker(private val a: Activity, private val onClose: () -> Unit = {}, private val title: String = "What are you dropping?", private val onDrop: (List<Uri>) -> Unit) {
    companion object { const val REQ_PHOTOS = 13; const val REQ_VIDEOS = 14; const val REQ_FILES = 15; const val REQ_FOLDER = 16; const val REQ_MUSIC = 41; const val REQ_SHOTS = 42
        @Volatile private var apps: List<AppKit.App>? = null       // kept while DROP is open: the second visit is instant
        @Volatile private var songs: List<Song>? = null
        private val shots = java.util.concurrent.ConcurrentHashMap<String, List<Shot>>()      // "photos" and "videos" on this phone
        private val minis = object : android.util.LruCache<Uri, android.graphics.Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt().coerceIn(16 shl 20, 64 shl 20)) { override fun sizeOf(k: Uri, v: android.graphics.Bitmap) = v.byteCount }       // thumbnails: an eighth of what Android lets DROP use
        private val icons = android.util.LruCache<String, android.graphics.drawable.Drawable>(300)
        private val covers = object : android.util.LruCache<Uri, android.graphics.Bitmap>(16 shl 20) { override fun sizeOf(k: Uri, v: android.graphics.Bitmap) = v.byteCount }       // 16 MB of finished tiles
        private val bare = java.util.concurrent.ConcurrentHashMap.newKeySet<Uri>()      // songs without a picture
        private val io = java.util.concurrent.Executors.newFixedThreadPool(3) { r -> Thread(r, "picker").apply { priority = Thread.MIN_PRIORITY } }
        /** Home is open: find the apps now, so the picker doesn't start with a wait */
        fun warm(c: android.content.Context) { if (apps == null) { val app = c.applicationContext; io.execute { if (apps == null) apps = try { AppKit.list(app) } catch (_: Exception) { null } } }
            if (sees(c)) { val app = c.applicationContext; io.execute { for (k in listOf("photos", "videos")) if (shots[k] == null) findShots(app, k)?.let { shots[k] = it } } } }
        private val shotPerms = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        /** may DROP read all the photos and videos? (Android 14's "only some" counts as no: a list with holes in it would lie) */
        private fun sees(c: android.content.Context) = shotPerms.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        /** what is really on this phone (and its SD card), newest first. null = Android wouldn't answer */
        private fun findShots(c: android.content.Context, kind: String): List<Shot>? = try { val l = ArrayList<Shot>(); val vid = kind == "videos"
            c.contentResolver.query(if (vid) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
                    MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED) + if (vid) arrayOf(MediaStore.MediaColumns.DURATION) else emptyArray(), "${MediaStore.MediaColumns.SIZE} > 0", null, null)?.use { q ->
                val base = if (vid) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                while (q.moveToNext()) l += Shot(android.content.ContentUris.withAppendedId(base, q.getLong(0)), q.getString(1) ?: if (vid) "video.mp4" else "photo.jpg", q.getLong(2), q.getString(3) ?: if (vid) "video/mp4" else "image/jpeg",
                    q.getString(4) ?: "Phone", if (q.isNull(5) || q.getLong(5) <= 0) q.getLong(6) * 1000 else q.getLong(5), if (vid && !q.isNull(7)) q.getLong(7) else 0L)
                l.sortByDescending { it.at }; l } } catch (_: Exception) { null } }
    private class Shot(val uri: Uri, val name: String, val size: Long, val mime: String, val album: String, val at: Long, val ms: Long)
    private class Song(val uri: Uri, val title: String, val artist: String, val size: Long)
    private class Pick(val label: String, val size: Long, val kind: String, val split: Boolean = false)
    private val basket = LinkedHashMap<Uri, Pick>()
    private var sent = false; @Volatile private var left = false
    private val dlg = object : Dialog(a, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen) { @Deprecated("") override fun onBackPressed() = leave() }
    private val tabs = listOf("apps" to "Apps", "photos" to "Photos", "videos" to "Videos", "music" to "Music", "files" to "Files", "folder" to "Folder")
    private var tab = a.getSharedPreferences("picker", 0).getString("tab", "apps")!!
    private lateinit var tabRow: LinearLayout; private lateinit var page: FrameLayout; private lateinit var bar: LinearLayout; private lateinit var search: EditText
    private var body = LinearLayout(a)                  // the plain tabs (Files, Folder, cards)
    private var gallery: Gallery? = null; private var noGallery = false
    private var rows: BaseAdapter? = null               // Apps or Music: only what is on screen gets drawn
    private var q = ""; private var shownTab = ""
    private val want = java.util.concurrent.ConcurrentHashMap.newKeySet<Uri>()      // the ones still coming; un-ticking one stops it
    @Volatile private var fetching = 0        // photos still coming down from Google Photos
    @Volatile private var counting = 0; @Volatile private var counted = 0      // folders still being read: dropping now would leave them behind

    private fun dpi(v: Int) = a.dpi(v)
    private fun text(s: String, sp: Float, color: Int, tf: android.graphics.Typeface? = null) = TextView(a).apply { text = s; textSize = sp; setTextColor(color); typeface = tf ?: MED }
    private fun mb(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else if (b >= 1L shl 20) "%.0f MB".format(b / 1048576.0) else "${maxOf(1, b / 1024)} KB"

    fun show() {
        paint(); val behind = a.findViewById<View>(android.R.id.content); behind.visibility = View.INVISIBLE      // OWO and the radar rest while the picker covers them
        dlg.setOnDismissListener { behind.visibility = View.VISIBLE; left = !sent; gallery?.close(); gallery = null; if (!sent) onClose() }; dlg.show()
    }
    /** day turned to night (or back) while it was open: same tab, same basket, same search, new colours */
    fun repaint() { if (!dlg.isShowing) return
        val was = q; for (v in listOf(count, parts, go)) (v.parent as? android.view.ViewGroup)?.removeView(v)      // kept for life: free them for the new bar
        count.setTextColor(Pal.navy); parts.setTextColor(Pal.ink2); paint(); if (was.isNotEmpty() && search.visibility == View.VISIBLE) search.setText(was)
        tabRow.post { tabRow.getChildAt(tabs.indexOfFirst { it.first == tab })?.let { (tabRow.parent as? View)?.scrollTo(it.left - dpi(40), 0) } } }
    private fun paint() {
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.sky); setPadding(dpi(18), dpi(40), dpi(18), dpi(18)) }
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text(title, 22f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(text("✕", 22f, Pal.navy, HEAD).apply { setPadding(dpi(12), dpi(4), dpi(4), dpi(4)); contentDescription = "Close"; setOnClickListener { leave() } })
        root.addView(head)
        tabRow = LinearLayout(a)
        root.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(tabRow) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(14) })
        search = EditText(a).apply {
            textSize = 15f; setSingleLine(); setTextColor(Pal.navy); setHintTextColor(Pal.ink2); typeface = MED; imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            background = a.round(Pal.white, 18f, Pal.edge, 1f); setPadding(dpi(14), dpi(10), dpi(14), dpi(10)); visibility = View.GONE
            setOnEditorActionListener { _, _, _ -> hideKeys(); true }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { q = e?.toString()?.trim() ?: ""; (page.getChildAt(0) as? AbsListView)?.let { refilter() } }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}; override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {} })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(12) })
        page = FrameLayout(a)
        root.addView(page, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dpi(12) })
        bar = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
        val pb = root.paddingBottom      // the Drop button stays above the keyboard and the navigation buttons
        root.setOnApplyWindowInsetsListener { v, ins -> if (Build.VERSION.SDK_INT >= 30) v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, pb + maxOf(
            if (Build.VERSION.SDK_INT >= 35) ins.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom else 0, ins.getInsets(android.view.WindowInsets.Type.ime()).bottom)); ins }
        @Suppress("DEPRECATION") dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.window?.let { w -> @Suppress("DEPRECATION") run { w.navigationBarColor = Pal.sky }; w.isNavigationBarContrastEnforced = false       // the button bar wears the sky too, day or night
            @Suppress("DEPRECATION") run { w.decorView.systemUiVisibility = w.decorView.systemUiVisibility.let { f -> if (Pal.dark) f and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv() else f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR } } }
        dlg.setContentView(root); fill()
    }

    /** Back or ✕ with a full basket: one slip shouldn't empty it */
    private var warned = 0L
    private fun leave() { val now = System.currentTimeMillis()
        if (basket.isEmpty() && counting == 0 || now - warned < 3_000) dlg.dismiss()
        else { warned = now; android.widget.Toast.makeText(a, if (basket.isEmpty()) "Still counting. Once more to leave" else "${basket.size} picked. Once more to leave them behind", android.widget.Toast.LENGTH_SHORT).show() } }
    private fun hideKeys() { search.clearFocus(); a.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0) }

    /** something was ticked: only the counts and the ticks change, nothing is rebuilt */
    private fun ticked() { tabNames(); rows?.notifyDataSetChanged(); basketBar() }

    private fun tabNames() {
        if (tabRow.childCount == 0) for ((id, _) in tabs) tabRow.addView(text("", 15f, Pal.navy, HEAD).apply { setPadding(dpi(16), dpi(9), dpi(16), dpi(9))
            setOnClickListener { if (tab != id) { tab = id; a.getSharedPreferences("picker", 0).edit().putString("tab", id).apply(); fill() } }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(8) })
        tabs.forEachIndexed { i, (id, name) -> val n = if (id == "folder") basket.values.filter { it.kind == id }.distinctBy { it.label.substringBefore('/') }.size else basket.values.count { it.kind == id }
            (tabRow.getChildAt(i) as TextView).apply { text = if (n > 0) "$name · $n" else name; setTextColor(if (id == tab) Pal.white else Pal.navy); isSelected = id == tab
                background = a.round(if (id == tab) Pal.navy else Pal.white, 99f, Pal.edge, 1f) } }
    }

    /** draws the tab that is open */
    private fun fill() {
        tabNames()
        if (shownTab != tab) { shownTab = tab; q = ""; search.setText(""); hideKeys()
            tabRow.post { tabRow.getChildAt(tabs.indexOfFirst { it.first == tab })?.let { (tabRow.parent as? View)?.let { p -> (p as android.widget.HorizontalScrollView).smoothScrollTo(it.left - dpi(40), 0) } } } }
        gallery?.close(); gallery = null; rows = null; page.removeAllViews(); search.visibility = View.GONE
        body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        when {
            tab == "apps" -> appsTab()
            tab == "music" -> musicTab()
            (tab == "photos" || tab == "videos") && sees(a) -> shotsTab(tab)
            (tab == "photos" || tab == "videos") && !prefs.getBoolean("their_gallery", false) -> askShots()
            (tab == "photos" || tab == "videos") && Gallery.works() && !noGallery -> galleryTab()
            else -> plainTab()
        }
        basketBar()
    }

    private fun plainTab() {
        page.addView(ScrollView(a).apply { addView(body); isVerticalScrollBarEnabled = false }, FrameLayout.LayoutParams(-1, -1))
        when (tab) {
            "photos" -> openCard("Photos from your gallery", "Pick as many as you like. They join your basket.", "Open gallery") { gallery("image/*", REQ_PHOTOS) }
            "videos" -> openCard("Videos from your gallery", "Pick as many as you like. They join your basket.", "Open videos") { gallery("video/*", REQ_VIDEOS) }
            "folder" -> openCard("A whole folder", "Notes, an album, a series… every file inside goes, sub-folders too. It lands as the same folder.", "Pick a folder") { folder() }
            else -> openCard("Documents, APKs, anything", "Browse your phone's folders. Picks join your basket.", "Browse files") {
                a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, REQ_FILES) }
        }
        if (tab == "photos" || tab == "videos") body.addView(direct())
        basket.filterValues { it.kind == tab }.let { picked ->
            if (picked.isNotEmpty()) body.addView(text("IN YOUR BASKET", 11f, Pal.ink2, MED).apply { letterSpacing = 0.12f; setPadding(0, dpi(16), 0, dpi(4)) })
            if (tab == "folder") picked.entries.groupBy { it.value.label.substringBefore('/') }.forEach { (top, es) ->      // one row per folder, not 5000
                body.addView(row("📁 $top", "${es.size} files · ${mb(es.sumOf { it.value.size })}", true) { es.forEach { basket.remove(it.key); Hub.paths.remove(it.key) }; fill() }) }
            else picked.forEach { (u, p) -> body.addView(row(p.label, mb(p.size), true) { basket.remove(u); fill() }) }
        }
    }

    // ---------------------------------------------------------------- photos and videos
    private fun galleryTab() {
        val kind = tab
        page.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL
            addView(direct())
            gallery = Gallery(a, if (kind == "photos") "image/*" else "video/*", basket.filterValues { it.kind == kind }.keys.toList(),
                onAdd = { all -> val (away, us) = all.partition { Gallery.online(it) && Hub.known[it]?.uri?.path?.let { p -> java.io.File(p).exists() } != true }; away.filter { it !in want }.let { if (it.isNotEmpty()) fetch(it, kind) }; us.forEach { if (it !in basket) basket[it] = Pick(if (kind == "photos") "Photo" else "Video", -1, kind) }; ticked()       // counts at once; name and size a moment later
                    io.execute { val ds = Server(a, {}, {}).describe(us); a.runOnUiThread { ds.forEach { d -> if (d.uri in basket) basket[d.uri] = Pick(d.name, d.size, kind) }; if (dlg.isShowing) basketBar() } } },
                onRemove = { us -> us.forEach { basket.remove(it); want.remove(it) }; ticked() },
                onDone = { hereIsDrop() },
                onFail = { noGallery = true; if (dlg.isShowing) fill() })
            addView(gallery, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dpi(8) })
        }, FrameLayout.LayoutParams(-1, -1))
    }
    /** a photo that lives only in Google Photos can't fly without internet: bring it down now, while there may be some */
    private fun fetch(us: List<Uri>, kind: String) {
        us.forEach { basket[it] = Pick(if (kind == "photos") "Photo" else "Video", -1, kind) }; want.addAll(us); fetching += us.size; ticked()
        thread { val bad = ArrayList<Uri>()
            for (u in us) {
                val dir = java.io.File(Gallery.shelf(a), java.util.UUID.randomUUID().toString()); var item: Hub.Item? = null
                fun wanted() = u in want && !left
                try { val d = Server(a, {}, {}).describe(listOf(u)).first(); if (Gallery.slow > 0) Thread.sleep(Gallery.slow); if (Gallery.noNet) throw java.io.IOException("test: no internet"); dir.mkdirs(); val f = java.io.File(dir, Saver.clean(d.name))
                    a.contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { o -> val b = ByteArray(1 shl 16); while (wanted()) { val k = i.read(b); if (k < 0) { item = Hub.Item(Uri.fromFile(f), d.name, f.length(), d.mime); break }; o.write(b, 0, k) } } }
                    if (item != null && (f.length() == 0L || d.size > 0 && f.length() < d.size)) item = null
                } catch (_: Exception) {}
                val got = item; if (got == null) dir.deleteRecursively()
                a.runOnUiThread { fetching--; want.remove(u)
                    if (got != null && u in basket) { Hub.known[u] = got; basket[u] = Pick(got.name, got.size, kind) } else if (u in basket) { basket.remove(u); bad += u; gallery?.untick(listOf(u)) }
                    if (dlg.isShowing) ticked() }
            }
            a.runOnUiThread { if (bad.isNotEmpty() && dlg.isShowing) android.widget.Toast.makeText(a, "${bad.size} ${if (bad.size == 1) "lives" else "live"} only in Google Photos and couldn't be fetched. Check your internet, then pick again", android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    private fun folder() = a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER)

    // ---------------------------------------------------------------- photos and videos, straight from the phone's own storage
    // STAR, 2026-12-29: "we should use direct phone storage". Android's gallery mixes in photos that live only in Google Photos, and those can't fly offline.
    private val prefs get() = a.getSharedPreferences("picker", 0)
    private val album = HashMap<String, String>()       // the album open in each tab; none = everything
    private var askedAt = 0L
    private fun link(s: String, go: () -> Unit) = text(s, 13f, Pal.rust, HEAD).apply { gravity = Gravity.CENTER; setPadding(dpi(4), dpi(8), dpi(4), dpi(8)); setOnClickListener { go() }; layoutParams = LinearLayout.LayoutParams(-1, -2) }
    private fun askShots() {
        page.addView(ScrollView(a).apply { addView(body) }, FrameLayout.LayoutParams(-1, -1))
        openCard("Straight from this phone", "OWO DROP asks once to see your photos and videos. They stay on this phone until you drop them.", "Show my photos") { askNow() }
        body.addView(link("No thanks, use Android's gallery ›") { prefs.edit().putBoolean("their_gallery", true).apply(); fill() })
    }
    private fun direct() = link("Only what's on this phone, with Select all ›") { askNow() }
    private fun askNow() { askedAt = System.currentTimeMillis()
        // "limited" was chosen before: asking again only reopens Android's short list, so go where "Allow all" really is
        if (Build.VERSION.SDK_INT >= 34 && a.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED) { settings(); return }
        a.requestPermissions((shotPerms + if (Build.VERSION.SDK_INT >= 34) listOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) else emptyList()).toTypedArray(), REQ_SHOTS) }
    private fun settings() { android.widget.Toast.makeText(a, "Tap Permissions › Photos and videos, then allow all", android.widget.Toast.LENGTH_LONG).show()
        try { a.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.packageName, null))) } catch (_: Exception) {} }
    /** they answered. No is fine: Android's gallery does the job */
    fun shotsResult() {
        val silent = System.currentTimeMillis() - askedAt < 500       // Android no longer asks after two refusals: only its settings page can change it
        if (!sees(a)) {
            if (silent && prefs.getBoolean("their_gallery", false)) settings()
            else android.widget.Toast.makeText(a, "No problem, here's Android's gallery instead", android.widget.Toast.LENGTH_SHORT).show() }
        prefs.edit().putBoolean("their_gallery", !sees(a)).apply()
        if ((tab == "photos" || tab == "videos") && dlg.isShowing) fill()
    }
    /** back from the camera or the settings page: there may be new photos, or a new answer */
    fun back() { if ((tab == "photos" || tab == "videos") && dlg.isShowing && sees(a)) { if (rows == null || gallery != null) fill() else look(tab) } }

    private fun look(kind: String) = io.execute { val l = findShots(a, kind); val old = shots[kind]; shots[kind] = l ?: old ?: emptyList()       // no answer: keep the last list, never ask in circles
        a.runOnUiThread { if (l != null && old != null && dlg.isShowing) { val here = l.mapTo(HashSet()) { it.uri }; val gone = old.filter { it.uri !in here && it.uri in basket }       // deleted since it was ticked: it can't fly
                if (gone.isNotEmpty()) { gone.forEach { basket.remove(it.uri) }; ticked() } }
            if (tab == kind && dlg.isShowing && (old == null || l != null && old.map { it.uri } != l.map { it.uri })) { if (rows == null || shots[kind].isNullOrEmpty()) fill() else refilter() } } }
    private fun shotsTab(kind: String) {
        val old = shots[kind]; val what = if (kind == "photos") "photos" else "videos"
        if (old == null) { page.addView(note("Finding your $what…"), FrameLayout.LayoutParams(-1, -2)); look(kind); return }
        if (old.isEmpty()) { page.addView(note("No $what on this phone yet."), FrameLayout.LayoutParams(-1, -2)); if (System.currentTimeMillis() - lookedAt > 1500) { lookedAt = System.currentTimeMillis(); look(kind) }; return }
        look(kind)
        var seen: List<Shot> = emptyList()
        val chips = LinearLayout(a); val all = text("", 13.5f, Pal.rust, HEAD).apply { setPadding(dpi(12), dpi(8), dpi(2), dpi(8)); gravity = Gravity.CENTER }
        fun label() { val n = seen.count { it.uri in basket }; all.text = if (seen.isNotEmpty() && n == seen.size) "Untick all" else "Select all ${seen.size}" }
        val ad = object : BaseAdapter() {
            override fun getCount() = seen.size; override fun getItem(i: Int) = seen[i]; override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, p: ViewGroup?): View = ((v as? Tile) ?: Tile()).apply { set(seen[i]) }
            override fun notifyDataSetChanged() { label(); super.notifyDataSetChanged() }
        }
        fun albums() { val l = shots[kind] ?: emptyList(); val by = l.groupingBy { it.album }.eachCount().entries.sortedByDescending { it.value }
            if (album[kind] != null && by.none { it.key == album[kind] }) album.remove(kind)
            seen = album[kind]?.let { w -> l.filter { it.album == w } } ?: l
            chips.removeAllViews()
            for ((name, n) in listOf<Pair<String?, Int>>(null to l.size) + by.map { it.key to it.value }) { val on = album[kind] == name
                chips.addView(text(if (name == null) "All" else "$name $n", 13f, if (on) Pal.WHITE else Pal.navy, HEAD).apply { setPadding(dpi(12), dpi(7), dpi(12), dpi(7)); maxWidth = dpi(190); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; isSelected = on
                    background = a.round(if (on) Pal.RUST else Pal.white, 99f, Pal.edge, if (on) 0f else 1f)
                    setOnClickListener { if (name == null) album.remove(kind) else album[kind] = name; albums(); ad.notifyDataSetChanged(); grid?.setSelection(0) } }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(6) }) }
            chips.post { (0 until chips.childCount).map { chips.getChildAt(it) }.firstOrNull { it.isSelected }?.let { c -> (chips.parent as? android.widget.HorizontalScrollView)?.let { h -> h.smoothScrollTo(c.left - (h.width - c.width) / 2, 0) } } } }
        fun put(x: Shot) { basket[x.uri] = Pick(x.name, x.size, kind); Hub.known[x.uri] = Hub.Item(x.uri, x.name, x.size, x.mime) }
        all.setOnClickListener { if (seen.all { it.uri in basket }) seen.forEach { basket.remove(it.uri) } else seen.forEach { put(it) }; ticked() }
        val g = LongGrid(a).apply { numColumns = 3; horizontalSpacing = dpi(3); verticalSpacing = dpi(3); selector = android.graphics.drawable.ColorDrawable(0); adapter = ad
            setOnItemClickListener { _, _, i, _ -> val x = seen[i]; if (basket.remove(x.uri) == null) put(x); ticked() } }
        grid = g; rows = ad; refilter = { albums(); ad.notifyDataSetChanged() }; refilter()
        page.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL
            addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL
                addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dpi(18)); addView(chips) }, LinearLayout.LayoutParams(0, -2, 1f)); addView(all) })
            addView(g, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dpi(10) }) }, FrameLayout.LayoutParams(-1, -1))
    }
    private var grid: GridView? = null; private var lookedAt = 0L
    private inner class Tile : FrameLayout(a) {
        private val pic = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val tick = text("✓", 13f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER; background = a.round(Pal.RUST, 99f, Pal.WHITE, 1.5f) }
        private val time = text("", 11f, Pal.WHITE, HEAD).apply { setPadding(dpi(6), dpi(2), dpi(6), dpi(2)); background = a.round(0x99000000.toInt(), 99f) }
        private var uri: Uri? = null
        private val side = (a.resources.displayMetrics.widthPixels / 3).coerceIn(180, 480)       // as sharp as this screen can show
        init { clipToOutline = true; background = a.round(Pal.paleBlue, 10f); addView(pic, LayoutParams(-1, -1))
            addView(tick, LayoutParams(dpi(24), dpi(24), Gravity.TOP or Gravity.START).apply { setMargins(dpi(6), dpi(6), 0, 0) })
            addView(time, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dpi(5), dpi(5)) }) }
        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w), MeasureSpec.EXACTLY))
        fun set(x: Shot) {
            val on = x.uri in basket; tick.visibility = if (on) VISIBLE else GONE; pic.imageAlpha = if (on) 153 else 255; val k = if (on) 0.86f else 1f; pic.scaleX = k; pic.scaleY = k
            time.visibility = if (x.ms > 0) VISIBLE else GONE; if (x.ms > 0) time.text = android.text.format.DateUtils.formatElapsedTime(x.ms / 1000)
            contentDescription = "${x.name}, ${mb(x.size)}" + if (on) ", picked" else ""
            if (uri == x.uri) return
            uri = x.uri; val hit = minis.get(x.uri); pic.setImageBitmap(hit); if (hit != null) return
            io.execute { if (uri != x.uri || this@Picker.left || sent) return@execute       // already scrolled past
                val b = Thumbs.local(a, x.uri, x.mime, side) ?: return@execute; minis.put(x.uri, b); a.runOnUiThread { if (uri == x.uri) pic.setImageBitmap(b) } }
        }
    }

    // ---------------------------------------------------------------- searchable lists
    private var refilter: () -> Unit = {}
    private fun hits(vararg s: String) = q.isEmpty() || s.any { it.contains(q, true) }
    private fun note(s: String) = text(s, 14f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(dpi(10), dpi(30), dpi(10), 0) }
    private fun <V : AbsListView> list(v: V, hint: String): V { search.hint = hint; search.visibility = View.VISIBLE
        v.selector = android.graphics.drawable.ColorDrawable(0); v.isVerticalScrollBarEnabled = true
        v.setOnScrollListener(object : AbsListView.OnScrollListener { override fun onScroll(p: AbsListView?, f: Int, n: Int, t: Int) {}
            override fun onScrollStateChanged(p: AbsListView?, s: Int) { if (s == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) hideKeys() } })
        val none = note("Nothing by that name here."); none.visibility = View.GONE
        page.removeAllViews(); page.addView(v, FrameLayout.LayoutParams(-1, -1)); page.addView(none, FrameLayout.LayoutParams(-1, -2)); v.emptyView = none; return v }

    // made once and only re-labelled: a button that is swapped under the finger loses the tap
    private val count = text("", 16f, Pal.navy, HEAD); private val parts = text("Some apps come in parts: their phone needs OWO DROP to install them", 11.5f, Pal.ink2)
    private val go = text("Drop ›", 16f, Pal.ink2, HEAD).apply { gravity = Gravity.CENTER; setPadding(dpi(26), dpi(13), dpi(26), dpi(13))
        setOnClickListener { if (fetching > 0) android.widget.Toast.makeText(a, "One moment, still fetching from Google Photos", android.widget.Toast.LENGTH_SHORT).show() else if (counting > 0) android.widget.Toast.makeText(a, "One moment, still counting that folder", android.widget.Toast.LENGTH_SHORT).show() else if (basket.isNotEmpty() && !sent) { sent = true; dlg.dismiss(); onDrop(basket.keys.toList()) } } }
    /** the gallery's own "Done": there may be apps or songs to add too, so point at the button that really sends */
    private fun hereIsDrop() { if (basket.isEmpty()) return
        android.widget.Toast.makeText(a, "In your basket. Add more, or tap Drop ›", android.widget.Toast.LENGTH_SHORT).show()
        go.animate().scaleX(1.18f).scaleY(1.18f).setDuration(160).withEndAction { go.animate().scaleX(1f).scaleY(1f).setDuration(260).start() }.start() }
    private fun basketBar() {
        if (bar.childCount == 0) { bar.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(count); addView(parts) }, LinearLayout.LayoutParams(0, -2, 1f)); bar.addView(go) }
        val n = basket.size; val known = basket.values.none { it.size < 0 && (it.kind == "photos" || it.kind == "videos") }
        count.text = if (fetching > 0) "Fetching $fetching from Google Photos…" else if (counting > 0) "Counting the folder…" + if (counted > 0) " $counted" else "" else if (n == 0) "Nothing picked yet" else if (known) "$n picked · ${mb(basket.values.sumOf { it.size.coerceAtLeast(0) })}" else "$n picked"
        parts.visibility = if (basket.values.any { it.split }) View.VISIBLE else View.GONE
        val ready = n > 0 && counting == 0 && fetching == 0
        go.setTextColor(if (ready) Pal.WHITE else Pal.ink2); go.background = a.round(if (ready) Pal.dropCard else Pal.paleBlue, 99f)
    }

    private fun openCard(title: String, sub: String, btn: String, go: () -> Unit) {
        body.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = a.round(Pal.white, 22f, Pal.edge, 1f); setPadding(dpi(18), dpi(22), dpi(18), dpi(20))
            addView(text(title, 18f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER })
            addView(text(sub, 13f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(4), 0, dpi(14)) })
            addView(text(btn, 15.5f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER; background = a.round(Pal.dropCard, 99f); setPadding(dpi(24), dpi(12), dpi(24), dpi(12)); setOnClickListener { go() } })
        }, LinearLayout.LayoutParams(-1, -2))
    }
    private fun gallery(type: String, req: Int) {
        val i = Intent(MediaStore.ACTION_PICK_IMAGES).setType(type).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
        try { a.startActivityForResult(i, req) } catch (_: Exception) {
            a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { setType(type); addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, req) }
    }

    /** a list row: tap to tick / untick */
    private fun row(title: String, sub: String, on: Boolean, go: () -> Unit) = Row().apply { set(title, sub, on); setOnClickListener { go() }; layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(6) } }
    private inner class Row : LinearLayout(a) {
        private val t = text("", 15f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val u = text("", 12.5f, Pal.ink2).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val tick = text("", 18f, Pal.rust, HEAD).apply { gravity = Gravity.CENTER }
        private val words = LinearLayout(a).apply { orientation = VERTICAL; addView(t); addView(u) }
        private var on = false; private var song: Uri? = null; private var art: android.graphics.Bitmap? = null
        init { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(12), dpi(10), dpi(12), dpi(10)); clipToOutline = true
            addView(words, LayoutParams(0, -2, 1f)); addView(tick, LayoutParams(dpi(26), dpi(26))) }
        fun set(title: String, sub: String, on: Boolean) { t.text = title; u.text = sub; this.on = on; tick.text = if (on) "✓" else ""
            contentDescription = "$title, $sub" + if (on) ", picked" else ""; dress(false) }
        /** STAR's idea (2026-12-29): the song's cover is the tile's background, faint at the words and full at the far right */
        fun cover(uri: Uri) {
            if (song != uri) { song = uri; art = covers.get(uri) }
            dress(false); if (art != null || uri in bare) return
            io.execute { if (song != uri || dlg.window == null) return@execute
                val b = covers.get(uri) ?: bake(uri)
                if (b == null) bare += uri else covers.put(uri, b)
                if (b != null) a.runOnUiThread { if (song == uri) { art = b; dress(true) } } }
        }
        private fun dress(fresh: Boolean) {
            val fill = a.round(if (on) Pal.palePeach else Pal.white, 16f, 0, 0f); val line = a.round(Color.TRANSPARENT, 16f, if (on) Pal.rust else Pal.edge, if (on) 1.5f else 1f)
            val pic = art?.let { android.graphics.drawable.BitmapDrawable(resources, it).apply { gravity = Gravity.END or Gravity.FILL_VERTICAL } }
            background = android.graphics.drawable.LayerDrawable(listOfNotNull(fill, pic, line).toTypedArray())
            if (fresh && pic != null) android.animation.ObjectAnimator.ofInt(pic, "alpha", 0, 255).setDuration(220).start()
            words.setPadding(0, 0, if (pic != null) dpi(92) else 0, 0)             // long titles stop before the picture is strong
            tick.background = if (on && pic != null) a.round(Pal.RUST, 99f) else null; tick.setTextColor(if (pic != null) Pal.WHITE else Pal.rust); tick.textSize = if (pic != null) 14f else 18f
        }
    }
    /** the right 62 % of a tile, cut from the cover and already faded, so drawing it while scrolling costs nothing */
    private fun bake(uri: Uri): android.graphics.Bitmap? = try {
        val src = a.contentResolver.loadThumbnail(uri, android.util.Size(512, 512), null).let { if (it.config == android.graphics.Bitmap.Config.HARDWARE) it.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else it }
        val w = ((page.width.takeIf { it > 0 } ?: resources().widthPixels) * 0.62f).toInt(); val h = dpi(58)
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(out)
        val k = maxOf(w / src.width.toFloat(), h / src.height.toFloat()); val sw = w / k; val sh = h / k
        val top = (src.height - sh) * 0.4f                                         // faces and titles sit a little above the middle
        c.drawBitmap(src, android.graphics.Rect(((src.width - sw) / 2).toInt(), top.toInt(), ((src.width + sw) / 2).toInt(), (top + sh).toInt()), android.graphics.Rect(0, 0, w, h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        val fade = android.graphics.LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(0x00000000, 0x26000000, 0x73000000, 0xE6000000.toInt(), 0xFF000000.toInt()), floatArrayOf(0f, 0.25f, 0.5f, 0.8f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), android.graphics.Paint().apply { shader = fade; xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }); out
    } catch (_: Exception) { null }
    private fun resources() = a.resources.displayMetrics

    // ---------------------------------------------------------------- apps
    private fun appsTab() {
        val old = apps
        io.execute { val l = try { AppKit.list(a) } catch (_: Exception) { old ?: emptyList() }       // look again each time: apps come and go
            a.runOnUiThread { val same = old != null && old.map { it.pkg to it.size } == l.map { it.pkg to it.size }; apps = l
                if (!same && tab == "apps" && dlg.isShowing) { if (rows == null) fill() else refilter() } } }
        if (old == null) { page.addView(note("Finding your apps…"), FrameLayout.LayoutParams(-1, -2)); return }
        var seen = old
        val ad = object : BaseAdapter() {
            override fun getCount() = seen!!.size; override fun getItem(i: Int) = seen!![i]; override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, p: ViewGroup?): View = ((v as? Cell) ?: Cell()).apply { set(seen!![i]) }
        }
        rows = ad
        list(LongGrid(a), "Search ${old.size} apps").apply { numColumns = 4; adapter = ad
            setOnItemClickListener { _, _, i, _ -> val ap = seen!![i]; val parts = AppKit.items(ap)
                if (parts.first() in basket) parts.forEach { basket.remove(it) }
                else parts.forEachIndexed { k, u -> basket[u] = Pick(Hub.named[u]?.first ?: ap.name, ap.files[k].length(), "apps", ap.parts > 1) }
                ticked() } }
        refilter = { seen = (apps ?: emptyList()).filter { hits(it.name) }; ad.notifyDataSetChanged() }
    }
    private inner class Cell : LinearLayout(a) {
        private val ic = ImageView(a); private val tick = text("✓", 12f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER; background = a.round(Pal.RUST, 99f) }
        private val t = text("", 12f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER; setLines(2); ellipsize = TextUtils.TruncateAt.END; setPadding(0, dpi(6), 0, 0) }
        private val u = text("", 10.5f, Pal.ink2).apply { gravity = Gravity.CENTER }
        private var pkg = ""
        init { orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dpi(4), dpi(10), dpi(4), dpi(8))
            addView(FrameLayout(a).apply { addView(ic, FrameLayout.LayoutParams(-1, -1)); addView(tick, FrameLayout.LayoutParams(dpi(18), dpi(18), Gravity.END or Gravity.TOP)) }, LayoutParams(dpi(48), dpi(48)))
            addView(t, LayoutParams(-1, -2)); addView(u) }
        fun set(ap: AppKit.App) {
            val on = AppKit.items(ap).first() in basket
            background = a.round(if (on) Pal.palePeach else Color.TRANSPARENT, 16f, if (on) Pal.rust else 0, if (on) 1.5f else 0f); tick.visibility = if (on) VISIBLE else GONE
            t.text = if (ap.pkg == a.packageName) "OWO DROP ✈" else ap.name; u.text = mb(ap.size); contentDescription = "${ap.name}, ${mb(ap.size)}" + if (on) ", picked" else ""
            if (pkg == ap.pkg) return
            pkg = ap.pkg; val hit = icons.get(ap.pkg); ic.setImageDrawable(hit)
            if (hit == null) io.execute { val d = AppKit.icon(a, ap.pkg) ?: return@execute; icons.put(ap.pkg, d); a.runOnUiThread { if (pkg == ap.pkg) ic.setImageDrawable(d) } }
        }
    }

    // ---------------------------------------------------------------- music
    private val musicPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    private fun musicTab() {
        if (a.checkSelfPermission(musicPerm) != PackageManager.PERMISSION_GRANTED) {
            page.addView(ScrollView(a).apply { addView(body) }, FrameLayout.LayoutParams(-1, -1))
            openCard("Your songs, in one list", "OWO DROP asks once to see your music." + if (Build.VERSION.SDK_INT >= 33) " Only music: never photos or other files." else "", "Show my music") { a.requestPermissions(arrayOf(musicPerm), REQ_MUSIC) }
            return
        }
        val old = songs
        io.execute { val l = findSongs(); a.runOnUiThread { val same = old != null && old.map { it.uri } == l.map { it.uri }; songs = l
            if (!same && tab == "music" && dlg.isShowing) { if (rows == null || l.isEmpty()) fill() else refilter() } } }
        if (old == null) { page.addView(note("Finding your songs…"), FrameLayout.LayoutParams(-1, -2)); return }
        if (old.isEmpty()) { page.addView(note("No songs on this phone yet. TIK can fix that 😉"), FrameLayout.LayoutParams(-1, -2)); return }
        var seen = old
        val ad = object : BaseAdapter() {
            override fun getCount() = seen!!.size; override fun getItem(i: Int) = seen!![i]; override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, p: ViewGroup?): View = ((v as? Row) ?: Row()).apply { val s = seen!![i]; set(s.title, (if (s.artist.isBlank()) "" else s.artist + " · ") + mb(s.size), s.uri in basket); cover(s.uri) }
        }
        rows = ad
        list(LongList(a), "Search ${old.size} songs").apply { divider = android.graphics.drawable.ColorDrawable(0); dividerHeight = dpi(6); adapter = ad
            setOnItemClickListener { _, _, i, _ -> val s = seen!![i]; if (basket.remove(s.uri) == null) basket[s.uri] = Pick(s.title, s.size, "music"); ticked() } }
        refilter = { seen = (songs ?: emptyList()).filter { hits(it.title, it.artist) }; ad.notifyDataSetChanged() }
    }
    private fun findSongs(): List<Song> { val l = ArrayList<Song>()
        try {
            a.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.SIZE),
                "${MediaStore.Audio.Media.SIZE} > 50000", null, "${MediaStore.Audio.Media.DATE_ADDED} DESC")?.use { q ->
                while (q.moveToNext()) l += Song(android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, q.getLong(0)),
                    q.getString(2) ?: q.getString(1) ?: "Song", q.getString(3)?.takeIf { it != "<unknown>" } ?: "", q.getLong(4))
            }
        } catch (_: Exception) {}
        return l
    }
    fun musicResult() { if (tab == "music" && dlg.isShowing) fill() }

    // ---------------------------------------------------------------- results from Android's pickers
    /** walk the picked folder (and its sub-folders) on a thread; every file joins the basket under "Folder/…" */
    fun addFolder(tree: Uri) {
        val cr = a.contentResolver
        try { cr.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        counting++; counted = 0; basketBar(); var trouble = false; var told = 0L
        kotlin.concurrent.thread {
            val got = ArrayList<Triple<Uri, String, Long>>()
            val root = android.provider.DocumentsContract.getTreeDocumentId(tree)
            fun walk(doc: String, path: String, depth: Int) {
                if (depth > 7 || got.size >= 5000) { trouble = true; return }
                val kids = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc)
                try { cr.query(kids, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID, android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE, android.provider.DocumentsContract.Document.COLUMN_SIZE), null, null, null).also { if (it == null) trouble = true }?.use { q ->
                    while (q.moveToNext()) {
                        if (got.size >= 5000) { trouble = true; break }
                        counted = got.size; System.currentTimeMillis().let { t -> if (t - told > 300) { told = t; a.runOnUiThread { if (counting > 0 && dlg.isShowing) basketBar() } } }
                        val id = q.getString(0); val n = q.getString(1) ?: continue
                        if (n.startsWith(".")) continue                                   // hidden files stay
                        if (q.getString(2) == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) walk(id, "$path/$n", depth + 1)
                        else got += Triple(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id), "$path/$n", if (q.isNull(3)) 0L else q.getLong(3))
                    } } } catch (_: Exception) { trouble = true }
            }
            val top = try { cr.query(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, root), arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { q -> if (q.moveToFirst()) q.getString(0) else null } } catch (_: Exception) { null }
            walk(root, Saver.clean(top ?: "Folder"), 0)
            a.runOnUiThread {
                counting--
                if (got.isEmpty()) { if (dlg.isShowing) basketBar(); android.widget.Toast.makeText(a, "That folder is empty (or Android kept it private)", android.widget.Toast.LENGTH_LONG).show(); return@runOnUiThread }
                got.forEach { (u, path, size) -> Hub.paths[u] = path; if (size > 0) Hub.known[u] = Hub.Item(u, path, size, Saver.mimeOf(path)) else Hub.known.remove(u); basket[u] = Pick(path, size, "folder") }
                android.widget.Toast.makeText(a, "${got.size} files · ${mb(got.sumOf { it.third })} added" + if (trouble) ". Some of that folder didn't fit or couldn't be read" else "", android.widget.Toast.LENGTH_LONG).show()
                if (dlg.isShowing) { if (gallery != null) { tabNames(); basketBar() } else fill() }
            }
        }
    }
    fun add(req: Int, uris: List<Uri>) {
        val kind = when (req) { REQ_PHOTOS -> "photos"; REQ_VIDEOS -> "videos"; else -> "files" }
        Server(a, {}, {}).describe(uris).forEach { basket[it.uri] = Pick(it.name, it.size, kind) }
        if (dlg.isShowing) fill()
    }
}
