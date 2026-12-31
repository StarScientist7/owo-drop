package com.owo.drop

// NEW PHONE? MOVE IN (STAR, 2026-12-23; levels with SHAREit/Xender phone clone, no ads, resumes big moves).
// Old phone: everything ticked (apps, music, documents; photos through Android's picker until Play's photo declaration),
// then the usual drop code. New phone: Catch › scan (no DROP yet? the drop page hands it over). Caught apps install one after another.
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import kotlin.concurrent.thread

class Mover(private val a: Activity, private val pickPhotos: () -> Unit, private val pickDocs: () -> Unit, private val start: (List<Uri>) -> Unit) {
    companion object { @Volatile var moving = false }     // the drop is a move: the new phone hears "Welcome to your new phone"
    private var apps = true; private var music = true
    private val extra = LinkedHashMap<Uri, String>()       // photos/videos/documents added through Android's pickers
    private var appList: List<AppKit.App>? = null; private var songs: List<Pair<Uri, Long>>? = null
    private val dlg = android.app.Dialog(a, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
    fun close() = dlg.dismiss()
    private lateinit var box: LinearLayout
    private fun dpi(v: Int) = a.dpi(v)
    private fun text(s: String, sp: Float, color: Int, tf: android.graphics.Typeface? = null) = TextView(a).apply { text = s; textSize = sp; setTextColor(color); typeface = tf ?: MED }
    private fun mb(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else if (b >= 1L shl 20) "%.0f MB".format(b / 1048576.0) else "${maxOf(1, b / 1024)} KB"
    private val musicOk get() = a.checkSelfPermission(if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun show() {
        box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.sky); setPadding(dpi(20), dpi(40), dpi(20), dpi(20)) }
        box.clearNav(); dlg.setContentView(android.widget.ScrollView(a).apply { setBackgroundColor(Pal.sky); addView(box) })
        dlg.window?.wearSky(); load(); fill(); dlg.show()
    }
    /** day turned to night (or back) while it was open */
    fun repaint() { if (dlg.isShowing) { box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.sky); setPadding(dpi(20), dpi(40), dpi(20), dpi(20)) }
        box.clearNav(); dlg.setContentView(android.widget.ScrollView(a).apply { setBackgroundColor(Pal.sky); addView(box) }); dlg.window?.wearSky(); fill() } }
    private fun load() = thread {
        val l = try { AppKit.list(a).filter { it.pkg != a.packageName } } catch (_: Exception) { emptyList() }
        val s = if (musicOk) try { a.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.SIZE), "${MediaStore.Audio.Media.SIZE} > 50000", null, null)?.use { q ->
            generateSequence { if (q.moveToNext()) android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, q.getLong(0)) to q.getLong(1) else null }.toList() } } catch (_: Exception) { null } else null
        a.runOnUiThread { appList = l; songs = s ?: emptyList(); if (dlg.isShowing) fill() }
    }
    fun refreshMusic() { songs = null; load() }
    fun added(uris: List<Uri>) { Server(a, {}, {}).describe(uris).forEach { extra[it.uri] = it.name }; if (dlg.isShowing) fill() }

    private fun fill() {
        box.removeAllViews()
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("New phone? Move in ✈", 23f, Pal.navy, HEAD), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(text("✕", 22f, Pal.navy, HEAD).apply { setPadding(dpi(12), dpi(4), dpi(4), dpi(4)); contentDescription = "Close"; setOnClickListener { dlg.dismiss() } })
        box.addView(head)
        box.addView(text("This is the OLD phone. Pick what moves, then the new phone taps Catch and scans. No data, no cable.", 13.5f, Pal.ink2).apply { setPadding(0, dpi(6), 0, dpi(10)) })
        fun line(title: String, sub: String, on: Boolean?, act: String?, go: () -> Unit) = box.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; background = a.round(Pal.white, 20f, Pal.edge, 1f); setPadding(dpi(16), dpi(14), dpi(12), dpi(14))
            addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(text(title, 16f, Pal.navy, HEAD)); addView(text(sub, 12.5f, Pal.ink2)) }, LinearLayout.LayoutParams(0, -2, 1f))
            if (on != null) addView(Switch(a).apply { isChecked = on; setOnCheckedChangeListener { _, _ -> go() } })
            else addView(text(act ?: "", 14f, Pal.WHITE, HEAD).apply { background = a.round(Pal.dropCard, 99f); setPadding(dpi(14), dpi(8), dpi(14), dpi(8)); setOnClickListener { go() } })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
        val al = appList; val sl = songs
        line("Apps", if (al == null) "Counting…" else "${al.size} apps · ${mb(al.sumOf { it.size })} · they tap Install for each", apps, null) { apps = !apps; fill() }
        if (musicOk) line("Music", if (sl == null) "Counting…" else "${sl.size} songs · ${mb(sl.sumOf { it.second })}", music, null) { music = !music; fill() }
        else line("Music", "Allow DROP to see your music (music only)", null, "Allow") { a.requestPermissions(arrayOf(if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE), Picker.REQ_MUSIC) }
        val pics = extra.count { (u, n) -> n.matches(Regex("(?i).*\\.(jpe?g|png|heic|webp|gif|mp4|mkv|3gp|mov|webm)$")) }
        line("Photos & videos", if (pics == 0) "Pick from your gallery (about 100 at a time)" else "$pics picked · add more", null, "Add") { pickPhotos() }
        line("Documents & more", "Files, APKs, anything. Contacts: Contacts app › Export (.vcf), then add that file here", null, "Add") { pickDocs() }
        val total = (if (apps) al?.sumOf { it.size } ?: 0 else 0) + (if (music && musicOk) sl?.sumOf { it.second } ?: 0 else 0)
        box.addView(text("Moving ${mb(total)}${if (extra.isNotEmpty()) " + ${extra.size} picked" else ""}. Big moves keep going if the connection blinks.", 13f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(16), 0, 0) })
        box.addView(text("Start moving ›", 17f, Pal.WHITE, HEAD).apply {
            gravity = Gravity.CENTER; background = a.round(Pal.dropCard, 99f); setPadding(0, dpi(15), 0, dpi(15))
            setOnClickListener {
                val uris = ArrayList<Uri>()
                if (apps) al?.forEach { uris += AppKit.items(it) }
                if (music && musicOk) sl?.forEach { uris += it.first }
                uris += extra.keys
                if (uris.isEmpty()) { android.widget.Toast.makeText(a, "Tick something to move first", android.widget.Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                moving = true; dlg.dismiss(); start(uris)
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(14) })
        box.addView(text("New phone has no OWO DROP yet? It scans with its camera: the page offers DROP itself, no internet.", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(10), 0, 0) })
    }
}
