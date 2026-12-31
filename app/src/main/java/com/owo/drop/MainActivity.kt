package com.owo.drop

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.TelephonyManager
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanOptions
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var root: SkyView
    private var screen = "home"          // home, drop, catch, catchhost, joining, sheet, catching, sending
    private var dyn: LinearLayout? = null // the part of the screen that refreshes with progress
    private var owo: Pilot? = null
    private var step2 = false
    private val qrCache = HashMap<String, Bitmap>()
    private val shownOffers = HashSet<String>()
    private var afterPick: String = "drop" // what picked files are for: "drop" (share) or "send" (to a phone in catch mode)
    private var afterPerms: (() -> Unit)? = null
    private val listener = { refresh() }
    private var landedShown = false
    private var scroll: ScrollView? = null
    private var dropCardV: View? = null; private var catchCardV: View? = null; private var partyV: View? = null; private var toolsV: View? = null
    // THE RADAR (STAR, 2026-12-28): Drop -> who -> what -> gone. Picks are never lost: they wait here until something lands or Home shows.
    private var waiting: List<Uri> = emptyList()        // files picked, looking for someone to give them to
    private var words = ""                              // or a note, shared from another app
    private var sentWords = ""; private var prep = 0
    private var aim: Dev? = null                        // tapped on the radar, files being chosen
    private var noteAim = false; private var scanning = false
    private var radar: RadarView? = null; private var radarSlot: LinearLayout? = null; private var radarSig = ""; private var radarAt = 0L; private var wifiWas = false
    private var autoCatch: Pair<Int, Long>? = null      // already said yes to exactly this many files and bytes: don't ask twice
    private var updSlot: FrameLayout? = null
    private var wasWelcomed = false
    private var shownDark = false
    private var forcedNight: Boolean? = null
    companion object { private var firstRun: Boolean? = null }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (BuildConfig.DEBUG && intent.hasExtra("night")) forcedNight = intent.getBooleanExtra("night", false)   // test hook: preview a theme without touching the phone's setting
        Pal.sync(this)
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        root = SkyView(this); setContentView(root)
        screen = when (Hub.mode) { "drop" -> "drop"; "catch" -> "catchhost"; "party" -> "party"; "join" -> if (DropService.joinedInfo?.optString("mode") == "party") "partyguest" else "joining"; else -> "home" }
        if (firstRun == null) firstRun = !Tour.welcomed(this)   // once per app session: a rebuilt screen is not a "second launch"
        wasWelcomed = firstRun == false
        show(screen)
        // Android hands the old share over again when it rebuilds a closed screen: those files are in Hand already, and may be long gone
        val old = b != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        handle(intent, old)
        val back = b?.getBoolean("radar") == true
        fun found() { if (isDestroyed || screen != "home") return; if (back && !Hand.empty && Hub.mode == "") inHand() else handStrip() }
        if (back && !Hand.empty) root.post { found() }
        Hand.load(this) { runOnUiThread { found() } }
        if (screen == "home") root.postDelayed({ if (screen == "home" && !isFinishing) welcomeOrTip() }, 900)
    }
    /** Day flight / night flight: the phone switched theme while OWO DROP was open */
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if (forcedNight != null) return
        Pal.sync(this)
        if (Pal.dark != shownDark) { show(screen); picker?.repaint(); mover?.repaint(); history?.repaint() }
    }
    override fun onSaveInstanceState(b: Bundle) { super.onSaveInstanceState(b); b.putBoolean("radar", screen == "radar" && (waiting.isNotEmpty() || words.isNotEmpty())) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }
    override fun onResume() {
        PcKit.refresh(this); AppKit.resume(this); if (Hub.mode == "" || Hub.mode == "catch") Nearby.start(this)            // keeps the Windows copy of DROP for PC fresh (unmetered only)
        super.onResume(); picker?.back(); finger = false; Hub.listen(listener); Lan.start(this); refresh()
        Updater.resume(this); Love.onReply = { Kit.reply(this, it) }; Love.resume(this)
        if (screen == "radar" || screen == "ready") { root.removeCallbacks(radarTick); root.post(radarTick) }
        if (screen == "home") { nudges(); Hand.recheck(this) { runOnUiThread { if (!isDestroyed) handStrip() } } }
        root.postDelayed({ if (!isDestroyed) Picker.warm(this) }, 1500)
        Updater.check(this, Kit.REPO, false) { r -> updStrip(); if (screen == "home") r?.let { offerUpdate(it) } }
    }
    // nearby discovery only while DROP is on screen (a drop to a nearby phone keeps announcing until it ends)
    override fun onPause() {
        val back = aim != null || scanning          // choosing files or scanning a code: gone for a moment, stay visible
        if (nearTo == null || Hub.mode != "drop") { if (back) Nearby.stopIn(180_000) else Nearby.stop() }
        root.removeCallbacks(radarTick); Lan.stopWhenIdle(if (back) 180 else 60); Hub.unlisten(listener); Love.onReply = null; Love.pause(this); super.onPause() }

    // ------------------------------------------------------------------ the OWO kit
    /** one gentle thing at a time on Home: sorry-note after a crash, friend cheer, invite ask, or a tip ask */
    private fun nudges() {
        val v = root; var ks = 0
        if (Crash.unseen(this)) v.post { if (!isFinishing) Kit.crash(this) }
        else if (wasWelcomed && Love.newKeepsake(this).also { ks = it } > 0) v.post { if (!isFinishing) Kit.keepsake(this, ks) }
        else if (Love.newFriends(this) > 0) v.post { if (!isFinishing) Kit.cheer(this) }
        else if (wasWelcomed && Love.shouldAskInvite(this)) v.post { if (!isFinishing && screen == "home") Kit.inviteAsk(this) }
        else if (wasWelcomed && !WhatsNew.shownNow && TipJar.due(this)) v.post { if (!isFinishing && screen == "home") Kit.tip(this) }
        else if (wasWelcomed && !WhatsNew.shownNow) Love.shareNudge(this)?.let { line -> v.postDelayed({ if (!isFinishing) owo?.say(line) }, 1800) }
    }
    private fun offerUpdate(r: Updater.Release) = Kit.offerUpdate(this, r) { updStrip() }
    private fun updStrip() {
        val slot = updSlot ?: return
        slot.removeAllViews()
        val r = Updater.available(this) ?: return
        slot.addView(Kit.updateStrip(this, r) { offerUpdate(r) }, FrameLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
    }
    private var handSlot: FrameLayout? = null
    /** files that never landed are still in hand: one tap and they are back on the radar */
    private fun handStrip() { val slot = handSlot ?: return; slot.removeAllViews(); if (screen != "home") return
        if (Hand.lost > 0) { val n = Hand.lost; Hand.lost = 0; say(if (n == 1) "One file went back to its app. Share it again to drop it." else "$n files went back to their app. Share them again to drop them.") }
        if (Hand.empty || Hub.mode != "") return
        slot.addView(handCard(Hand.uris, Hand.note, home = true) { Hand.clear(this); slot.removeAllViews() }.apply { isClickable = true; contentDescription = "Still in hand. Tap to drop"; setOnClickListener { inHand() } }, FrameLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) }) }
    /** what is about to be dropped: little pictures, how many, how big, and ✕ to let go of it */
    private fun handCard(us: List<Uri>, note: String, home: Boolean = false, onAdd: (() -> Unit)? = null, onDrop: () -> Unit): View {
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(12), dpi(10), dpi(4), dpi(10)); background = round(Pal.glass, 20f, Pal.edge, 1f) }
        val pics = row(); r.addView(pics)
        val mid = col(0, 0, 0, 0)
        val n = us.size; val a = text(if (n == 0) note.lineSequence().first() else "$n ${if (n == 1) "file" else "files"}" + (if (home) " still in hand" else ""), 15f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val b = text(if (n == 0) (if (home) "Note still in hand · tap to send it" else "Note · ready to go") else if (home) "Tap to pick who gets ${if (n == 1) "it" else "them"}" else "Getting ready…", 12.5f, Pal.ink2).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        mid.addView(a); mid.addView(b); r.addView(mid, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dpi(if (n > 0) 6 else 4) })
        if (onAdd != null) r.addView(text("+ Add", 14f, Pal.rust, HEAD).apply { gravity = Gravity.CENTER; setPadding(dpi(10), 0, dpi(8), 0); isClickable = true; contentDescription = "Add more files"; setOnClickListener { onAdd() } }, lp(-2, dpi(44)))
        r.addView(text("✕", 17f, Pal.ink2, HEAD).apply { gravity = Gravity.CENTER; isClickable = true; contentDescription = if (n == 0) "Let go of this note" else "Let go of these files"; setOnClickListener { onDrop() } }, lp(dpi(44), dpi(44)))
        us.take(3).forEach { u -> val v = FrameLayout(this).apply { background = round(Pal.track, 10f); clipToOutline = true }
            pics.addView(v, lp(dpi(40), dpi(40)).apply { marginEnd = dpi(4) })
            Thread { val it = Server(this, {}, {}).describe(listOf(u), wait = false)[0]; val bm = Thumbs.local(this, it.uri, it.mime)
                runOnUiThread { if (bm != null) v.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(bm) }, FrameLayout.LayoutParams(-1, -1))
                    else { val (k, tint) = kindOf(it.mime, it.name); v.background = round(tint, 10f); v.addView(text(k, 10f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER; letterSpacing = 0.04f }, FrameLayout.LayoutParams(-1, -1)) } } }.start() }
        if (n > 0) Thread { val its = Server(this, {}, {}).describe(us); val size = its.sumOf { it.size.coerceAtLeast(0) }
            runOnUiThread { if (n == 1) a.text = its[0].name.substringAfterLast('/'); if (!home) b.text = mb(size) + (if (n == 1) "" else " · ready to go") else b.text = "${if (n == 1) "Still in hand · " else ""}${mb(size)} · tap to drop" } }.start()
        return r
    }
    /** the devices that get in without a question, and the way to take that back */
    private fun passes() { val l = Trust.passes(this).reversed()
        ask("Always let in", if (l.isEmpty()) "Nobody yet. When someone joins your drop, tap \"Always let them in\" and OWO stops asking about them." else "These get into your drops without a question. Tap one to take that back.",
            *l.map { x -> Choice("${x.name.replaceFirstChar { it.uppercase() }} · ${android.text.format.DateFormat.getDateFormat(this).format(x.since)}  ✕") { Trust.forget(this, x.id); passes() } }.toTypedArray(), Choice("Done", true)) }
    private fun about() = Kit.about(this, onPasses = { passes() }, onTour = { tour() }, onUpdate = { Kit.checkNow(this) { offerUpdate(it) } }, onShare = { Kit.share(this) }, onLook = { show(screen); Widgets.refresh(this) })
    /** first open: welcome + tour; later: What's new once after an update, or now and then a tip */
    private fun welcomeOrTip() {
        if (!Tour.welcomed(this)) { WhatsNew.mark(this); Tour.welcome(this, "OWO DROP") { tour() }; return }
        if (WhatsNew.due(this)) { Kit.whatsNew(this); return }
    }
    private fun tour() {
        if (screen != "home") show("home")
        val sc = scroll ?: return
        sc.post { sc.smoothScrollTo(0, 0); Tour.run(this, sc, listOf(
            Stop("drop", "Tap Drop and the radar shows who has OWO DROP open. Tap them, pick photos, videos, apps or whole folders, done. No data, no internet.", { listOfNotNull(dropCardV) }),
            Stop("catch", "Getting files? Tap Catch and you show up on your friend's radar. No OWO DROP on their phone? Show them your code instead.", { listOfNotNull(catchCardV) }),
            Stop("party drop", "At a party, wedding or class trip: everyone adds their pics to one album and gets everyone else's. No more \"send me the pics\".", { listOfNotNull(partyV) }),
            Stop("keepsakes", "Friends who type your invite code earn you keepsakes: 5 friends get you the Silver Pin, 20 get you the Gold Crown plus First Class. Your code and how close you are live under the paper plane.", { listOfNotNull(toolsV) }),
            Stop("share and  i ", "The paper plane shares OWO DROP with a friend. The  i  holds updates, back up, Support OWO and this tour again.", { listOfNotNull(toolsV) }))) }
    }

    // ------------------------------------------------------------------ entry points
    private fun handle(i: Intent?, old: Boolean = false) {
        i ?: return
        try { i.hasExtra("x") } catch (_: Exception) { i.replaceExtras(null as Bundle?) }      // another app packed something Android can't open: its files may still be in the ClipData
        if (i.getStringExtra("owo_widget") == "catch") { i.removeExtra("owo_widget"); if (Hub.mode == "") show("ready"); return }
        if (!old) Hand.shared(this, i)?.let { (us, note) -> val media = i.type?.let { it.startsWith("image/") || it.startsWith("video/") } == true; i.action = null; shared(us, note, media) }
        if (BuildConfig.DEBUG) i.getStringExtra("sharealbum")?.let { b -> i.removeExtra("sharealbum"); val l = ArrayList<Uri>(); val base = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI      // test hook: a whole album shared the way a gallery does
            contentResolver.query(base, arrayOf("_id"), "bucket_display_name=?", arrayOf(b), null)?.use { q -> while (q.moveToNext()) l += android.content.ContentUris.withAppendedId(base, q.getLong(0)) }
            startActivity(Intent(Intent.ACTION_SEND_MULTIPLE).setClass(this, MainActivity::class.java).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, l)) }
        if (BuildConfig.DEBUG && i.getBooleanExtra("selfcatch", false)) { i.removeExtra("selfcatch"); Hub.knock(NetUtil.GO_IP, "Myself").first.state = "yes"; Thread {      // test hook: this phone catches its own drop, over the direct road's code
            val fs = org.json.JSONArray().apply { Hub.items.forEach { put(org.json.JSONObject().put("name", it.name).put("size", it.size).put("mime", it.mime)) } }; val t0 = System.currentTimeMillis()
            val n = Catcher.catchAll(this, null, fs, "Myself") { false }
            android.util.Log.i("OwoDrop", "selfcatch $n of ${fs.length()} in ${System.currentTimeMillis() - t0} ms, full=${Hub.xfers.any { it.incoming && it.full }}") }.start() }
        if (BuildConfig.DEBUG && i.getBooleanExtra("selfinfo", false)) { i.removeExtra("selfinfo"); Thread {      // test hook: this phone knocks on its own door, the way a catching phone does
            val t0 = System.currentTimeMillis(); var n = 0; val r = try { var j: org.json.JSONObject? = null; while (j == null && n < 4) { n++; j = Catcher.info(this, null) }; "files=${j?.optJSONArray("files")?.length()} pass=${j?.has("pass")}" } catch (e: Exception) { e.javaClass.simpleName }
            android.util.Log.i("OwoDrop", "selfinfo $r after $n asks, ${System.currentTimeMillis() - t0} ms") }.start() }
        val testParty = i.hasExtra("party")
        if (BuildConfig.DEBUG && i.hasExtra("allcloud")) { Gallery.allCloud = i.getBooleanExtra("allcloud", false); Gallery.slow = i.getIntExtra("slow", 0).toLong(); Gallery.noNet = i.getBooleanExtra("nonet", false) }   // test hooks: cloud-only photos
        if (BuildConfig.DEBUG) i.getStringExtra("pcurl")?.let { PcKit.url = it }   // test hook: a pretend GitHub
        if (BuildConfig.DEBUG && i.hasExtra("oldgallery")) Gallery.off = i.getBooleanExtra("oldgallery", false)   // test hook: the "Open gallery" card of older phones
        if (BuildConfig.DEBUG && i.hasExtra("gap")) Nearby.gap = i.getIntExtra("gap", 8_000).toLong().also { Nearby.hold = i.getBooleanExtra("hold", true) }   // test hook: how soon to search again
        if (BuildConfig.DEBUG && i.getBooleanExtra("testfiles", false)) { i.removeExtra("testfiles"); Thread {   // test hook: files made inside the test copy's own folder
            val dir = java.io.File(getExternalFilesDir(null), "test").apply { mkdirs() }
            val huge = i.getBooleanExtra("huge", false); val big = java.io.File(dir, if (huge) "huge-test.bin" else "big-test.bin"); if (!big.exists()) big.outputStream().use { o -> val r = java.util.Random(7); val b = ByteArray(1 shl 20); repeat(if (huge) 700 else 60) { r.nextBytes(b); o.write(b) } }
            val pic = java.io.File(dir, "sky photo.jpg"); if (!pic.exists()) pic.outputStream().use { o -> Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Pal.sky) }.compress(Bitmap.CompressFormat.JPEG, 90, o) }
            val note = java.io.File(dir, "note.txt"); note.writeText("OWO DROP test note\n")
            val us = listOf(big, pic, note).map { Uri.fromFile(it) }
            runOnUiThread { if (testParty) root.postDelayed({ picked(us, "party") }, 4000) else picked(us, if (i.hasExtra("radar")) "drop" else "code") } }.start() }
        if (BuildConfig.DEBUG) i.getStringExtra("party")?.let { name -> i.removeExtra("party"); Hub.partyName = name; needPerms { DropService.host(this, "party"); show("party") } }
        if (BuildConfig.DEBUG) i.getStringExtra("join")?.let { i.removeExtra("join"); scanned(it) }   // test hook: skip the camera
    }

    @Deprecated("Activity result") override fun onActivityResult(r: Int, code: Int, data: Intent?) {
        if (Kit.backupResult(this, r, code == RESULT_OK, data?.data) { show("home") }) return
        super.onActivityResult(r, code, data)
        if (r == 30) scanning = false
        if (r == 30 && code == Scan.SHOW_MINE) { catchHost(); return }     // "they don't have OWO DROP": show this phone's code
        if (code != RESULT_OK || data == null) return
        if (moverReq && (r == 10 || r == 11)) { moverReq = false
            mover?.added(data.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } } ?: listOfNotNull(data.data)); return }
        if (r == Picker.REQ_FOLDER) { data.data?.let { picker?.addFolder(it) }; return }
        if (r == Picker.REQ_PHOTOS || r == Picker.REQ_VIDEOS || r == Picker.REQ_FILES) {
            picker?.add(r, data.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } } ?: listOfNotNull(data.data)); return }
        when (r) {
            12 -> picked(data.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } } ?: listOfNotNull(data.data), "party")
            10, 11 -> picked(data.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } } ?: listOfNotNull(data.data), afterPick)
            30 -> data.getStringExtra("SCAN_RESULT")?.let { scanned(it) }
            40 -> data.data?.let { u -> try { Saver.setTree(this, u); say("Caught files now land in ${Saver.where(this)}.") } catch (_: Exception) { say("That folder won't let OWO DROP save there. Try another.") }; about() }
        }
    }

    /** another app shared [us] (or words) with DROP. Straight to the radar with them, whatever was on screen; anything still running is asked about, never run over */
    private fun shared(us: List<Uri>, note: String, media: Boolean) {
        if (us.isEmpty() && note.isEmpty()) return say("That app didn't hand over anything OWO DROP can send.")
        picker?.close(); history?.close(); mover?.close(); Tour.back(); lastSheet?.get()?.let { if (it.isShowing) it.dismiss() }
        fun go() { Hand.take(this, us, note, true); inHand() }
        fun later(s: String) { Hand.take(this, us, note, true); say(s) }
        val what = if (us.isEmpty()) "Your note" else if (us.size == 1) "Your file" else "Your ${us.size} files"
        val moving = Hub.xfers.any { it.state == "go" } || Lan.busy()
        when {
            Hub.mode == "party" || screen == "partyguest" ->
                if (us.isNotEmpty() && media) ask("Add ${if (us.size == 1) "it" else "all ${us.size}"} to the party?", "Everyone here can get them.", Choice("Add to the party", true) { DropService.running?.partyAdd(us) }, Choice("Keep for later") { later("Safe in hand. Find them on Home after the party.") })
                else later("$what will wait on Home until the party is over.")
            screen == "sending" && Hub.mode == "join" && !sendStarted && !moving -> { Hand.take(this, us, note, true); waiting = us; words = note; giveJoined() }      // they are already waiting for something from this phone
            moving && us.isNotEmpty() && flying() != null -> { val who = flying()!!
                ask("Add ${if (us.size == 1) "it" else "all ${us.size}"} to this drop?", "${if (us.size == 1) "It joins" else "They join"} the queue${if (who.isEmpty()) "" else " for $who"}. Nobody is asked twice.", Choice("Add to this drop", true) { join(us) }, Choice("For someone else") { later("$what will wait on Home.") }) }
            moving -> ask("Files are still flying", "$what can go next. Nothing gets lost.", Choice("Let them land first", true) { later("$what will wait on Home.") },
                Choice(if (us.isEmpty()) "Stop, send this now" else "Stop, drop these now") { stopAll(); go() })
            Hub.mode == "join" -> later("$what will wait on Home. Finish this one first.")
            Hub.mode != "" -> { stopAll(); go() }      // an open code nobody is using
            else -> go()
        }
    }
    /** the drop on its way out that more files can still join, or null */
    private fun flying() = if (Hub.mode == "drop" && Hub.xfers.any { it.state == "go" }) "" else (Lan.out ?: DropService.running?.out)?.takeIf { it.open && screen == "sending" }?.let { Hub.peerName }
    /** more files for the drop that is already flying: same drop, nobody is asked twice */
    private fun join(us: List<Uri>) {
        if (Hub.mode == "drop") return hostCode(us)
        val o = (Lan.out ?: DropService.running?.out)?.takeIf { it.open } ?: return run { waiting = us; Hand.take(this, us); say("That drop just ended. Pick who gets ${if (us.size == 1) "this one" else "these"}."); show("radar") }
        Hand.take(this, (Hand.uris + us).distinct()); say(if (us.size == 1) "Joined the queue. No need to ask again." else "${us.size} files joined the queue. No need to ask again.")
        Thread { if (!o.add(Server(this, {}, {}).describe(us))) runOnUiThread { Hand.take(this, us); waiting = us; say("That drop just ended. Pick who gets ${if (us.size == 1) "this one" else "these"}."); show("radar") } }.start()
    }
    private fun stopAll() { if (DropService.running != null || Hub.mode != "") DropService.stop(this); Lan.cancel(); Hub.reset(); Mover.moving = false }
    /** the radar, with what is in hand */
    private fun inHand() { waiting = Hand.uris; words = Hand.note; show("radar") }
    /** the phone we joined takes files or a note: give it what is in hand */
    private fun giveJoined() { noteMode = waiting.isEmpty() && words.isNotEmpty(); sendStarted = waiting.isNotEmpty() || noteMode; show("sending")
        if (noteMode) { sentWords = words; DropService.running?.sendNote(words) } else if (sendStarted) DropService.running?.sendNow(waiting) }

    private fun picked(uris: List<Uri>, forWhat: String) {
        if (uris.isEmpty()) return
        if (forWhat == "join") return join(uris)
        if (forWhat == "more") { waiting = (Hand.uris + uris).distinct(); words = ""; Hand.take(this, waiting); show("radar"); return }
        if (forWhat != "party") { words = ""; Hand.take(this, if (Hub.mode == "drop") (Hand.uris + uris).distinct() else uris) }
        if (forWhat == "send") { sendStarted = true; show("sending"); DropService.running?.sendNow(uris); return }
        if (forWhat == "dev") { val d = aim; aim = null; if (d != null) sendTo(d, uris) else { waiting = uris; show("radar") }; return }
        if (forWhat == "party") { DropService.running?.partyAdd(uris); return }
        if (forWhat == "code" || Hub.mode != "") hostCode(uris) else { waiting = uris; show("radar") }      // shared from the gallery, moving in, passing on: who gets it?
    }

    /** opens this phone's drop network with [uris] in it (and its code on screen). More files join a drop that is already open. */
    private fun hostCode(uris: List<Uri>) {
        val more = Hub.mode == "drop"
        if (!more) waiting = uris
        needPerms { if (wifiIsOn()) {
            if (!more) { Hub.xfers.clear(); landedShown = false; Hub.status = "Getting your files ready…"; step2 = false; show("drop") }
            val my = ++prep
            Thread { val items = Server(this, {}, {}).describe(uris)       // hundreds of files take a moment: the screen must not freeze meanwhile
                runOnUiThread { if (my != prep || isDestroyed) return@runOnUiThread
                    Hub.items = if (more) (Hub.items + items).distinctBy { it.uri } else items
                    if (!more) Nearby.askFirst = nearTo
                    DropService.host(this, "drop"); step2 = false; if (screen != "drop") show("drop") else refresh() } }.start() } else if (!more) show("radar") }
    }

    /** phones go direct (many times faster than through a router); computers and older DROPs go over the Wi-Fi both are on */
    private fun sendTo(d: Dev, uris: List<Uri>) {
        if (d.near != null && !(d.near.old && d.lan != null)) { waiting = uris; nearTo = d.near; nearLan = d.lan; hostCode(uris) }
        else d.lan?.let { lanSend(it, uris) }
    }
    private fun lanSend(p: Lan.Peer, uris: List<Uri>) {
        waiting = uris; nearTo = null; nearLan = null
        Hub.xfers.clear(); landedShown = false; noteMode = false; show("sending"); Lan.send(this, p, uris)
    }
    /** back to the radar with the files still in hand */
    private fun again(uris: List<Uri>) { if (DropService.running != null) DropService.stop(this); Lan.cancel(); Hub.reset(); waiting = uris; words = ""; Hand.take(this, uris); show("radar") }

    private fun scanned(qr: String) {
        val w = Hub.parseWifi(qr)
        when {
            w == null && qr.startsWith("http://${NetUtil.GO_IP}") -> say("That's code ②, for phones without OWO DROP. Scan code ① instead.")
            w == null || !w.first.startsWith("DIRECT-") || !w.first.contains("OWO") -> say("That's not an OWO DROP code.")
            else -> needPerms { if (wifiOn()) { landedShown = false; errBox?.dismiss(); errBox = null; DropService.join(this, w.first, w.second); show("joining") } }
        }
    }

    private fun pickParty() {
        val i = Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
        try { startActivityForResult(i, 12) } catch (_: Exception) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*")); addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, 12)
        }
    }

    private fun startParty() {
        val first = NetUtil.deviceName(this).substringBefore(' ').substringBefore('\'').take(14)
        val box = field("Party name", "$first's party").apply { setSelectAllOnFocus(true) }
        ask("Name your party", "Friends see this name. Their pics land in Pictures › OWO DROP › (this name).",
            Choice("Start the party", true) {
                Hub.partyName = Saver.clean(box.text.toString().trim().ifBlank { "Party" }).take(40)
                needPerms { if (wifiOn()) { DropService.host(this, "party"); step2 = false; show("party") } }
            }, Choice("Not now"), extra = box, typing = true)
    }

    private var picker: Picker? = null
    private var mover: Mover? = null; private var moverReq = false
    private var history: ShelfView? = null
    /** HISTORY: everything caught and sent */
    private fun shelf() { history = ShelfView(this, { parts -> AppKit.install(this, parts) }, { uris -> picked(uris, "drop") },
        askClear = { yes -> ask("Clear your history?", "Only the list goes. The files stay right where they are.", Choice("Clear the list", true) { yes() }, Choice("Keep it")) },
        onClose = { history = null; if (screen == "home") show("home") }) {
        val u = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2FOWO%20DROP")
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "vnd.android.document/directory").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (_: Exception) { try { startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) } catch (_: Exception) { say("Open Files › Download › OWO DROP") } }
    }.also { it.show() } }
    private fun galleryForMove() {
        val i = Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
        try { startActivityForResult(i, 10) } catch (_: Exception) { files() }
    }
    /** the tabbed picker (Apps · Photos · Videos · Music · Files), one basket, one drop */
    private fun pick(forWhat: String) {
        afterPick = forWhat
        val to = if (forWhat == "dev") aim else null
        picker = Picker(this, onClose = { if (picker != null) { picker = null; if (forWhat == "dev") aim = null } },
            title = if (to != null) "Dropping to ${to.name}" else "What are you dropping?") { uris -> picker = null; picked(uris, forWhat) }.also { it.show() }
    }
    private fun files() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, 11)

    /** this phone shows a code so anyone can send to it (with or without OWO DROP) */
    private fun catchHost() = needPerms { if (wifiOn()) { DropService.host(this, "catch"); step2 = false; show("catchhost") } }
    private fun scan(sending: Boolean = false) {
        scanning = true
        val o = ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Scan the code on their screen")
            .setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(Scan::class.java)
        startActivityForResult(o.createScanIntent(this).putExtra("sending", sending), 30)
    }

    // ------------------------------------------------------------------ permissions and Wi-Fi
    private fun needPerms(then: () -> Unit) {
        val want = mutableListOf(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { then(); return }
        afterPerms = then; requestPermissions(missing.toTypedArray(), 40)
    }
    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) {
        if (r == Picker.REQ_MUSIC) { picker?.musicResult(); mover?.refreshMusic(); return }
        if (r == Picker.REQ_SHOTS) { picker?.shotsResult(); return }
        if (r != 40) return
        val wifiPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(wifiPerm) == PackageManager.PERMISSION_GRANTED) afterPerms?.invoke()
        else say("OWO DROP needs \"Nearby devices\" to open its own little network. It never uses your location.")
        afterPerms = null
    }
    private fun wifiOn(): Boolean {
        if (getSystemService(WifiManager::class.java).isWifiEnabled) return true
        ask("Switch Wi-Fi on", "OWO DROP makes its own network, so Wi-Fi just needs to be on. You don't have to connect to anything.",
            Choice("Open Wi-Fi", true) { startActivity(Intent(Settings.Panel.ACTION_WIFI)) }, Choice("Not now"))
        return false
    }

    // ------------------------------------------------------------------ screens
    private fun show(s: String) {
        if (s != "drop") prep++      // left while files were being measured: that drop is off
        screen = s; root.removeAllViews(); dyn = null; owo = null; radar = null; radarSlot = null; root.removeCallbacks(radarTick)
        forcedNight?.let { Pal.set(it) } ?: Pal.sync(this); shownDark = Pal.dark
        val partySky = s == "party" || s == "partyguest"
        root.night(partySky); root.retheme()
        @Suppress("DEPRECATION") run {
            val f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                (if (Pal.dark || partySky) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
            if (window.decorView.systemUiVisibility != f) window.decorView.systemUiVisibility = f
        }
        window.apply { if (s == "home" || s == "catch") clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        val page = col(22, 0, 22, 28)
        val scroll = ScrollView(this).also { this.scroll = it }.apply { isFillViewport = true; addView(page); setOnApplyWindowInsetsListener { v, ins -> v.setPadding(0, ins.systemWindowInsetTop + dpi(14), 0, ins.systemWindowInsetBottom); ins } }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        scroll.requestApplyInsets()
        when (s) {
            "home" -> home(page)
            "drop" -> { bar(page, "Drop zone"); strip(page, 104); dyn(page) }
            "catchhost" -> { bar(page, "Catch"); strip(page, 104); dyn(page) }
            "catch" -> catchMenu(page)
            "radar", "ready" -> radarPage(page)
            "party", "partyguest" -> { bar(page, Hub.partyName.ifBlank { "Party Drop" }, light = true); strip(page, 104); owo?.party = true; owo?.partyName = Hub.partyName; dyn(page) }
            else -> { bar(page, when (s) { "joining" -> "Catch"; "sending" -> "Drop"; else -> "Catch" }); strip(page, 170); dyn(page) }
        }
        refresh()
    }
    /** OWO's own sky strip (kept outside the refreshing part so he never restarts) */
    private fun strip(page: LinearLayout, h: Int) { page.clipChildren = false; page.clipToPadding = false      // his tail and the clouds may hang out of the strip (behind the words), never cut off
        owo = Pilot(this).also { page.addView(it, lp(-1, dpi(h))) } }
    private fun dyn(page: LinearLayout) { dyn = col(0, 0, 0, 0).also { page.addView(it, lp(-1, -2)) } }

    private fun home(page: LinearLayout) {
        waiting = emptyList(); words = ""; aim = null; noteAim = false; autoCatch = null      // this round is over; what didn't land is still in Hand
        if (Hub.mode == "") { nearTo = null; nearLan = null; Nearby.endOffer(this); Nearby.start(this) }
        val top = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val title = col(0, 0, 0, 0).apply { clipChildren = false; clipToPadding = false }
        title.addView(Wordmark(this, "OWO DROP", 30f), lp(-1, -2).apply { leftMargin = -dpi(4) })
        val moved = Stats.total(this)
        if (moved > 0) title.addView(text("${mb(moved)} dropped · zero data", 12f, Pal.navy, MED).apply { background = round(Pal.glass, 99f, Pal.edge, 1f); setPadding(dpi(11), dpi(5), dpi(11), dpi(5)) }, lp(-2, -2).apply { topMargin = -dpi(4) })
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        val tools = row()
        fun roundBtn(icon: String, what: String, go: () -> Unit) = FrameLayout(this).apply {
            background = round(Pal.glass, 99f, Pal.edge, 1f); isClickable = true; contentDescription = what; elevation = dp(3f)
            foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22000000), null, round(Color.BLACK, 99f))
            addView(Icon(context, icon, Pal.navy, 21), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)); setOnClickListener { go() }
        }
        tools.addView(roundBtn("plane", "Share OWO DROP with a friend") { Tour.used(this, "share"); Kit.share(this) }, lp(dpi(42), dpi(42)).apply { marginEnd = dpi(8) })
        tools.addView(roundBtn("info", "About, updates and support") { about() }, lp(dpi(42), dpi(42)))
        top.addView(tools); toolsV = tools
        page.addView(top)
        updSlot = FrameLayout(this).also { page.addView(it, lp(-1, -2)) }; updStrip()
        handSlot = FrameLayout(this).also { page.addView(it, lp(-1, -2)) }; handStrip()
        val skyBox = View(this).also { page.addView(it, lp(-1, dpi(230))) }
        val grid = row()
        val dropCard = bigCard("Drop", "Send files", "up", Pal.dropCard, Pal.WHITE) { show("radar") }                         // who first, then what (STAR, 2026-12-28)
        val catchCard = bigCard("Catch", "Receive files", "down", Pal.white, Pal.navy) { show("ready") }     // visible on every radar nearby; the camera is one tap away
        dropCardV = dropCard; catchCardV = catchCard
        grid.addView(dropCard, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dpi(6) })
        grid.addView(catchCard, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dpi(6) })
        page.addView(grid)
        // OWO flies over the whole Home screen: the sky box is his stage, the two card tops are his landing pads
        owo = Pilot(this).also { pl ->
            pl.scene({ rectIn(pl, skyBox) }, { listOfNotNull(rectIn(pl, dropCard), rectIn(pl, catchCard)) })
            if (BuildConfig.DEBUG && intent.getBooleanExtra("demo", false)) pl.demo = true
            root.addView(pl, FrameLayout.LayoutParams(-1, -1))
        }
        val party = row().apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(18), dpi(15), dpi(14), dpi(15)); elevation = dp(6f)
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(0xFFD9541A.toInt(), Pal.RUST, 0xFFA8360A.toInt())).apply { cornerRadius = dp(22f) }
            addView(FrameLayout(context).apply { background = round(0x2EFFFFFF, 99f); addView(Icon(context, "camera", Pal.WHITE), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)) }, lp(dpi(46), dpi(46)).apply { marginEnd = dpi(14) })
            addView(col(0, 0, 0, 0).apply {
                addView(text("Party Drop", 19f, Pal.WHITE, DISPLAY)); addView(text("Everyone's pics, one album, no data", 13f, 0xEEFFFFFF.toInt()))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Icon(context, "next", Pal.WHITE, 18))
            isClickable = true; contentDescription = "Party Drop. Everyone's pics, one album, no data"
            foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33000000), null, round(Color.BLACK, 22f))
            setOnClickListener { startParty() }
        }
        page.addView(party, lp(-1, -2).apply { topMargin = dpi(12) }); partyV = party
        // NEW PHONE? MOVE IN (STAR, 2026-12-23)
        page.addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(18), dpi(13), dpi(14), dpi(13)); background = round(Pal.glass, 22f, Pal.edge, 1f); isClickable = true
            contentDescription = "New phone? Move in. Apps, music, photos and files, no data"
            addView(col(0, 0, 0, 0).apply { addView(text("New phone? Move in", 17f, Pal.navy, HEAD)); addView(text("Apps, music, photos, files. No data, no cable", 12.5f, Pal.ink2)) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Icon(context, "next", Pal.navy, 18))
            setOnClickListener { mover = Mover(this@MainActivity, { picker = null; moverReq = true; galleryForMove() }, { moverReq = true; files() }) { uris -> mover = null; picked(uris, "drop") }.also { it.show() } }
        }, lp(-1, -2).apply { topMargin = dpi(10) })
        // HISTORY (STAR, 2026-12-28): one slim row, the whole story behind it
        val rec = Stats.recent(this)
        if (Shelf.any(this) || rec.length() > 0) {
            val last = text("", 13f, Pal.ink2).apply { gravity = Gravity.END; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
            page.addView(row().apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(18), dpi(13), dpi(14), dpi(13)); background = round(Pal.glass, 22f, Pal.edge, 1f); isClickable = true; contentDescription = "History. Everything you caught and sent"
                foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22000000), null, round(Color.BLACK, 22f))
                addView(Icon(context, "clock", Pal.navy, 20)); addView(text("History", 17f, Pal.navy, HEAD).apply { setPadding(dpi(10), 0, dpi(12), 0) })
                addView(last, LinearLayout.LayoutParams(0, -2, 1f)); addView(Icon(context, "next", Pal.navy, 18), lp(-2, -2).apply { marginStart = dpi(6) })
                setOnClickListener { shelf() } }, lp(-1, -2).apply { topMargin = dpi(10) })
            Thread { val s = Shelf.line(this).ifEmpty { rec.optJSONObject(0)?.let { "${it.optString("l")} from ${it.optString("f")}" } ?: "" }; runOnUiThread { last.text = s } }.start()
        }
        page.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        page.addView(text(footer(), 15f, Pal.brown, MED).apply { gravity = Gravity.CENTER; setPadding(0, dpi(22), 0, 0) })
    }

    private fun catchMenu(page: LinearLayout) {
        bar(page, "Catch")
        page.addView(bigCard("Scan a drop", "Point at the code on their screen", "camera", Pal.dropCard, Pal.WHITE, wide = true) { scan() }, lp(-1, -2).apply { topMargin = dpi(10) })
        page.addView(bigCard("Let someone send to me", "Shows a code for iPhones, laptops and phones", "qr", Pal.white, Pal.navy, wide = true) {
            catchHost()
        }, lp(-1, -2).apply { topMargin = dpi(12) })
        owo = Pilot(this).also { page.addView(it, lp(-1, dpi(190)).apply { topMargin = dpi(20) }) }
        page.addView(text("Nothing lands without your yes.", 14f, Pal.ink2).apply { gravity = Gravity.CENTER })
    }

    private var errBox: android.app.Dialog? = null   // the last error, closed when a new join starts so it never sits on a good one

    /** said before the yes, not after a failed catch */
    private fun tight(bytes: Long) = if (Saver.fits(this, bytes)) "" else "\n\nNot enough space: this phone has ${mb(Saver.room(this))} free."
    /** a finger is down: redrawing now would swap the button under it, and the tap would be lost */
    private var finger = false
    private var owed = false
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) finger = true
        val used = super.dispatchTouchEvent(e)
        if (e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL)
            root.post { finger = false; if (owed) { owed = false; refresh() } }      // posted: the button's own click goes first
        return used
    }

    /** redraws the moving parts of the current screen */
    private var knockBox: android.app.Dialog? = null
    private fun refresh() {
        if (Hub.xfers.any { it.state == "go" }) Nearby.quiet()
        val k = Nearby.knock
        if (k != null) { Nearby.knock = null; if (Hub.mode == "" || Hub.mode == "catch") { knockBox?.dismiss()
            val told = k.files > 0
            Nearby.asking = k
            knockBox = ask(if (told) "${k.from} wants to drop ${k.files} ${if (k.files == 1) "file" else "files"}" else "${k.from} wants to drop to you",
                if (told) "${mb(k.bytes)} · no data\n\n• ${k.first}" + (if (k.files > 1) "\n…and ${k.files - 1} more" else "") + tight(k.bytes) else "They're right next to you. No data used. You'll see what it is before anything lands.",
                Choice(if (!told) "Let's see" else if (k.files == 1) "Catch it" else "Catch them", true) { needPerms { if (wifiOn()) { landedShown = false; errBox?.dismiss(); errBox = null
                    autoCatch = if (told) k.files to k.bytes else null
                    Nearby.reply(this, k, true); Nearby.stop(); DropService.join(this, k.ssid, k.pass); show("joining") } } },
                Choice("Not now") { Nearby.reply(this, k, false) }, cancelable = false) } }
        else if (Nearby.asking == null) { knockBox?.let { if (it.isShowing) { it.dismiss(); say("They closed that drop.") } }; knockBox = null }
        if (Hub.error.isNotEmpty()) {
            val e = Hub.error; Hub.error = ""
            val lan = nearLan
            if (screen == "drop" && lan != null && waiting.isNotEmpty() && Hub.mode == "") { lanSend(lan, waiting); return }     // no network of our own: the Wi-Fi they share will do
            errBox?.dismiss(); errBox = ask(null, e, Choice("OK", true))
            if (screen != "home" && Hub.mode == "") show(if (screen == "drop" && waiting.isNotEmpty()) "radar" else "home")
            return
        }
        offers(); guests()
        if (screen == "radar" || screen == "ready") radarUpdate()
        val d = dyn ?: return
        if (Hub.mode == "" && screen in listOf("drop", "catchhost", "joining", "party", "partyguest") && Hub.status == "") { show("home"); return }
        if (screen == "joining" && Hub.status == "joined") {
            val info = DropService.joinedInfo
            if (info?.optString("mode") == "party") { Hub.status = ""; show("partyguest"); return }
            if (info?.optString("mode") == "catch" || info?.optJSONArray("files")?.length() == 0) { giveJoined(); return }       // files (or a note) in hand before the scan: they go now
            val yes = autoCatch; autoCatch = null; val fs = info?.optJSONArray("files")
            if (yes != null && fs != null && yes.first == fs.length() && yes.second == (0 until fs.length()).sumOf { fs.getJSONObject(it).optLong("size").coerceAtLeast(0) }) {
                show("catching"); DropService.running?.catchNow(); return }            // exactly what they said yes to
            show("sheet"); return
        }
        if (screen == "joining" && (Hub.status == "landed" || Hub.status == "partial")) { show("catching"); return }
        if (finger && d.childCount > 0) { owed = true; return }
        d.removeAllViews()
        val active = Hub.xfers.any { it.state == "go" }
        owo?.carry(active, (Meter.live / (20.0 * 1048576)).toFloat())
        flight(active)
        when (screen) {
            "drop", "catchhost" -> hostView(d)
            "party", "partyguest" -> partyView(d, screen == "party")
            "joining" -> waitView(d, Hub.status.ifBlank { "Joining the drop…" })
            "sheet" -> sheetView(d)
            "catching" -> moveView(d, true)
            "sending" -> moveView(d, false)
        }
    }

    /** the sky above a transfer is the trip itself: where OWO is, the files are */
    private fun flight(active: Boolean) {
        val o = owo ?: return; val near = nearTo
        if (screen != "catching" && screen != "sending" && !(screen == "drop" && near != null) || noteMode || Hub.xfers.isEmpty()) return o.route(-1f)
        val mine = screen != "catching"; val them = near?.takeIf { screen == "drop" }?.name ?: Hub.peerName.ifBlank { "Them" }
        val x = Hub.xfers.filter { it.incoming != mine }.let { l -> l.lastOrNull { it.state == "go" && it.done > 0 } ?: l.firstOrNull { it.state == "go" } }
        o.route(Meter.part(), if (mine) "You" else them, if (mine) them else "You", x?.let { FileTile.small(this, it) }, active && Meter.left() == "Not moving…")
    }

    private fun hostView(d: LinearLayout) {
        val net = Hub.net
        val catching = screen == "catchhost"
        if (net == null) { waitView(d, nearTo?.takeIf { !it.old }?.let { "Asking ${it.name}…" } ?: Hub.status.ifBlank { "Opening your drop network…" }); return }
        nearTo?.let { n -> if (Hub.lanKey == null) { if (!landedShown) Nearby.offerTo(this, n, net, Hub.items); if (nearCard(d, n)) return } }
        val qrCard = card(Pal.white).apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dpi(20), dpi(20), dpi(20), dpi(18)) }
        val first = Perk.on       // Gold Crown: the drop screen becomes a First Class boarding pass
        if (first) {
            qrCard.background = round(Pal.white, 26f, 0xFFD4A537.toInt(), 2.5f)
            qrCard.addView(row().apply { gravity = Gravity.CENTER_VERTICAL
                addView(text("✈ FIRST CLASS", 13f, 0xFFB8892A.toInt(), HEAD).apply { letterSpacing = 0.18f }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(text("BOARDING PASS", 11f, Pal.ink2, MED).apply { letterSpacing = 0.18f }) }, lp(-1, -2).apply { bottomMargin = dpi(12) })
        }
        val lan = Hub.lanKey
        if (lan != null) sameWifiCard(qrCard, net, lan) else {
            // STAR, 2026-12-23: the code, one title, one way to everything else (iPhone, laptop, old phones, by hand)
            qrCard.addView(ImageView(this).apply { setImageBitmap(qr(net.wifiQr)); background = round(Pal.WHITE, 18f, Pal.orange, 3f); setPadding(dpi(8), dpi(8), dpi(8), dpi(8))
                contentDescription = "Code to join the drop network" }, lp(dpi(212), dpi(212)))
            qrCard.addView(text(if (catching) "Scan to send to me" else "Scan to catch", 20f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER; setPadding(0, dpi(12), 0, 0) })
            qrCard.addView(text(if (catching) "OWO DROP on their phone: Drop › scan. No app? Their camera works too." else "OWO DROP on their phone: Catch › scan. No app? Their camera works too.", 13f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(4), 0, 0) })
            qrCard.addView(pill("No app, iPhone, laptop or can't scan? ›", Pal.navy, Pal.paleBlue) { otherWays(net) }, lp(-1, dpi(48)).apply { topMargin = dpi(14) })
        }
        if (lan == null) {
            if (first) {
                qrCard.addView(View(this).apply { background = round(0, 1f, 0xFFD4A537.toInt(), 1.5f, dashed = true) }, lp(-1, dpi(3)).apply { topMargin = dpi(14) })   // tear here
                qrCard.addView(row().apply {
                    fun stub(k: String, v: String) = col(0, 0, 0, 0).apply { addView(text(k, 10f, Pal.ink2, MED).apply { letterSpacing = 0.15f }); addView(text(v, 15f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }) }
                    addView(stub("FROM", NetUtil.deviceName(this@MainActivity)), LinearLayout.LayoutParams(0, -2, 1.4f))
                    addView(stub("TO", "Next to you"), LinearLayout.LayoutParams(0, -2, 1.2f))
                    addView(stub("SEAT", "1A"), LinearLayout.LayoutParams(0, -2, 0.6f)) }, lp(-1, -2).apply { topMargin = dpi(10) })
            }
        }
        d.addView(qrCard, lp(-1, -2).apply { topMargin = dpi(14) })
        d.addView(speedCard(net), lp(-1, -2).apply { topMargin = dpi(12) })
        val xs = Hub.xfers.filter { !catching || it.incoming }.reversed()
        val list = card(Pal.glass).apply { setPadding(dpi(16), dpi(12), dpi(16), dpi(6)) }
        if (xs.isEmpty() && !catching) {
            list.addView(text("${Hub.items.size} ${if (Hub.items.size == 1) "file" else "files"} ready · ${mb(Hub.items.sumOf { it.size.coerceAtLeast(0) })}", 15f, Pal.navy, MED))
            Hub.items.take(4).forEach { list.addView(text("• " + it.name, 13f, Pal.ink2).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }) }
            if (Hub.items.size > 4) list.addView(text("…and ${Hub.items.size - 4} more", 13f, Pal.ink2))
            if (nearTo == null) list.addView(pill("Add more", Pal.navy, Pal.white) { pick("drop") }, lp(-1, dpi(44)).apply { topMargin = dpi(10); bottomMargin = dpi(8) })
        } else if (xs.isEmpty()) {
            list.addView(text("Nothing yet. When someone sends, you'll be asked first.", 14f, Pal.ink2).apply { setPadding(0, 0, 0, dpi(8)) })
        } else xs.take(30).forEach { list.addView(xRow(it)) }
        d.addView(list, lp(-1, -2).apply { topMargin = dpi(12) })
        d.addView(pill(if (catching) "Stop catching" else "Stop dropping", Pal.white, Pal.rust) { stopHost() }, lp(-1, dpi(52)).apply { topMargin = dpi(16) })
    }

    /** everything that isn't "scan with OWO DROP": no-app phones (two camera scans, side by side), laptops, old phones, by hand */
    private fun otherWays(net: Hub.Net) {
        val (dlg, v) = openSheet()
        fun busy() = Hub.xfers.any { it.state == "go" }.also { if (it) say("Files are flying. Switch when they land.") }
        v.addView(text("No app? Two scans with the camera", 19f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER }, lp(-1, -2))
        v.addView(text("Any phone's camera or code scanner works, iPhones too. Then tap Let them in on this phone.", 13f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(4), 0, dpi(10)) }, lp(-1, -2))
        val two = row()
        fun step(n: String, t: String, code: String, cd: String) = col(0, 0, 0, 0).apply { gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(context).apply { setImageBitmap(qr(code)); background = round(Pal.WHITE, 14f, Pal.orange, 2.5f); setPadding(dpi(6), dpi(6), dpi(6), dpi(6)); contentDescription = cd }, lp(dpi(140), dpi(140)))
            addView(text(n, 22f, Pal.rust, HEAD).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, 0) })
            addView(text(t, 13f, Pal.navy, MED).apply { gravity = Gravity.CENTER }) }
        two.addView(step("①", "Join the network", net.wifiQr, "Step one: code to join the drop network"), LinearLayout.LayoutParams(0, -2, 1f))
        two.addView(step("②", "Open the drop", net.url, "Step two: code that opens the drop page"), LinearLayout.LayoutParams(0, -2, 1f))
        v.addView(two, lp(-1, -2))
        v.addView(text("Phone asks \"stay connected?\" Tap Yes. Browser says \"not secure\"? Tap Continue. It's just the phone next to you, no internet.", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(10), 0, 0) }, lp(-1, -2))
        fun opt(t: String, sub: String, go: () -> Unit) = v.addView(col(14, 12, 14, 12).apply { background = round(Pal.paleBlue, 18f); isClickable = true
            addView(text(t, 15f, Pal.navy, HEAD)); addView(text(sub, 12.5f, Pal.ink2)); setOnClickListener { go() } }, lp(-1, -2).apply { topMargin = dpi(10) })
        opt("Laptop on the same Wi-Fi ›", "It keeps its internet. You get a link to share or a code to scan.") {
            if (busy()) return@opt
            if (DropService.running?.sameWifi(true) != true) say("Connect this phone to the laptop's Wi-Fi first, then tap this again.") else { dlg.dismiss(); refresh() } }
        val old = Host.oldPhones(this)
        opt(if (old) "Back to fast mode (5 GHz) ›" else "Their phone can't see the network? ›", if (old) "Old-phone mode is on: slower, but every phone sees it." else "Old-phone mode (2.4 GHz): slower, but every phone sees it.") {
            if (busy()) return@opt
            Host.setOldPhones(this, !old); DropService.running?.reopen(); dlg.dismiss(); refresh() }
        // laptops can't scan: one fixed address, typed once (STAR, 2026-12-23: offline world, no link-sharing)
        v.addView(col(14, 12, 14, 12).apply { background = round(Pal.palePeach, 18f)
            addView(text("Laptop with no app?", 15f, Pal.navy, HEAD))
            addView(text("Join this Wi-Fi (below), then type in its browser:", 12.5f, Pal.ink2))
            addView(text(net.url.removePrefix("http://"), 22f, Pal.navy, HEAD).apply { setTextIsSelectable(true); setPadding(0, dpi(6), 0, dpi(4)) })
            addView(text("Same address every time: the browser fills it in next time. The page also offers OWO DROP for PC, straight from this phone. After that, nothing to type.", 12f, Pal.ink2))
            addView(pcLine(13f).apply { setPadding(0, dpi(8), 0, dpi(4)) }) },
            lp(-1, -2).apply { topMargin = dpi(10) })
        v.addView(text("CAN'T SCAN? JOIN BY HAND", 11f, Pal.ink2, MED).apply { letterSpacing = 0.12f; setPadding(0, dpi(16), 0, dpi(4)) }, lp(-1, -2))
        v.addView(text("Wi-Fi: ${net.ssid}\nPassword: ${net.pass}\nThen open: ${net.url.removePrefix("http://")}", 14f, Pal.navy, MED).apply { setTextIsSelectable(true) }, lp(-1, -2))
        dlg.show()
    }

    /** Same Wi-Fi mode: no QR to scan, just a link the laptop types into its browser */
    private fun sameWifiCard(card: LinearLayout, net: Hub.Net, key: String) {
        val link = "${net.ip}:${net.port}/?k=$key"
        card.addView(text("Open on the laptop", 20f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER })
        card.addView(text("On the same Wi-Fi, type this in its browser:", 13f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, dpi(10)) })
        card.addView(text(link, 22f, Pal.NAVY, HEAD).apply { gravity = Gravity.CENTER; setTextIsSelectable(true); background = round(Pal.WHITE, 16f, Pal.orange, 2.5f); setPadding(dpi(12), dpi(14), dpi(12), dpi(14)) }, lp(-1, -2))
        // STAR, 2026-12-23: typing the address is the bottleneck. Laptops: send the link to it (WhatsApp Web, Quick Share, email)
        // and click it there. Phones and tablets on this Wi-Fi: just scan.
        card.addView(pill("Send the link to the laptop ›", Pal.WHITE, Pal.rust) {
            try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "http://$link"), "Send the drop link to your laptop")) }
            catch (_: Exception) { say("No app here can share a link. Type it on the laptop instead.") } }, lp(-1, dpi(50)).apply { topMargin = dpi(12) })
        card.addView(text("WhatsApp Web, Quick Share or email to yourself, then click it on the laptop.", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, 0) })
        card.addView(ImageView(this).apply { setImageBitmap(qr("http://$link")); background = round(Pal.WHITE, 14f, Pal.orange, 2.5f); setPadding(dpi(6), dpi(6), dpi(6), dpi(6))
            contentDescription = "Code that opens the drop for a phone or tablet on this Wi-Fi" }, lp(dpi(150), dpi(150)).apply { topMargin = dpi(14); gravity = Gravity.CENTER_HORIZONTAL })
        card.addView(text("Phone or tablet on this Wi-Fi? Scan with its camera.", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, 0) })
        card.addView(text("The laptop keeps its internet. Browser says \"not secure\"? It's only this phone, on your own Wi-Fi. Only someone with this exact link gets in.", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(10), 0, 0) })
        card.addView(text("Back to phone-to-phone (scan a code) ›", 13f, Pal.rust, MED).apply {
            gravity = Gravity.CENTER; setPadding(0, dpi(12), 0, dpi(2)); isClickable = true
            setOnClickListener { if (Hub.xfers.any { it.state == "go" }) say("Files are flying. Switch when they land.") else { DropService.running?.sameWifi(false); refresh() } } })
    }

    // ------------------------------------------------------------------ Party Drop
    private class PicV(val key: String, val id: Int, val from: String, val mime: String, val load: () -> Bitmap?)

    private fun partyView(d: LinearLayout, host: Boolean) {
        val W = Pal.WHITE; val dim = 0xCCFFFFFF.toInt(); val glassD = 0x22FFFFFF
        val info = DropService.joinedInfo
        if (host && Hub.net == null) { partyWait(d, Hub.status.ifBlank { "Opening the party network…" }); return }
        if (!host && info == null) { partyWait(d, "Joining the party…"); return }
        val me = NetUtil.deviceName(this)
        val pics: List<PicV> = if (host) Hub.album.map { p -> PicV("h${p.id}", p.id, p.from, p.mime) { p.uri?.let { u -> Thumbs.local(this, u, p.mime) } } }
            else info!!.optJSONArray("album")?.let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { j -> val id = j.optInt("id"); PicV("g$id", id, j.optString("from").let { f -> if (f == me) "You" else f }, j.optString("mime")) { Catcher.thumb(DropService.running?.joinNet(), id) } } } }.orEmpty()
        val friends = if (host) Hub.friendsIn() else info!!.optInt("friends")
        // stats
        val stats = row()
        fun tile(n: String, l: String) = col(8, 10, 8, 10).apply { background = round(glassD, 16f); gravity = Gravity.CENTER_HORIZONTAL
            addView(text(n, 22f, W, HEAD).apply { gravity = Gravity.CENTER }); addView(text(l, 11f, dim).apply { gravity = Gravity.CENTER }) }
        stats.addView(tile("$friends", if (friends == 1) "friend in" else "friends in"), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dpi(4) })
        stats.addView(tile("${pics.size}", "pics and clips"), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dpi(4); marginEnd = dpi(4) })
        stats.addView(tile("0 MB", "data used"), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dpi(4) })
        d.addView(stats, lp(-1, -2).apply { topMargin = dpi(8) })
        // who added what
        if (pics.isNotEmpty()) {
            val chips = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            val cr = row()
            pics.groupingBy { it.from }.eachCount().entries.sortedByDescending { it.value }.forEach { (who, n) ->
                cr.addView(text("$who · $n", 12f, if (who == "You") Pal.NAVY else W, MED).apply { background = round(if (who == "You") W else 0x2EFFFFFF, 99f); setPadding(dpi(11), dpi(6), dpi(11), dpi(6)) }, lp(-2, -2).apply { marginEnd = dpi(6) })
            }
            chips.addView(cr); d.addView(chips, lp(-1, -2).apply { topMargin = dpi(12) })
        }
        // the host shows the join code
        if (host) Hub.net?.let { net ->
            val c = row().apply { gravity = Gravity.CENTER_VERTICAL; background = round(W, 22f); setPadding(dpi(12), dpi(12), dpi(14), dpi(12)) }
            c.addView(ImageView(this).apply { setImageBitmap(qr(if (step2) net.url else net.wifiQr)); contentDescription = "Code to join the party" }, lp(dpi(112), dpi(112)))
            c.addView(col(12, 0, 0, 0).apply {
                addView(text(if (step2) "Step 2: open the party" else "Friends scan to join", 16f, Pal.NAVY, HEAD))
                addView(text(if (step2) net.url.removePrefix("http://") + "\nStay connected? Yes. Not secure? Continue to site." else "OWO DROP: Catch › Scan. iPhone: camera, then step 2.\nWi-Fi: ${net.ssid} · ${net.pass}", 12f, Pal.INK2))
                addView(text(if (step2) "Back to step 1" else "Show step 2", 13f, Pal.RUST, MED).apply { setPadding(0, dpi(8), 0, dpi(4)); isClickable = true; setOnClickListener { step2 = !step2; refresh() } })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            d.addView(c, lp(-1, -2).apply { topMargin = dpi(12) })
        }
        // the album
        if (pics.isEmpty()) d.addView(text(if (host) "The album is empty. Add yours, and get friends to scan the code." else "The album is empty. Be the first: tap Add mine.", 14f, dim).apply { gravity = Gravity.CENTER; setPadding(0, dpi(22), 0, dpi(10)) })
        else {
            val shown = pics.asReversed().take(24)
            val grid = android.widget.GridLayout(this).apply { columnCount = 4 }
            val cell = (resources.displayMetrics.widthPixels - dpi(44) - dpi(4) * 3) / 4
            shown.forEachIndexed { i, pv ->
                val last = i == shown.size - 1 && pics.size > shown.size
                val v = FrameLayout(this).apply { background = round(if (pv.mime.startsWith("video")) 0xFF7FA6C9.toInt() else Pal.crate, 6f); clipToOutline = true }
                Thumbs.get(pv.key, pv.load)?.let { b -> v.addView(ImageView(this).apply { setImageBitmap(b); scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(-1, -1)) }
                if (last) v.addView(text("+${pics.size - shown.size + 1}", 16f, W, HEAD).apply { gravity = Gravity.CENTER; setBackgroundColor(0x8814324A.toInt()) }, FrameLayout.LayoutParams(-1, -1))
                grid.addView(v, android.widget.GridLayout.LayoutParams().apply { width = cell; height = cell; setMargins(if (i % 4 == 0) 0 else dpi(4), if (i < 4) 0 else dpi(4), 0, 0) })
            }
            d.addView(grid, lp(-1, -2).apply { topMargin = dpi(14) })
        }
        // progress + buttons
        val busy = DropService.running?.partyBusy ?: ""
        val moving = Hub.xfers.filter { it.state == "go" }
        val msg = when {
            busy == "adding" -> "Adding yours… ${Hub.xfers.count { !it.incoming && it.state == "ok" }} done · ${Meter.rate(Meter.now())}"
            busy == "getting" -> "Getting the album… ${Hub.xfers.count { it.incoming && it.state == "ok" }} saved · ${Meter.rate(Meter.now())}"
            host && moving.isNotEmpty() -> "${moving.size} coming in · ${Meter.rate(Meter.now())}"
            Hub.status.startsWith("party:") -> Hub.status.removePrefix("party:")
            else -> ""
        }
        if (msg.isNotEmpty()) d.addView(text(msg, 14f, W, MED).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, 0) })
        val b = row().apply { setPadding(0, dpi(16), 0, 0) }
        b.addView(pill("Add mine", W, 0x2EFFFFFF) { if (busy.isEmpty()) pickParty() }, LinearLayout.LayoutParams(0, dpi(52), 1f).apply { marginEnd = dpi(6) })
        if (host) b.addView(pill("End party", Pal.NAVY, W) { stopHost() }, LinearLayout.LayoutParams(0, dpi(52), 1f).apply { marginStart = dpi(6) })
        else {
            val left = pics.size - (DropService.running?.gotCount() ?: 0)
            b.addView(pill(if (left > 0) "Get all $left" else "All caught up", Pal.NAVY, W) { if (busy.isEmpty() && left > 0) DropService.running?.partyGetAll() }, LinearLayout.LayoutParams(0, dpi(52), 2f).apply { marginStart = dpi(6) })
        }
        d.addView(b, lp(-1, -2))
        d.addView(text(if (host) "Up to about 8 phones can join at once." else "Pics land in Pictures › OWO DROP › ${Hub.partyName}", 12f, dim).apply { gravity = Gravity.CENTER; setPadding(0, dpi(12), 0, 0) })
        d.addView(text("No more \"send me the pics\" in the group chat.", 15f, W, MED).apply { gravity = Gravity.CENTER; setPadding(0, dpi(18), 0, 0) })
    }
    private fun partyWait(d: LinearLayout, msg: String) {
        d.addView(ProgressBar(this).apply { isIndeterminate = true }, lp(-1, dpi(36)).apply { topMargin = dpi(40) })
        d.addView(text(msg, 17f, Pal.WHITE, MED).apply { gravity = Gravity.CENTER; setPadding(0, dpi(12), 0, 0) })
        d.addView(pill("Cancel", Pal.NAVY, Pal.WHITE) { DropService.stop(this); Hub.reset(); show("home") }, lp(-1, dpi(50)).apply { topMargin = dpi(28) })
    }

    private fun speedCard(net: Hub.Net?): View {
        val sp = Meter.now(); val after = !Meter.moving && Meter.average > 0   // live while moving, then the batch average
        val xs = Hub.xfers
        val fly = xs.count { it.state == "go" && it.done > 0 }
        val c = row().apply { gravity = Gravity.CENTER_VERTICAL; background = round(Pal.dropCard, 24f, 0x26FFFFFF, 1f); setPadding(dpi(18), dpi(14), dpi(18), dpi(14)) }
        val left = col(0, 0, 0, 0)
        left.addView(text(Meter.rate(if (after) Meter.average else sp), 27f, Pal.WHITE, DISPLAY))
        val done = xs.sumOf { it.done }; val total = Meter.total() ?: xs.sumOf { it.size.coerceAtLeast(0) }      // what waits its turn counts too
        left.addView(text(if (xs.isEmpty()) "Waiting for the first catch" else "${if (fly > 0) "$fly moving · " else if (after) "Average · " else ""}${mb(done)} of ${mb(total)}", 13f, 0xCCFFFFFF.toInt()))
        c.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        val eta = Meter.left(); val side = col(0, 0, 0, 0).apply { gravity = Gravity.END }; if (eta.isNotEmpty() || net != null) c.addView(side, lp(-2, -2).apply { marginStart = dpi(10) })
        if (eta.isNotEmpty()) side.addView(text(eta, 17f, Pal.WHITE, HEAD).apply { maxLines = 1 }, lp(-2, -2).apply { bottomMargin = if (net != null) dpi(5) else 0 })
        if (net != null) side.addView(text(if (Hub.lanKey != null) "Your Wi-Fi" else if (net.freq >= 4900) "5 GHz" else "2.4 GHz", 12f, Pal.navy, MED).apply { background = round(Pal.white, 99f); setPadding(dpi(10), dpi(5), dpi(10), dpi(5)) })
        return c
    }

    private fun sheetView(d: LinearLayout) {
        val info = DropService.joinedInfo ?: run { show("home"); return }
        val files = info.optJSONArray("files") ?: return
        val n = files.length(); var total = 0L; var kind = ""
        for (i in 0 until n) files.getJSONObject(i).let { total += it.optLong("size").coerceAtLeast(0); val m = it.optString("mime").substringBefore('/'); kind = if (i == 0) m else if (kind == m) m else "mix" }
        val what = when (kind) { "image" -> if (n == 1) "a photo" else "$n photos"; "video" -> if (n == 1) "a video" else "$n videos"; "audio" -> if (n == 1) "a song" else "$n songs"; else -> if (n == 1) "a file" else "$n files" }
        val c = card(Pal.white).apply { setPadding(dpi(22), dpi(22), dpi(22), dpi(22)) }
        c.addView(text("${Hub.peerName} wants to drop $what", 22f, Pal.navy, HEAD))
        c.addView(text("${mb(total)} · about ${maxOf(1, (total / (18L * 1048576)).toInt())} s · no data", 14f, Pal.ink2).apply { setPadding(0, dpi(4), 0, 0) })
        val names = col(0, dpi(10), 0, 0)
        for (i in 0 until minOf(n, 5)) names.addView(text("• " + files.getJSONObject(i).optString("name"), 13f, Pal.ink2).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
        if (n > 5) names.addView(text("…and ${n - 5} more", 13f, Pal.ink2))
        c.addView(names)
        val b = row().apply { setPadding(0, dpi(18), 0, 0) }
        b.addView(pill("No thanks", Pal.navy, Pal.paleBlue) { DropService.stop(this); show("home") }, LinearLayout.LayoutParams(0, dpi(52), 1f).apply { marginEnd = dpi(6) })
        b.addView(pill("Catch them", Pal.white, Pal.navy) { show("catching"); DropService.running?.catchNow() }, LinearLayout.LayoutParams(0, dpi(52), 2f).apply { marginStart = dpi(6) })
        c.addView(b, lp(-1, -2))
        c.addView(text("Nothing lands without your yes.", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(12), 0, 0) })
        d.addView(c, lp(-1, -2))
        if (BuildConfig.DEBUG && intent.getBooleanExtra("autocatch", false)) { intent.removeExtra("autocatch"); d.post { show("catching"); DropService.running?.catchNow() } }
    }

    private fun moveView(d: LinearLayout, incoming: Boolean) {
        val st = Hub.status
        val finished = st == "landed" || st == "partial" || st.startsWith("sent:")
        // a victory roll only when something really landed; "said no thanks" or "didn't answer" gets a shrug instead
        val landed = st == "landed" || (st == "partial" && Hub.xfers.any { it.incoming && it.state == "ok" }) || st.startsWith("sent:Landed!") || st.startsWith("sent:Note delivered") || Regex("^sent:[1-9]\\d* of ").containsMatchIn(st)
        if (finished && !landedShown) { landedShown = true
            if (landed) { owo?.victory(); if (sentWords.isNotEmpty() && sentWords == Hand.note) Hand.clear(this); sentWords = ""
                if (incoming && DropService.joinedInfo?.optBoolean("move") == true) owo?.say("Welcome to your new phone ✈")
                if (!incoming) Mover.moving = false; if (Hub.xfers.any { it.state == "ok" }) { TipJar.happy(this); Love.saved(this) } }
            else owo?.say(if (st.contains("no thanks")) "Fair enough. Next time!" else "Hmm, no landing this time.") }
        val title = when {
            st == "landed" -> "All landed!"
            st == "partial" -> if (Hub.xfers.any { it.full }) "This phone is full. Free some space, then catch again." else if (landed) "Some didn't make it" else "Nothing landed. Stay close and try again."
            st.startsWith("sent:") -> st.removePrefix("sent:")
            incoming -> "Catching from ${Hub.peerName}"
            else -> st.ifBlank { if (waiting.isNotEmpty()) "Getting ready…" else "Pick what to drop to ${Hub.peerName}" }
        }
        d.addView(text(title, 22f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dpi(12)) })
        if (!incoming && !finished && !sendStarted && Hub.mode == "join" && st.isEmpty()) {   // a phone that lets others send: files or a note
            d.addView(pill("Pick files", Pal.white, Pal.navy) { pick("send") }, lp(-1, dpi(54)).apply { topMargin = dpi(8) })
            d.addView(pill("✎ Send a note", Pal.navy, Pal.white) { compose(Hub.peerName) { t -> sendStarted = true; noteMode = true; DropService.running?.sendNote(t); refresh() } }, lp(-1, dpi(54)).apply { topMargin = dpi(12) })
            d.addView(text("A link, a number, a shopping list… it pops up on their screen, ready to copy.", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(12), 0, 0) })
            d.addView(pill("Cancel", Pal.navy, Pal.paleBlue) { DropService.stop(this); Hub.reset(); show("home") }, lp(-1, dpi(50)).apply { topMargin = dpi(20) })
            return
        }
        if (noteMode) {
            if (finished) d.addView(pill("Done", Pal.white, Pal.navy) { noteMode = false; Hub.reset(); show("home") }, lp(-1, dpi(52)).apply { topMargin = dpi(16) })
            else d.addView(pill("Stop", Pal.white, Pal.rust) { noteMode = false; Lan.cancel(); DropService.stop(this); Hub.reset(); show("home") }, lp(-1, dpi(52)).apply { topMargin = dpi(16) })
            return
        }
        if (!finished || landed) d.addView(speedCard(null))   // nothing flew: no speed to show
        val list = card(Pal.glass).apply { setPadding(dpi(8), dpi(8), dpi(8), dpi(2)) }
        Hub.xfers.filter { it.incoming == incoming }.take(60).forEach { list.addView(xRow(it)) }
        if (list.childCount > 0) d.addView(list, lp(-1, -2).apply { topMargin = dpi(12) })
        if (finished) {
            val b = row().apply { setPadding(0, dpi(16), 0, 0) }
            val first = Hub.xfers.firstOrNull { it.incoming && it.uri != null }
            // caught apps: one Install button per app (its parts install together)
            val appsIn = if (incoming) AppKit.groups(Hub.xfers) else emptyMap()
            if (appsIn.size > 4) d.addView(pill("Install all ${appsIn.size} apps", Pal.white, Pal.dropCard) { AppKit.installAll(this, appsIn.values) }, lp(-1, dpi(52)).apply { topMargin = dpi(10) })
            else appsIn.entries.forEach { (name, parts) -> d.addView(pill("Install $name", Pal.white, Pal.dropCard) { AppKit.install(this, parts) }, lp(-1, dpi(52)).apply { topMargin = dpi(10) }) }
            if (appsIn.size > 4) d.addView(text("Android asks for each one. Tap Install, DROP brings the next.", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, 0) })
            if (incoming && first != null && appsIn.size < Hub.xfers.count { it.incoming && it.uri != null }) b.addView(pill("Open", Pal.navy, Pal.white) { openLanded(first) }, LinearLayout.LayoutParams(0, dpi(52), 1f).apply { marginEnd = dpi(6) })
            b.addView(pill("Done", Pal.white, Pal.navy) { Hub.reset(); show("home") }, LinearLayout.LayoutParams(0, dpi(52), 1f).apply { marginStart = dpi(6) })
            d.addView(b, lp(-1, -2))
            if (incoming && landed) d.addView(text("Saved in Pictures, Movies, Music or Download › OWO DROP", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(10), 0, 0) })
            if (!incoming && Hub.left.isNotEmpty()) { val left = Hub.left; val no = st.contains("no thanks")
                d.addView(pill(if (no) "Pick someone else ›" else if (landed) "Send the missed ones again ›" else "Try again ›", Pal.WHITE, Pal.dropCard) { again(left) }, lp(-1, dpi(52)).apply { topMargin = dpi(10) }) }
        } else {
            if (!incoming && flying() != null) { val q = (Lan.out ?: DropService.running?.out)?.queued ?: 0
                d.addView(pill(if (q > 0) "+ Add more · $q next in line" else "+ Add more", Pal.navy, Pal.white) { pick("join") }, lp(-1, dpi(50)).apply { topMargin = dpi(16) }) }
            d.addView(pill("Stop", Pal.white, Pal.rust) { Lan.cancel(); DropService.stop(this); Hub.reset(); show("home") }, lp(-1, dpi(52)).apply { topMargin = dpi(12) })
        }
    }

    private fun waitView(d: LinearLayout, msg: String) {
        d.addView(ProgressBar(this).apply { isIndeterminate = true }, lp(-1, dpi(36)))
        d.addView(text(msg, 17f, Pal.navy, MED).apply { gravity = Gravity.CENTER; setPadding(0, dpi(12), 0, 0) })
        d.addView(pill("Cancel", Pal.navy, Pal.white) { DropService.stop(this); Hub.reset(); show("home") }, lp(-1, dpi(50)).apply { topMargin = dpi(28) })
    }

    private fun openLanded(x: Hub.Xfer) {
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(x.uri, x.mime.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (_: Exception) { say("Find it in your gallery or Files app, in the OWO DROP folder.") }
    }

    private fun stopHost() {
        val moving = Hub.xfers.any { it.state == "go" }
        val party = screen == "party"
        fun go() {
            Mover.moving = false; nearTo = null; nearLan = null; Nearby.endOffer(this)
            val saved = Hub.album.count { it.from != "You" }; val name = Hub.partyName
            DropService.stop(this); Hub.reset(); Thumbs.clear(); show("home")
            if (party) say(if (saved > 0) "Party saved! $saved pics from friends are in Pictures › OWO DROP › $name" else "Party over. Thanks for flying OWO DROP.")
        }
        if (party && !moving) ask("End the party?", "Friends can't add or get pics after this. Everything they sent stays on your phone.", Choice("Keep partying", true), Choice("End party") { go() })
        else if (!moving) go() else ask("Files are still flying", "Stop anyway?", Choice("Keep going", true), Choice("Stop") { go() })
    }

    @Deprecated("back") override fun onBackPressed() {
        if (Tour.back()) return
        when (screen) {
            "home" -> @Suppress("DEPRECATION") super.onBackPressed()
            "drop", "catchhost", "party" -> stopHost()
            "partyguest" -> ask("Leave the party?", "You keep everything you already got.", Choice("Stay", true), Choice("Leave") { DropService.stop(this); Hub.reset(); show("home") })
            "catch", "radar", "ready" -> { Mover.moving = false; show("home") }
            else -> if (Hub.xfers.any { it.state == "go" }) moveTaskToBack(true) else { Lan.cancel(); DropService.stop(this); Hub.reset(); show("home") }
        }
    }

    private var nearTo: Nearby.Phone? = null; private var nearLan: Lan.Peer? = null     // dropping to this phone (and its address on our Wi-Fi, if we share one)

    // ------------------------------------------------------------------ the radar
    /** "radar" = this phone drops: tap someone. "ready" = this phone catches: be seen. */
    private fun radarPage(page: LinearLayout) {
        val mine = screen == "ready"
        if (Hub.mode == "") { nearTo = null; nearLan = null; Nearby.endOffer(this); Nearby.start(this); Nearby.kick(this) }
        aim = null; noteAim = false; if (mine) { waiting = emptyList(); words = "" }
        bar(page, if (mine) "Catch" else "Drop"); strip(page, 74)
        page.addView(text(if (mine) "You're on the radar" else "Who's catching?", 22f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER })
        val sub = text(if (mine) "Friends see you as ${NetUtil.deviceName(this)}" else "", 13.5f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(2), 0, dpi(8)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        page.addView(sub)
        if (!mine) { sub.text = if (waiting.isEmpty() && words.isEmpty()) "Tap them, then pick your files" else "Tap who gets ${if (waiting.size == 1) "it" else if (waiting.isEmpty()) "your note" else "them"}"
            if (waiting.isNotEmpty() || words.isNotEmpty()) page.addView(handCard(waiting, words, onAdd = if (waiting.isEmpty()) null else ({ pick("more") })) { Hand.clear(this); waiting = emptyList(); words = ""; Mover.moving = false; show("radar") }, lp(-1, -2).apply { bottomMargin = dpi(8) }) }
        page.addView(RadarView(this) { tapped(it) }.also { radar = it }, lp(-1, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        radarSlot = col(0, 0, 0, 0).also { page.addView(it, lp(-1, -2).apply { topMargin = dpi(10) }) }; radarSig = "-"
        page.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        val b = row().apply { isBaselineAligned = false }      // big text: a button may need two lines, both keep one height
        fun half(s: String, l: Boolean, go: () -> Unit) = b.addView(pill(s, Pal.navy, Pal.white, go).apply {
            minHeight = dpi(52); setPadding(dpi(12), dpi(6), dpi(12), dpi(6)) }, LinearLayout.LayoutParams(0, -1, 1f).apply { if (l) marginEnd = dpi(5) else marginStart = dpi(5) })
        half(if (mine) "Scan their code" else "Scan a code", true) { scan(!mine) }
        half(if (mine) "No DROP? My code" else "No DROP? Show code", false) { if (mine) catchHost() else if (waiting.isNotEmpty()) hostCode(waiting) else if (words.isNotEmpty()) hostCode(listOf(Hand.noteFile(this, words))) else pick("code") }
        page.addView(b, lp(-1, -2).apply { topMargin = dpi(14) })
        radarAt = System.currentTimeMillis(); wifiWas = wifiIsOn()
        root.post(radarTick)
    }
    private fun wifiIsOn() = getSystemService(WifiManager::class.java).isWifiEnabled
    private val radarTick = object : Runnable { override fun run() {
        if (screen != "radar" && screen != "ready") return
        val on = wifiIsOn()
        if (on && !wifiWas) { Nearby.stop(); Nearby.start(this@MainActivity) }        // Wi-Fi just came on: look again from scratch
        wifiWas = on
        Lan.start(this@MainActivity); radarUpdate()
        if (System.currentTimeMillis() - radarAt > 600_000) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)      // forgotten on a table: let the phone sleep
        root.postDelayed(this, 2000)
    } }

    /** draws who is around, or says plainly why nobody is */
    private fun radarUpdate() {
        val rv = radar ?: return; val slot = radarSlot ?: return
        val mine = screen == "ready"; val devs = Dev.all(); val over = rv.show(devs)
        val locOff = Build.VERSION.SDK_INT < 33 && !getSystemService(android.location.LocationManager::class.java).isLocationEnabled
        val why = when { !wifiIsOn() -> "wifi"; !Nearby.allowed(this) -> "perm"; locOff -> "loc"; devs.isNotEmpty() -> ""; System.currentTimeMillis() - radarAt > 12_000 -> "long"; else -> "look" }
        val sig = why + noteAim + devs.any { it.lan != null } + over.joinToString { it.id + it.name }
        if (sig == radarSig) return
        radarSig = sig; slot.removeAllViews()
        fun line(s: String) = slot.addView(text(s, 14f, Pal.navy, MED).apply { gravity = Gravity.CENTER; setPadding(dpi(6), dpi(4), dpi(6), 0) }, lp(-1, -2))
        fun fix(s: String, b: String, go: () -> Unit) { line(s); slot.addView(pill(b, Pal.WHITE, Pal.dropCard) { go() }, lp(-1, dpi(48)).apply { topMargin = dpi(8) }) }
        over.forEach { o -> slot.addView(row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(14), dpi(10), dpi(14), dpi(10)); background = round(Pal.glass, 18f, Pal.edge, 1f); isClickable = true; contentDescription = "Drop to ${o.name}"
            addView(text(if (o.pc) "💻" else "📱", 20f, Pal.navy), lp(dpi(38), -2)); addView(text(o.name, 15f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f)); setOnClickListener { tapped(o) } }, lp(-1, -2).apply { topMargin = dpi(6) }) }
        when (why) {
            "wifi" -> fix("Wi-Fi is off, so the radar is blind. Just switch it on: no need to connect to anything.", "Switch Wi-Fi on") { startActivity(Intent(Settings.Panel.ACTION_WIFI)) }
            "perm" -> fix("OWO DROP needs \"Nearby devices\" to see phones around you. It never uses your location.", "Allow it") { needPerms { Nearby.start(this); radarSig = "-"; radarUpdate() } }
            "loc" -> fix("This Android version only finds nearby phones while Location is on. OWO DROP never reads where you are.", "Turn Location on") { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            "look" -> line(if (mine) "Ask them to open OWO DROP and tap Drop." else "Looking around… they need OWO DROP open.")
            "long" -> line(if (mine) "Nobody yet. They open OWO DROP, tap Drop, then tap you. Older versions? Scan their code." else "Nobody yet. Ask them to open OWO DROP and tap Catch. Not showing up? Use a code.")
            else -> if (mine) line("Ask them to tap Drop, then you. Nothing lands without your yes.")
        }
        if (!mine && waiting.isEmpty() && words.isEmpty() && devs.any { it.lan != null }) slot.addView(text(if (noteAim) "Tap who gets the note · cancel" else "✎ Send a note instead", 14f, Pal.rust, MED).apply { gravity = Gravity.CENTER; isClickable = true
            setPadding(0, dpi(12), 0, dpi(6)); setOnClickListener { noteAim = !noteAim; radarUpdate() } }, lp(-1, -2))
    }
    private fun tapped(d: Dev) {
        if (screen == "ready") return say("To get files from ${d.name}, they tap Drop, then you. To send, go back and tap Drop.")
        if (noteAim) { val p = d.lan ?: return say("Notes need you both on the same Wi-Fi.")
            noteAim = false; compose(p.name) { t -> Hub.xfers.clear(); landedShown = false; noteMode = true; show("sending"); Lan.sendNote(this, p, t) }; radarUpdate(); return }
        if (waiting.isEmpty() && words.isNotEmpty()) { val p = d.lan; val t = words
            if (p == null) return sendTo(d, listOf(Hand.noteFile(this, t)))      // no shared Wi-Fi: the words fly over as a little file
            Hub.xfers.clear(); landedShown = false; noteMode = true; sentWords = t; show("sending"); Lan.sendNote(this, p, t); return }
        if (waiting.isNotEmpty()) sendTo(d, waiting) else { aim = d; pick("dev") }
    }

    /** dropping straight to a nearby phone: how it is going. True = that is the whole screen (no code needed) */
    private fun nearCard(d: LinearLayout, n: Nearby.Phone): Boolean {
        val out = Hub.xfers.filter { !it.incoming }; val ans = Nearby.answer; val files = Hub.items.map { it.uri }
        if (ans == "no") {
            d.addView(text("${n.name} said not now.", 22f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER; setPadding(0, dpi(10), 0, dpi(4)) })
            d.addView(text("Your files are still in hand.", 14f, Pal.ink2).apply { gravity = Gravity.CENTER })
            d.addView(pill("Pick someone else ›", Pal.WHITE, Pal.dropCard) { again(files) }, lp(-1, dpi(54)).apply { topMargin = dpi(18) })
            d.addView(pill("Done", Pal.navy, Pal.white) { stopHost() }, lp(-1, dpi(52)).apply { topMargin = dpi(10) }); return true }
        if (out.isNotEmpty()) {
            val done = out.none { it.state == "go" } && Hub.items.all { f -> out.any { it.name == f.name && it.state == "ok" } }
            if (done && !landedShown) { landedShown = true; Nearby.endOffer(this); Mover.moving = false; owo?.victory(); TipJar.happy(this); Love.saved(this) }   // landed: stop offering it
            val short = Hub.items.filter { f -> out.none { it.name == f.name && it.state == "ok" } }.map { it.uri }
            if (!done && out.none { it.state == "go" } && System.currentTimeMillis() - Hub.brokeAt > Hub.GRACE) {
                d.addView(text("${files.size - short.size} of ${files.size} landed on ${n.name}.", 22f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, dpi(4)) })
                d.addView(text("They stopped it, or moved too far away.", 14f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dpi(12)) })
                d.addView(card(Pal.glass).apply { setPadding(dpi(8), dpi(8), dpi(8), dpi(2)); out.reversed().take(30).forEach { addView(xRow(it)) } }, lp(-1, -2))
                d.addView(pill("Try again ›", Pal.WHITE, Pal.dropCard) { again(short) }, lp(-1, dpi(54)).apply { topMargin = dpi(16) })
                d.addView(pill("Done", Pal.navy, Pal.white) { stopHost() }, lp(-1, dpi(52)).apply { topMargin = dpi(10) }); return true }
            d.addView(text(if (done) "Landed on ${n.name}!" else "Dropping to ${n.name}", 22f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, dpi(12)) })
            d.addView(speedCard(Hub.net))
            d.addView(card(Pal.glass).apply { setPadding(dpi(8), dpi(8), dpi(8), dpi(2)); out.reversed().take(30).forEach { addView(xRow(it)) } }, lp(-1, -2).apply { topMargin = dpi(12) })
            d.addView(pill(if (done) "Done" else "Stop dropping", Pal.white, if (done) Pal.navy else Pal.rust) { stopHost() }, lp(-1, dpi(52)).apply { topMargin = dpi(16) }); return true }
        val slow = System.currentTimeMillis() - Nearby.offeredAt > if (n.old) 45_000 else 25_000      // 1.4.0 only looks around every 25 s
        d.addView(col(16, 14, 16, 14).apply { background = round(Pal.paleBlue, 20f)
            addView(text(if (ans == "yes") "${n.name} said yes. Connecting…" else if (slow) "No answer from ${n.name} yet" else "Asking ${n.name}…", 18f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER })
            addView(text(if (slow && ans == "") "Is OWO DROP still open there? They can also scan this code." else "They tap yes and it flies. Or they scan this code.", 13f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(3), 0, 0) })
            nearLan?.let { p -> if (slow) addView(pill("Use the Wi-Fi you share instead ›", Pal.navy, Pal.white) { DropService.stop(this@MainActivity); Hub.reset(); Hub.peerName = p.name; nearTo = null; show("sending"); root.postDelayed({ if (screen == "sending") lanSend(p, files) }, 900) }, lp(-1, dpi(46)).apply { topMargin = dpi(10) }) }
        }, lp(-1, -2).apply { topMargin = dpi(6) })
        return false
    }

    // someone asks to send to this phone
    private fun offers() {
        val o = Hub.offers.values.firstOrNull { it.state == "wait" && it.id !in shownOffers } ?: return
        shownOffers += o.id
        if (BuildConfig.DEBUG && intent.getBooleanExtra("autoaccept", false)) { Hop.welcome(this, o); o.at = System.currentTimeMillis(); o.state = "yes"; Hub.changed(); return }   // test hook
        if (o.text.isNotEmpty()) {
            watchGone(o, ask("${o.from.replaceFirstChar { it.uppercase() }} wants to send you a note", "Nothing shows without your yes.",
                Choice("Read it", true) { o.state = "yes"; Hub.changed(); showNote(o.from, o.text) },
                Choice("No thanks") { o.state = "no"; Hub.changed() }, cancelable = false))
            return
        }
        val names = o.files.take(4).joinToString("\n") { "• " + it.first } + if (o.files.size > 4) "\n…and ${o.files.size - 4} more" else ""
        watchGone(o, ask("${o.from.replaceFirstChar { it.uppercase() }} wants to drop ${o.files.size} ${if (o.files.size == 1) "file" else "files"}", "${mb(o.total)} · no data\n\n$names" + tight(o.total),
            Choice(if (o.files.size == 1) "Catch it" else "Catch them", true) {
                if (o.lan && Hub.mode == "") { Hub.xfers.clear(); Hub.peerName = o.from; Hub.status = ""; landedShown = false; Lan.watch(this, o); show("catching") }   // from a computer: watch it land
                Hop.welcome(this, o); o.at = System.currentTimeMillis(); o.state = "yes"; Hub.changed() },
            Choice("No thanks") { o.state = "no"; Hub.changed() }, cancelable = false))
    }

    /** a device joined this phone's own network: nothing shows there until this person lets it in. One question at a time */
    private var guestBox: android.app.Dialog? = null
    private var guest: Hub.Guest? = null
    private fun guests() {
        val now = System.currentTimeMillis()
        Hub.guests.values.forEach { if (it.state == "wait" && now - it.seen > 15_000) it.state = "gone" }       // they left, or closed the page
        guest?.let { g -> if (g.state == "wait" && g in Hub.guests.values) return; guest = null
            guestBox?.let { if (it.isShowing) it.dismiss() }; guestBox = null; getSystemService(android.app.NotificationManager::class.java).cancel(5) }
        val g = Hub.guests.values.firstOrNull { it.state == "wait" } ?: return
        guest = g; val party = Hub.mode == "party"; val n = Hub.items.size
        fun say(s: String) { g.at = System.currentTimeMillis(); g.state = s; Hub.changed() }
        guestBox = ask("Let ${g.who} in?", if (party) "They're at the door, asking to see the party album. Say yes only to someone you know."
            else "They're at the door, asking for your ${if (n == 1) "file" else "$n files"}. Say yes only if it's who you're dropping to.",
            *listOfNotNull(Choice("Let them in", true) { say("yes") },
                if (party) Choice("Let everyone in") { Hub.openDoor = true; Hub.guests.values.forEach { if (it.state == "wait") it.state = "yes" }; Hub.changed() } else null,
                if (g.app != null) Choice("Always let them in") { g.always = true; say("yes") } else null,
                Choice("Not now") { say("no") }).toTypedArray(), cancelable = false)
    }

    /** the sender stopped asking (closed the app, walked off, gave up): close the question instead of leaving a dead yes on screen */
    private fun watchGone(o: Hub.Offer, d: android.app.Dialog) {
        val h = android.os.Handler(mainLooper)
        h.postDelayed(object : Runnable { override fun run() {
            if (!d.isShowing || o.state != "wait") return
            if (System.currentTimeMillis() - o.seen > 15_000) {
                o.state = "gone"; Hub.changed(); d.dismiss()
                getSystemService(android.app.NotificationManager::class.java).cancel(3)
                say("${o.from.replaceFirstChar { it.uppercase() }} stopped waiting, so that question closed.")
                return
            }
            h.postDelayed(this, 2000)
        } }, 2000)
    }

    // ------------------------------------------------------------------ themed sheets (no grey system boxes)
    private class Choice(val label: String, val main: Boolean = false, val go: () -> Unit = {})
    private fun ask(title: String?, msg: String?, vararg cs: Choice, cancelable: Boolean = true, extra: View? = null, typing: Boolean = false): android.app.Dialog {
        val (dlg, box) = openSheet()
        title?.let { box.addView(label(it, 20f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER }, lp(-1, -2)) }
        msg?.let { box.addView(label(it, 15f, Pal.ink2).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }, lp(-1, -2).apply { topMargin = dpi(8) }) }
        extra?.let { box.addView(it, lp(-1, -2).apply { topMargin = dpi(14) }) }
        cs.forEach { c -> box.addView(sheetBtn(c.label, c.main) { dlg.dismiss(); c.go() }, lp(-1, -2).apply { topMargin = dpi(12) }) }
        dlg.setCancelable(cancelable); if (!cancelable) lastSheet = null
        if (typing) dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.show(); return dlg
    }
    /** a typing box in the sheet's colours */
    private fun field(hintText: String, start: String = "", lines: Int = 1) = android.widget.EditText(this).apply {
        hint = hintText; setText(start); textSize = 16f; setTextColor(Pal.navy); setHintTextColor(Pal.ink2); typeface = MED
        background = round(Pal.paleBlue, 16f); setPadding(dpi(16), dpi(14), dpi(16), dpi(14))
        if (lines > 1) { minLines = lines; maxLines = 8; gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        else setSingleLine()
    }

    // ------------------------------------------------------------------ notes
    private var noteMode = false        // the send screen is carrying a note, not files
    private var sendStarted = false     // files or a note already on their way to a phone that lets others send

    /** write a note (or paste a link) for [to] */
    private fun compose(to: String, go: (String) -> Unit) {
        val box = field("A link, a number, a shopping list…", lines = 3)
        ask("Note for $to", null, Choice("Send", true) { box.text.toString().trim().let { if (it.isNotEmpty()) go(it) else say("Write something first.") } },
            Choice("Cancel"), extra = box, typing = true)
        box.requestFocus()
    }

    /** a note that landed: read it, copy it, open its link */
    private fun showNote(from: String, note: String) {
        val link = Regex("https?://\\S+").find(note)?.value
        val body = label(note, 16f, Pal.navy).apply { setTextIsSelectable(true); setLineSpacing(0f, 1.25f); background = round(Pal.paleBlue, 16f); setPadding(dpi(16), dpi(14), dpi(16), dpi(14)) }
        val cs = listOfNotNull(
            Choice("Copy", true) { getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("note", note)); say("Copied.") },
            link?.let { Choice("Open link") { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } catch (_: Exception) { say("No app here opens that link.") } } },
            Choice("Close"))
        ask("✉ Note from ${from.replaceFirstChar { it.uppercase() }}", null, *cs.toTypedArray(), extra = ScrollView(this).apply { addView(body) })
    }

    // ------------------------------------------------------------------ little builders
    private fun lp(w: Int, h: Int) = LinearLayout.LayoutParams(w, h)
    private fun dpi(v: Int) = (this as android.content.Context).dpi(v)
    private fun col(l: Int, t: Int, r: Int, b: Int) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(l), dpi(t), dpi(r), dpi(b)) }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun card(bg: Int) = col(0, 0, 0, 0).apply { background = round(bg, 26f) }
    private fun text(s: String, sp: Float, color: Int, tf: android.graphics.Typeface? = null) = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color); tf?.let { typeface = it }
    }
    private fun pill(s: String, fg: Int, bg: Int, go: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 15f; setTextColor(fg); typeface = MED; background = round(bg, 99f); stateListAnimator = null
        setOnClickListener { go() }
    }
    private fun tip(h: String, b: String, bg: Int) = col(12, 10, 12, 10).apply {
        background = round(bg, 16f); addView(text(h, 13f, Pal.navy, HEAD)); addView(text(b, 12f, Pal.navy))
    }
    private fun bigCard(title: String, sub: String, icon: String, bg: Int, fg: Int, wide: Boolean = false, go: () -> Unit) = col(18, 20, 16, 20).apply {
        background = round(bg, 26f); isClickable = true; isFocusable = true; contentDescription = "$title. $sub"
        foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33000000), null, round(Color.BLACK, 26f))
        val plain = bg == Pal.white
        background = round(bg, 26f, if (plain) Pal.edge else 0x26FFFFFF, 1f); elevation = dp(if (Pal.dark) 2f else 7f)
        if (!plain && Pal.dark) outlineSpotShadowColor = 0xFF6F8CFF.toInt()
        addView(FrameLayout(context).apply {   // the icon sits in a little badge
            background = round(if (plain) Pal.palePeach else 0x26FFFFFF, 99f)
            addView(Icon(context, icon, if (plain) Pal.rust else Pal.WHITE, 26), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }, lp(dpi(48), dpi(48)))
        addView(text(title, if (wide) 21f else 25f, fg, DISPLAY).apply { setPadding(0, dpi(10), 0, 0) })
        addView(text(sub, 13f, if (plain) Pal.ink2 else 0xDDFFFFFF.toInt()))
        setOnClickListener { go() }
    }
    private fun bar(page: LinearLayout, title: String, light: Boolean = false) {
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dpi(6)) }
        r.addView(FrameLayout(this).apply {
            background = round(if (light) 0x26FFFFFF else Pal.glass, 99f, if (light) 0 else Pal.edge, 1f); isClickable = true; contentDescription = "Back"
            addView(Icon(context, "back", if (light) Pal.WHITE else Pal.navy, 22), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            @Suppress("DEPRECATION") setOnClickListener { onBackPressed() }
        }, lp(dpi(44), dpi(44)))
        r.addView(col(12, 0, 0, 0).apply {
            addView(text(title, 24f, if (light) Pal.WHITE else Pal.navy, DISPLAY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (light) addView(text("Party Drop", 12f, 0xCCFFFFFF.toInt()))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(r)
    }
    private fun fileRow(name: String, sub: String, x: Hub.Xfer?, frac: Float, state: String?): View {
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(8), dpi(5), dpi(9), dpi(5)) }
        val (kind, tint) = kindOf(x?.mime, name)
        r.addView(View(this).apply { background = FileTile.Sign(context, kind, tint, if (state == "fail") 0f else if (frac < 0) 1f else frac) }, lp(dpi(46), dpi(46)).apply { marginEnd = dpi(11) })
        val mid = col(0, 0, 0, 0)
        mid.addView(text(name, 14f, Pal.navy, MED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
        if (frac >= 0) {
            val track = LinearLayout(this).apply { background = round(Pal.track, 3f); weightSum = 1f }      // the right length from the first frame: these rows are redrawn all the time
            track.addView(View(this).apply { background = round(if (state == "ok") Pal.greenBar else if (state == "fail") Pal.rust else Pal.orange, 3f) },
                LinearLayout.LayoutParams(0, -1, frac.coerceIn(0f, 1f)))
            mid.addView(track, lp(-1, dpi(6)).apply { topMargin = dpi(6) })
        } else mid.addView(text(sub, 12f, Pal.ink2))
        r.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        if (state != null) r.addView(text(sub, 12f, Pal.WHITE, MED).apply { gravity = Gravity.CENTER; setPadding(dpi(9), dpi(3), dpi(9), dpi(4))      // on its own dark pill: it must read on any picture
            background = round(if (state == "ok") 0xE61F7A4D.toInt() else if (state == "fail") 0xE6B23A12.toInt() else 0xCC14324A.toInt(), 99f) }, lp(-2, -2).apply { marginStart = dpi(16) })
        return r
    }
    private fun xRow(x: Hub.Xfer): View {
        val f = if (x.size > 0) x.done.toFloat() / x.size else if (x.state == "ok") 1f else 0f
        val sub = when (x.state) { "ok" -> "Landed"; "fail" -> if (x.full) "No space" else "Missed"; else -> "${(f * 100).toInt()}%" }
        // its picture comes in with the file: faint at take-off, full when it has landed
        return fileRow(x.name, sub, x, f, x.state).apply { clipToOutline = true; layoutParams = lp(-1, -2).apply { bottomMargin = dpi(6) }
            background = FileTile.dress(this@MainActivity, FileTile.of(this@MainActivity, x, dpi(128), dpi(56)), Pal.white, Pal.edge, strength = if (x.state == "fail") 60 else (70 + 185 * f.coerceIn(0f, 1f)).toInt()) }
    }
    private fun qr(s: String) = qrCache.getOrPut(s) {
        val n = 600
        val m = QRCodeWriter().encode(s, BarcodeFormat.QR_CODE, n, n, mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.CHARACTER_SET to "UTF-8"))
        val px = IntArray(n * n) { if (m[it % n, it / n]) Pal.NAVY else Pal.WHITE }
        Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }
    /** where view v sits, in overlay o's coordinates */
    private fun rectIn(o: View, v: View): android.graphics.RectF? {
        if (!v.isAttachedToWindow || v.width == 0) return null
        val a = IntArray(2); val b = IntArray(2); v.getLocationInWindow(a); o.getLocationInWindow(b)
        return android.graphics.RectF((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat(), (a[0] - b[0] + v.width).toFloat(), (a[1] - b[1] + v.height).toFloat())
    }
    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    /** data jokes only where data is costly */
    private fun footer() = if (Region.dataCostly(this)) "Zero bars. Zero data. Zero problems." else "Your files, straight across. No cloud, no wait."
}
