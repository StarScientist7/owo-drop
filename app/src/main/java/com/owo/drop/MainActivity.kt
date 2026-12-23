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
    private var pcSlot: LinearLayout? = null; private var pcSeen = ""   // DROP for PC: computers on this Wi-Fi, on Home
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
        handle(intent)
        if (screen == "home") root.postDelayed({ if (screen == "home" && !isFinishing) welcomeOrTip() }, 900)
    }
    /** Day flight / night flight: the phone switched theme while OWO DROP was open */
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if (forcedNight != null) return
        Pal.sync(this)
        if (Pal.dark != shownDark) show(screen)
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }
    override fun onResume() {
        PcKit.refresh(this); AppKit.resume(this); if (Hub.mode == "") Nearby.start(this)            // keeps the Windows copy of DROP for PC fresh (unmetered only)
        super.onResume(); Hub.listen(listener); Lan.start(this); refresh()
        Updater.resume(this); Love.onReply = { Kit.reply(this, it) }; Love.resume(this)
        if (screen == "home") nudges()
        Updater.check(this, Kit.REPO, false) { r -> updStrip(); if (screen == "home") r?.let { offerUpdate(it) } }
    }
    // nearby discovery only while DROP is on screen (a drop to a nearby phone keeps announcing until it ends)
    override fun onPause() { if (nearTo == null) Nearby.stop(); Lan.stopWhenIdle(); Hub.unlisten(listener); Love.onReply = null; Love.pause(this); super.onPause() }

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
    private fun about() = Kit.about(this, onTour = { tour() }, onUpdate = { Kit.checkNow(this) { offerUpdate(it) } }, onShare = { Kit.share(this) }, onLook = { show(screen); Widgets.refresh(this) })
    /** first open: welcome + tour; later: What's new once after an update, or now and then a tip */
    private fun welcomeOrTip() {
        if (!Tour.welcomed(this)) { WhatsNew.mark(this); Tour.welcome(this, "OWO DROP") { tour() }; return }
        if (WhatsNew.due(this)) { Kit.whatsNew(this); return }
    }
    private fun tour() {
        if (screen != "home") show("home")
        val sc = scroll ?: return
        sc.post { sc.smoothScrollTo(0, 0); Tour.run(this, sc, listOf(
            Stop("drop", "Pick photos, videos, apps or whole folders. OWO DROP opens its own little Wi-Fi: your friend scans the code and catches them. No data, no internet.", { listOfNotNull(dropCardV) }),
            Stop("catch", "Getting files? Tap Catch and scan your friend's code. Friend has no OWO DROP? Tap the button at the bottom of the camera and they send to your code instead.", { listOfNotNull(catchCardV) }),
            Stop("party drop", "At a party, wedding or class trip: everyone adds their pics to one album and gets everyone else's. No more \"send me the pics\".", { listOfNotNull(partyV) }),
            Stop("keepsakes", "Friends who type your invite code earn you keepsakes: 5 friends get you the Silver Pin, 20 get you the Gold Crown plus First Class. Your code and how close you are live under the paper plane.", { listOfNotNull(toolsV) }),
            Stop("share and  i ", "The paper plane shares OWO DROP with a friend. The  i  holds updates, back up, Support OWO and this tour again.", { listOfNotNull(toolsV) }))) }
    }

    // ------------------------------------------------------------------ entry points
    private fun handle(i: Intent?) {
        i ?: return
        if (i.getStringExtra("owo_widget") == "catch") { i.removeExtra("owo_widget"); if (Hub.mode == "") scan(); return }
        val uris = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) { i.action = null; picked(uris, "drop") }
        val testParty = i.hasExtra("party")
        if (BuildConfig.DEBUG && i.getBooleanExtra("testfiles", false)) { i.removeExtra("testfiles"); Thread {   // test hook: files made inside the test copy's own folder
            val dir = java.io.File(getExternalFilesDir(null), "test").apply { mkdirs() }
            val big = java.io.File(dir, "big-test.bin"); if (!big.exists()) big.outputStream().use { o -> val r = java.util.Random(7); val b = ByteArray(1 shl 20); repeat(60) { r.nextBytes(b); o.write(b) } }
            val pic = java.io.File(dir, "sky photo.jpg"); if (!pic.exists()) pic.outputStream().use { o -> Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Pal.sky) }.compress(Bitmap.CompressFormat.JPEG, 90, o) }
            val note = java.io.File(dir, "note.txt"); note.writeText("OWO DROP test note\n")
            val us = listOf(big, pic, note).map { Uri.fromFile(it) }
            runOnUiThread { if (testParty) root.postDelayed({ picked(us, "party") }, 4000) else picked(us, "drop") } }.start() }
        if (BuildConfig.DEBUG) i.getStringExtra("party")?.let { name -> i.removeExtra("party"); Hub.partyName = name; needPerms { DropService.host(this, "party"); show("party") } }
        if (BuildConfig.DEBUG) i.getStringExtra("join")?.let { i.removeExtra("join"); scanned(it) }   // test hook: skip the camera
    }

    @Deprecated("Activity result") override fun onActivityResult(r: Int, code: Int, data: Intent?) {
        if (Kit.backupResult(this, r, code == RESULT_OK, data?.data) { show("home") }) return
        super.onActivityResult(r, code, data)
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

    private fun picked(uris: List<Uri>, forWhat: String) {
        if (uris.isEmpty()) return
        if (forWhat == "send") { sendStarted = true; show("sending"); DropService.running?.sendNow(uris); return }
        if (forWhat.startsWith("pc:")) { val p = Lan.pcs[forWhat.removePrefix("pc:")] ?: return say("That computer went quiet. Is DROP still open on it?")
            Hub.xfers.clear(); landedShown = false; show("sending"); Lan.send(this, p, uris); return }
        if (forWhat == "party") { DropService.running?.partyAdd(uris); return }
        val items = Server(this, {}, {}).describe(uris)
        Hub.items = (Hub.items + items).distinctBy { it.uri }
        needPerms { if (wifiOn()) { DropService.host(this, "drop"); step2 = false; show("drop") } }
    }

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
    /** CAUGHT SHELF (DROP feature #4) */
    private fun shelf() = ShelfView(this, { parts -> AppKit.install(this, parts) }, { uris -> picked(uris, "drop") }) {
        val u = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2FOWO%20DROP")
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "vnd.android.document/directory").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (_: Exception) { try { startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) } catch (_: Exception) { say("Open Files › Download › OWO DROP") } }
    }.show()
    private fun galleryForMove() {
        val i = Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
        try { startActivityForResult(i, 10) } catch (_: Exception) { files() }
    }
    /** the tabbed picker (Apps · Photos · Videos · Music · Files), one basket, one drop */
    private fun pick(forWhat: String) {
        afterPick = forWhat
        picker = Picker(this) { uris -> picker = null; picked(uris, forWhat) }.also { it.show() }
    }
    private fun files() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }, 11)

    /** this phone shows a code so anyone can send to it (with or without OWO DROP) */
    private fun catchHost() = needPerms { if (wifiOn()) { DropService.host(this, "catch"); step2 = false; show("catchhost") } }
    private fun scan() {
        val o = ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Scan the code on their screen")
            .setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(Scan::class.java)
        startActivityForResult(o.createScanIntent(this), 30)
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
        screen = s; root.removeAllViews(); dyn = null; owo = null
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
            "party", "partyguest" -> { bar(page, Hub.partyName.ifBlank { "Party Drop" }, light = true); strip(page, 104); owo?.party = true; owo?.partyName = Hub.partyName; dyn(page) }
            else -> { bar(page, when (s) { "joining" -> "Catch"; "sending" -> "Drop"; else -> "Catch" }); strip(page, 170); dyn(page) }
        }
        refresh()
    }
    /** OWO's own sky strip (kept outside the refreshing part so he never restarts) */
    private fun strip(page: LinearLayout, h: Int) { owo = Pilot(this).also { page.addView(it, lp(-1, dpi(h))) } }
    private fun dyn(page: LinearLayout) { dyn = col(0, 0, 0, 0).also { page.addView(it, lp(-1, -2)) } }

    private fun home(page: LinearLayout) {
        if (Hub.mode == "") { nearTo = null; Nearby.endOffer(this); Nearby.start(this) }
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
        val skyBox = View(this).also { page.addView(it, lp(-1, dpi(230))) }
        val grid = row()
        val dropCard = bigCard("Drop", "Send files", "up", Pal.dropCard, Pal.WHITE) { pick("drop") }
        val catchCard = bigCard("Catch", "Receive files", "down", Pal.white, Pal.navy) { scan() }     // straight to the camera (STAR, 2026-12-23)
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
        pcSlot = col(0, 0, 0, 0).also { page.addView(it, lp(-1, -2)) }; pcSeen = "-"
        val rec = Stats.recent(this)
        if (rec.length() > 0) {
            val card = card(Pal.glass).apply { setPadding(dpi(16), dpi(14), dpi(16), dpi(8)); background = round(Pal.glass, 26f, Pal.edge, 1f) }
            card.addView(row().apply { gravity = Gravity.CENTER_VERTICAL
                addView(text("LANDED RECENTLY", 11f, Pal.ink2, MED).apply { letterSpacing = 0.12f }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(text("All caught ›", 13.5f, Pal.rust, HEAD).apply { setPadding(dpi(10), dpi(4), 0, dpi(4)); setOnClickListener { shelf() } }) })
            for (i in 0 until minOf(rec.length(), 3)) {
                val e = rec.getJSONObject(i)
                val secs = e.optLong("s")
                card.addView(fileRow(e.optString("l"), "from ${e.optString("f")} · ${mb(e.optLong("b"))}" + (if (secs > 0) " · $secs s" else ""), null, -1f, null))
            }
            page.addView(card, lp(-1, -2).apply { topMargin = dpi(16) })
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

    /** redraws the moving parts of the current screen */
    private var knockBox: android.app.Dialog? = null
    private fun refresh() {
        Nearby.knock?.let { k -> Nearby.knock = null; if (Hub.mode == "") { knockBox?.dismiss()
            knockBox = ask("${k.from} wants to drop to you", "They're right next to you. No data used. You'll see what it is before anything lands.",
                Choice("Let's see", true) { needPerms { if (wifiOn()) { landedShown = false; errBox?.dismiss(); errBox = null; Nearby.stop(); DropService.join(this, k.ssid, k.pass); show("joining") } } },
                Choice("Not now")) } }
        if (Hub.error.isNotEmpty()) {
            val e = Hub.error; Hub.error = ""
            errBox?.dismiss(); errBox = ask(null, e, Choice("OK", true))
            if (screen != "home" && Hub.mode == "") show("home")
            return
        }
        offers()
        if (screen == "home") pcCards()
        val d = dyn ?: return
        if (Hub.mode == "" && screen in listOf("drop", "catchhost", "joining", "party", "partyguest") && Hub.status == "") { show("home"); return }
        if (screen == "joining" && Hub.status == "joined") {
            val info = DropService.joinedInfo
            if (info?.optString("mode") == "party") { Hub.status = ""; show("partyguest"); return }
            if (info?.optString("mode") == "catch" || info?.optJSONArray("files")?.length() == 0) { sendStarted = false; noteMode = false; show("sending"); return }
            show("sheet"); return
        }
        if (screen == "joining" && (Hub.status == "landed" || Hub.status == "partial")) { show("catching"); return }
        d.removeAllViews()
        val active = Hub.xfers.any { it.state == "go" }
        owo?.carry(active, (Meter.live / (20.0 * 1048576)).toFloat())
        when (screen) {
            "drop", "catchhost" -> hostView(d)
            "party", "partyguest" -> partyView(d, screen == "party")
            "joining" -> waitView(d, Hub.status.ifBlank { "Joining the drop…" })
            "sheet" -> sheetView(d)
            "catching" -> moveView(d, true)
            "sending" -> moveView(d, false)
        }
    }

    private fun hostView(d: LinearLayout) {
        val net = Hub.net
        val catching = screen == "catchhost"
        if (net == null) { waitView(d, Hub.status.ifBlank { "Opening your drop network…" }); return }
        nearTo?.let { n -> if (Hub.lanKey == null) { Nearby.offerTo(this, n, net)
            d.addView(text("Telling ${n.name}… they'll get a \"wants to drop\" message. Or they can scan.", 13.5f, Pal.navy, MED).apply { gravity = Gravity.CENTER; background = round(Pal.paleBlue, 16f); setPadding(dpi(12), dpi(10), dpi(12), dpi(10)) }, lp(-1, -2).apply { topMargin = dpi(8) }) } }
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
            list.addView(pill("Add more", Pal.navy, Pal.white) { pick("drop") }, lp(-1, dpi(44)).apply { topMargin = dpi(10); bottomMargin = dpi(8) })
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
        v.addView(text("Any phone's camera or code scanner works, iPhones too.", 13f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(4), 0, dpi(10)) }, lp(-1, -2))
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
            addView(text(net.url.removePrefix("http://"), 22f, Pal.NAVY, HEAD).apply { setTextIsSelectable(true); setPadding(0, dpi(6), 0, dpi(4)) })
            addView(text("Same address every time: the browser fills it in next time. The page also offers OWO DROP for PC, straight from this phone. After that, nothing to type.", 12f, Pal.ink2)) },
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
        val peers = xs.filter { it.state == "go" }.map { it.peer }.distinct().size
        val c = row().apply { gravity = Gravity.CENTER_VERTICAL; background = round(Pal.dropCard, 24f, 0x26FFFFFF, 1f); setPadding(dpi(18), dpi(14), dpi(18), dpi(14)) }
        val left = col(0, 0, 0, 0)
        left.addView(text(Meter.rate(if (after) Meter.average else sp), 27f, Pal.WHITE, DISPLAY))
        val done = xs.sumOf { it.done }; val total = xs.sumOf { it.size.coerceAtLeast(0) }
        left.addView(text(if (xs.isEmpty()) "Waiting for the first catch" else "${if (peers > 0) "$peers moving · " else if (after) "Average · " else ""}${mb(done)} of ${mb(total)}", 13f, 0xCCFFFFFF.toInt()))
        c.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        if (net != null) c.addView(text(if (Hub.lanKey != null) "Your Wi-Fi" else if (net.freq >= 4900) "5 GHz" else "2.4 GHz", 12f, Pal.navy, MED).apply { background = round(Pal.white, 99f); setPadding(dpi(10), dpi(5), dpi(10), dpi(5)) })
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
        val landed = st == "landed" || st == "partial" || st.startsWith("sent:Landed!") || st.startsWith("sent:Note delivered") || Regex("^sent:[1-9]\\d* of ").containsMatchIn(st)
        if (finished && !landedShown) { landedShown = true
            if (landed) { owo?.victory()
                if (incoming && DropService.joinedInfo?.optBoolean("move") == true) owo?.say("Welcome to your new phone ✈")
                if (!incoming) Mover.moving = false; if (Hub.xfers.any { it.state == "ok" }) { TipJar.happy(this); Love.saved(this) } }
            else owo?.say(if (st.contains("no thanks")) "Fair enough. Next time!" else "Hmm, no landing this time.") }
        val title = when {
            st == "landed" -> "All landed!"
            st == "partial" -> "Some didn't make it"
            st.startsWith("sent:") -> st.removePrefix("sent:")
            incoming -> "Catching from ${Hub.peerName}"
            else -> st.ifBlank { "Pick what to drop to ${Hub.peerName}" }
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
            else d.addView(pill("Stop", Pal.white, Pal.rust) { noteMode = false; DropService.stop(this); Hub.reset(); show("home") }, lp(-1, dpi(52)).apply { topMargin = dpi(16) })
            return
        }
        if (!finished || landed) d.addView(speedCard(null))   // nothing flew: no speed to show
        val list = card(Pal.glass).apply { setPadding(dpi(16), dpi(12), dpi(16), dpi(6)) }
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
            if (incoming) d.addView(text("Saved in Pictures, Movies, Music or Download › OWO DROP", 12f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(10), 0, 0) })
        } else d.addView(pill("Stop", Pal.white, Pal.rust) { DropService.stop(this); Hub.reset(); show("home") }, lp(-1, dpi(52)).apply { topMargin = dpi(16) })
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
            Mover.moving = false; nearTo = null; Nearby.endOffer(this)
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
            "catch" -> show("home")
            else -> if (Hub.xfers.any { it.state == "go" }) moveTaskToBack(true) else { DropService.stop(this); Hub.reset(); show("home") }
        }
    }

    /** computers running DROP for PC on this Wi-Fi: tap one to send it files */
    private var nearTo: Nearby.Phone? = null
    private fun pcCards() {
        val slot = pcSlot ?: return
        val pcs = Lan.nearby(); val near = Nearby.list().filter { n -> pcs.none { it.id.take(12) == n.id } }
        val sig = pcs.joinToString { it.ip + it.name } + "|" + near.joinToString { it.id + it.name } + Nearby.allowed(this)
        if (sig == pcSeen) return
        pcSeen = sig; slot.removeAllViews()
        // PHONES NEARBY (no shared Wi-Fi needed)
        if (near.isNotEmpty()) slot.addView(card(Pal.glass).apply { setPadding(dpi(16), dpi(12), dpi(10), dpi(6)); background = round(Pal.glass, 26f, Pal.edge, 1f)
            addView(text("PHONES NEARBY · NO CODE NEEDED", 11f, Pal.ink2, MED).apply { letterSpacing = 0.12f })
            near.forEach { n -> addView(row().apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(8), 0, dpi(8)); isClickable = true; contentDescription = "Send files to ${n.name}"
                addView(text("📱", 22f, Pal.navy), lp(dpi(40), -2))
                addView(col(0, 0, 0, 0).apply { addView(text(n.name, 16f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }); addView(text("Has OWO DROP open · tap to send", 12f, Pal.ink2)) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(Icon(context, "next", Pal.navy, 18))
                setOnClickListener { nearTo = n; pick("drop") } }) } }, lp(-1, -2).apply { topMargin = dpi(12) })
        else if (!Nearby.allowed(this)) slot.addView(text("See nearby phones without scanning a code ›", 13.5f, Pal.rust, MED).apply {
            gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, 0); isClickable = true
            setOnClickListener { needPerms { Nearby.start(this@MainActivity); refresh() } } }, lp(-1, -2))
        if (pcs.isEmpty()) return
        val card = card(Pal.glass).apply { setPadding(dpi(16), dpi(12), dpi(10), dpi(6)); background = round(Pal.glass, 26f, Pal.edge, 1f) }
        card.addView(text(if (pcs.all { it.kind == "pc" }) "COMPUTERS ON THIS WI-FI" else "DEVICES ON THIS WI-FI", 11f, Pal.ink2, MED).apply { letterSpacing = 0.12f })
        pcs.forEach { p -> card.addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(8), 0, dpi(8)); isClickable = true; contentDescription = "Send files to ${p.name}"
            addView(text(if (p.kind == "phone") "📱" else "💻", 22f, Pal.navy), lp(dpi(40), -2))
            addView(col(0, 0, 0, 0).apply { addView(text(p.name, 16f, Pal.navy, HEAD).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }); addView(text("Tap to send files", 12f, Pal.ink2)) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(FrameLayout(context).apply { addView(Icon(context, "pen", Pal.WHITE, 20), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)); contentDescription = "Send a note to ${p.name}"
                background = round(Pal.rust, 99f); isClickable = true; setOnClickListener { compose(p.name) { t -> val q = Lan.pcs[p.ip] ?: return@compose say("That computer went quiet. Is DROP still open on it?")
                    Hub.xfers.clear(); landedShown = false; noteMode = true; show("sending"); Lan.sendNote(this@MainActivity, q, t) } } }, LinearLayout.LayoutParams(dpi(40), dpi(40)).apply { marginEnd = dpi(10) })
            addView(Icon(context, "next", Pal.navy, 18))
            setOnClickListener { pick("pc:" + p.ip) } }) }
        slot.addView(card, lp(-1, -2).apply { topMargin = dpi(12) })
    }

    // someone asks to send to this phone
    private fun offers() {
        val o = Hub.offers.values.firstOrNull { it.state == "wait" && it.id !in shownOffers } ?: return
        shownOffers += o.id
        if (BuildConfig.DEBUG && intent.getBooleanExtra("autoaccept", false)) { o.state = "yes"; Hub.changed(); return }   // test hook
        if (o.text.isNotEmpty()) {
            watchGone(o, ask("${o.from.replaceFirstChar { it.uppercase() }} wants to send you a note", "Nothing shows without your yes.",
                Choice("Read it", true) { o.state = "yes"; Hub.changed(); showNote(o.from, o.text) },
                Choice("No thanks") { o.state = "no"; Hub.changed() }, cancelable = false))
            return
        }
        val names = o.files.take(4).joinToString("\n") { "• " + it.first } + if (o.files.size > 4) "\n…and ${o.files.size - 4} more" else ""
        watchGone(o, ask("${o.from.replaceFirstChar { it.uppercase() }} wants to drop ${o.files.size} ${if (o.files.size == 1) "file" else "files"}", "${mb(o.total)} · no data\n\n$names",
            Choice("Catch them", true) {
                if (o.lan && Hub.mode == "") { Hub.xfers.clear(); Hub.peerName = o.from; Hub.status = ""; landedShown = false; show("catching") }   // from a computer: watch it land
                o.state = "yes"; Hub.changed() },
            Choice("No thanks") { o.state = "no"; Hub.changed() }, cancelable = false))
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
        dlg.setCancelable(cancelable)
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
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(6), 0, dpi(8)) }
        val (kind, tint) = kindOf(x?.mime, name)
        r.addView(text(kind, 10f, Pal.WHITE, HEAD).apply { gravity = Gravity.CENTER; background = round(tint, 10f); letterSpacing = 0.04f }, lp(dpi(38), dpi(34)).apply { marginEnd = dpi(12) })
        val mid = col(0, 0, 0, 0)
        mid.addView(text(name, 14f, Pal.navy, MED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
        if (frac >= 0) {
            val track = FrameLayout(this).apply { background = round(Pal.track, 3f) }
            track.addView(View(this).apply { background = round(if (state == "ok") Pal.greenBar else if (state == "fail") Pal.rust else Pal.orange, 3f) },
                FrameLayout.LayoutParams(0, -1).also { lpp -> track.post { lpp.width = (track.width * frac.coerceIn(0f, 1f)).toInt(); track.getChildAt(0)?.layoutParams = lpp } })
            mid.addView(track, lp(-1, dpi(6)).apply { topMargin = dpi(6) })
        } else mid.addView(text(sub, 12f, Pal.ink2))
        r.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        if (state != null) r.addView(text(sub, 12f, if (state == "ok") Pal.green else if (state == "fail") Pal.rust else Pal.ink2, MED).apply { setPadding(dpi(10), 0, 0, 0) })
        return r
    }
    /** A little coloured chip saying what kind of file it is */
    private fun kindOf(mime: String?, name: String): Pair<String, Int> {
        val m = mime ?: ""; val e = name.substringAfterLast('.', "").lowercase()
        return when {
            m.startsWith("image") || e in setOf("jpg", "jpeg", "png", "webp", "heic", "gif") || name.endsWith(" photos") || name.endsWith(" party pics") -> "PIC" to 0xFF3D8BD9.toInt()
            name.endsWith(" videos") -> "VID" to 0xFFD9541A.toInt()
            name.endsWith(" songs") -> "MP3" to 0xFF8B5CF6.toInt()
            m.startsWith("video") || e in setOf("mp4", "mkv", "mov", "3gp", "webm", "avi") -> "VID" to 0xFFD9541A.toInt()
            m.startsWith("audio") || e in setOf("mp3", "m4a", "aac", "ogg", "wav", "flac", "opus") -> "MP3" to 0xFF8B5CF6.toInt()
            e == "apk" || m == "application/vnd.android.package-archive" -> "APP" to 0xFF2F9E6A.toInt()
            e == "zip" || e == "rar" || e == "7z" -> "ZIP" to 0xFFB97E3C.toInt()
            name.endsWith(" files") -> "ALL" to 0xFF4A6275.toInt()
            e.isNotEmpty() && e.length <= 4 -> e.uppercase() to 0xFF5B6B8C.toInt()
            else -> "FILE" to 0xFF5B6B8C.toInt()
        }
    }
    private fun xRow(x: Hub.Xfer): View {
        val f = if (x.size > 0) x.done.toFloat() / x.size else if (x.state == "ok") 1f else 0f
        val sub = when (x.state) { "ok" -> "Landed"; "fail" -> "Missed"; else -> "${(f * 100).toInt()}%" }
        return fileRow(x.name, sub, x, f, x.state)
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
