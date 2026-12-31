package com.owo.drop

// Keeps the drop network, the web server and any transfer alive while the screen is off.
// Shows one quiet notification with progress, and asks "Catch them?" when someone offers files.
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import org.json.JSONObject

class DropService : Service() {
    companion object {
        const val HOST = "host"; const val JOIN = "join"; const val STOP = "stop"
        @Volatile var running: DropService? = null
        // the mode is set right away, so the screen never sees "nothing running" before the service starts
        fun host(c: Context, mode: String) { Hub.mode = mode; Nearby.letGo(); if (Hub.net == null) Hub.status = "Opening your drop network…"; Hand.start(c, Intent(c, DropService::class.java).setAction(HOST).putExtra("mode", mode)) }
        fun join(c: Context, ssid: String, pass: String) { Hub.mode = "join"; Nearby.letGo(); Hub.status = "Joining the drop…"; Hand.start(c, Intent(c, DropService::class.java).setAction(JOIN).putExtra("ssid", ssid).putExtra("pass", pass)) }
        fun stop(c: Context) { c.startService(Intent(c, DropService::class.java).setAction(STOP)) }
        /** set by the screen: what to do with a joined drop (catch its files, or send ours) */
        @Volatile var joinedInfo: JSONObject? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var host: Host? = null
    private var server: Server? = null
    private var join: Join? = null
    private var wake: PowerManager.WakeLock? = null
    private var radio: Radio? = null
    @Volatile private var stopping = false
    private val tick = object : Runnable { override fun run() { notifyNow(); server?.sweep(); main.postDelayed(this, 1000) } }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate(); running = this
        getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(NotificationChannel("drop", "Drops in progress", NotificationManager.IMPORTANCE_LOW))
            createNotificationChannel(NotificationChannel("offer", "Someone wants to drop to you", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        startForeground(1, build("Getting ready…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        when (i?.action) {
            HOST -> startHost(i.getStringExtra("mode") ?: "drop")
            JOIN -> startJoin(i.getStringExtra("ssid") ?: "", i.getStringExtra("pass") ?: "")
            STOP -> { end(); return START_NOT_STICKY }
        }
        if (wake == null) wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "owodrop:xfer").apply { acquire(3 * 60 * 60 * 1000L) }
        if (radio == null) radio = Radio(this)
        main.removeCallbacks(tick); main.post(tick)
        return START_NOT_STICKY
    }

    private fun startHost(mode: String) {
        Hub.mode = mode
        if (host != null) { Hub.changed(); return }    // already open, or still opening: just switch mode (more files added, a quick second share, a double tap)
        Hub.error = ""; Hub.status = "Opening your drop network…"; Hub.changed()
        val h = Host(this); host = h
        h.start { net, err ->
            if (net == null) { Hub.error = err ?: "Couldn't open the drop network."; Hub.status = ""; Hub.changed(); end(keepError = true); return@start }
            try {
                Hub.closeDoor()
                server = Server(this, ::offered, ::landed, onGuest = if (net.guarded) ::knocked else null).apply { start(net.ip) }
                Hub.net = net
                if (BuildConfig.DEBUG) android.util.Log.i("OwoDrop", "net ${net.ssid} | ${net.pass} | ${net.freq} | ${net.url}")
                Hub.status = when (mode) { "catch" -> "Ready. Waiting for someone to send."; "party" -> "Party's on!"; else -> "Ready to drop." }
            } catch (e: Exception) { Hub.error = "Couldn't start sharing: ${e.message}"; end(keepError = true) }
            Hub.changed()
        }
    }

    /** close and reopen the drop network (old-phone mode switched); the picked files stay */
    fun reopen() { val mode = Hub.mode; server?.stop(); server = null; host?.stop(); host = null; Hub.net = null; Hub.lanKey = null; startHost(mode) }

    /** Same Wi-Fi mode on: close the drop network and serve on this phone's normal Wi-Fi, where a laptop keeps its internet.
     *  false = this phone isn't on any Wi-Fi a laptop could share. Off: back to the phone's own network. */
    fun sameWifi(on: Boolean): Boolean {
        if (!on) { reopen(); return true }
        val ip = NetUtil.lanIp() ?: return false
        server?.stop(); server = null; host?.stop(); host = null
        val key = (1..5).map { "abcdefghjkmnpqrstuvwxyz23456789".random() }.joinToString("")
        return try {
            server = Server(this, ::offered, ::landed, key).apply { start(ip) }
            Hub.lanKey = key; Hub.net = Hub.Net("", "", 0, ip, NetUtil.PORT); Hub.changed(); true
        } catch (_: Exception) { reopen(); false }
    }

    private fun startJoin(ssid: String, pass: String) {
        Hub.mode = "join"; Hub.error = ""; Hub.status = "Joining the drop…"; Hub.xfers.clear(); Hub.changed(); stopping = false
        if (host != null) {        // this phone was showing its own code when a nearby phone knocked: close that network first
            server?.stop(); server = null; host?.stop(); host = null; Hub.net = null; Hub.lanKey = null
            main.postDelayed({ if (!stopping) startJoin(ssid, pass) }, 900); return
        }
        val j = Join(this); join = j
        j.go(ssid, pass) { ok, why ->
            if (!ok) { Hub.error = why ?: "Couldn't join the drop."; Hub.status = ""; Hub.changed(); end(keepError = true); return@go }
            Thread {
                try {
                    // no answer for a moment: their phone is asking "Let them in?"
                    main.postDelayed({ if (join === j && joinedInfo == null && Hub.status == "Joining the drop…") { Hub.status = "Almost in! They tap \"Let them in\" on their phone…"; Hub.changed() } }, 1500)
                    var got: JSONObject? = null; val t0 = System.currentTimeMillis()
                    while (got == null && join === j && System.currentTimeMillis() - t0 < 120_000) got = Catcher.info(this, j.network)
                    if (join !== j) return@Thread
                    val info = got ?: throw IllegalStateException("no answer")
                    joinedInfo = info; Hub.peerName = info.optString("name", "Someone")
                    if (info.optString("mode") == "party") { Hub.partyName = info.optString("party"); partyGot.clear(); startPartyPoll() }
                    Hub.status = "joined"; Hub.changed()            // the screen now shows "Catch them?" or the send picker
                } catch (e: Exception) { if (join !== j) return@Thread
                    Hub.error = if (e is Catcher.NotNow) "They said not now." else "Joined, but the drop didn't answer. Scan again."; Hub.changed(); main.post { end(keepError = true) } }
            }.start()
        }
    }

    // ---------------------------------------------------------------- Party Drop
    private val partyGot = HashSet<Int>()
    @Volatile var partyBusy = ""                 // "", "adding", "getting"
    private fun startPartyPoll() {
        Thread {
            while (join != null && !stopping) {
                try { val i = Catcher.info(this, join?.network, inside = true); if (i == null) continue; if (i.optString("mode") == "party") { joinedInfo = i; Hub.partyName = i.optString("party"); Hub.changed() } else break } catch (_: Exception) {}
                Thread.sleep(3000)
            }
        }.start()
    }
    fun gotCount() = partyGot.size
    fun joinNet() = join?.network
    fun partyAdd(uris: List<Uri>) {
        if (Hub.mode == "party") {        // I'm the host: my pics join the album straight from my phone
            Server(this, {}, {}).describe(uris).forEach { Hub.addPic(it.name, it.size, it.mime, "You", it.uri) }; return
        }
        partyBusy = "adding"; Hub.changed()
        Thread {
            val items = Server(this, {}, {}).describe(uris)
            val n = try { Catcher.partyAdd(this, join?.network, items) { stopping } } catch (_: Exception) { 0 }
            Stats.moved(this, Hub.xfers.filter { !it.incoming && it.state == "ok" }.sumOf { it.done })
            partyBusy = ""; Hub.status = if (n == items.size) "party:Added ${items.size} to the album" else "party:$n of ${items.size} added. Stay close and try again."; Hub.changed()
        }.start()
    }
    fun partyGetAll() {
        val info = joinedInfo ?: return
        partyBusy = "getting"; Hub.changed()
        Thread {
            val arr = info.optJSONArray("album") ?: org.json.JSONArray()
            val pics = (0 until arr.length()).map { arr.getJSONObject(it) }
            val t0 = System.currentTimeMillis()
            val n = Catcher.partyGet(this, join?.network, pics, Hub.partyName, partyGot) { stopping }
            val bytes = Hub.xfers.filter { it.incoming && it.state == "ok" }.sumOf { it.done }
            if (n > 0) Stats.landed(this, "$n party pics", Hub.partyName.ifBlank { "a party" }, bytes, (System.currentTimeMillis() - t0) / 1000)
            partyBusy = ""; Hub.status = "party:Saved $n in Pictures › OWO DROP › ${Hub.partyName}"; Hub.changed()
        }.start()
    }

    /** the screen said "Catch them" */
    fun catchNow() {
        val info = joinedInfo ?: return
        val files = info.optJSONArray("files") ?: return
        Hub.status = "Catching from ${Hub.peerName}"; Hub.changed()
        Thread {
            val t0 = System.currentTimeMillis()
            var all = files; var at = 0; var n = 0
            while (true) {
                n += Catcher.catchAll(this, join?.network, all, Hub.peerName, info.optInt("lanes", 1).coerceIn(1, Lanes.N), at) { stopping }; at = all.length()
                // did they add some meanwhile? Same drop, same yes
                val now = if (stopping) null else try { Catcher.info(this, join?.network, inside = true)?.optJSONArray("files") } catch (_: Exception) { null }
                if (now == null || now.length() <= at) break
                all = now
            }
            val bytes = Hub.xfers.filter { it.state == "ok" }.sumOf { it.done }
            if (n > 0) Stats.landed(this, label(all.length(), all.optJSONObject(0)?.optString("name") ?: "files", all.optJSONObject(0)?.optString("mime") ?: ""), Hub.peerName, bytes, (System.currentTimeMillis() - t0) / 1000)
            Hub.status = if (n == all.length()) "landed" else "partial"; Hub.changed()
            main.post { leaveJoin() }
        }.start()
    }

    @Volatile var out: Catcher.Out? = null; private set
    /** the screen picked files to send to a phone in "Let someone send to me" */
    fun sendNow(uris: List<Uri>) {
        Thread {
            val o = Catcher.Out(Server(this, {}, {}).describe(uris)); out = o
            val msg = try { Catcher.send(this, join?.network, o, Hub.peerName) { stopping } } catch (e: Exception) { "That didn't go through. Stay close and try again." }
            if (stopping) return@Thread
            val bytes = Hub.xfers.filter { it.state == "ok" }.sumOf { it.done }
            Stats.moved(this, bytes)
            Hub.left = Hub.missed(o.items); Hub.status = "sent:$msg"; Hub.changed()
            main.post { leaveJoin() }
        }.start()
    }

    /** the screen wrote a note for a phone in "Let someone send to me" */
    fun sendNote(note: String) {
        Thread {
            val msg = try { Catcher.sendNote(this, join?.network, note, Hub.peerName) { stopping } } catch (e: Exception) { "That didn't go through. Stay close and try again." }
            Hub.status = "sent:$msg"; Hub.changed()
            main.post { leaveJoin() }
        }.start()
    }

    private fun leaveJoin() { join?.leave(); join = null; joinedInfo = null; if (host == null) stopSelfSoft() }

    private fun offered(o: Hub.Offer) {
        main.post {
            Hub.changed()
            val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, "offer").setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(if (o.text.isNotEmpty()) "${o.from.replaceFirstChar { it.uppercase() }} wants to send you a note" else "${o.from.replaceFirstChar { it.uppercase() }} wants to drop ${o.files.size} ${if (o.files.size == 1) "file" else "files"}")
                .setContentText(if (o.text.isNotEmpty()) "Tap to read it" else "${mb(o.total)} · tap to catch them").setContentIntent(open).setAutoCancel(true).build()
            getSystemService(NotificationManager::class.java).notify(3, n)
            main.postDelayed({ if (o.state == "wait") { o.state = "no"; Hub.changed() } }, 120_000)   // unanswered offers expire
        }
    }

    /** a device joined and wants to look inside: the screen asks "Let them in?"; if DROP isn't in front, a notification says so */
    private fun knocked(g: Hub.Guest) {
        Hub.changed()
        if (Lan.shown) return
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(5, Notification.Builder(this, "offer").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Let ${g.who} in?").setContentText("Tap to answer. They're waiting.").setContentIntent(open).setAutoCancel(true).setTimeoutAfter(120_000).build())
    }

    private var landedRun: Runnable? = null
    private fun landed(x: Hub.Xfer) {
        Stats.moved(this, x.done)
        // one "landed" entry per batch: written 3 s after the last file of an offer arrives
        landedRun?.let { main.removeCallbacks(it) }
        landedRun = Runnable {
            val got = Hub.xfers.filter { it.incoming && it.state == "ok" && it.peer == x.peer }
            if (got.isNotEmpty()) Stats.addLanded(this, label(got.size, got[0].name, got[0].mime), x.peer, got.sumOf { it.done }, 0)
        }.also { main.postDelayed(it, 3000) }
    }

    private fun label(n: Int, first: String, mime: String) = if (n == 1) first else when {
        mime.startsWith("image/") -> "$n photos"; mime.startsWith("video/") -> "$n videos"; mime.startsWith("audio/") -> "$n songs"; else -> "$n files" }

    private var lastSum = 0L; private var lastT = 0L; @Volatile var speed = 0.0
    private fun notifyNow() {
        val sum = Hub.xfers.sumOf { it.done }; val now = System.currentTimeMillis()
        if (lastT > 0) speed = (sum - lastSum) * 1000.0 / (now - lastT).coerceAtLeast(1)
        lastSum = sum; lastT = now
        val active = Hub.xfers.filter { it.state == "go" }
        val text = when {
            active.isNotEmpty() -> "${active.size} moving · ${Meter.rate(Meter.now())}" + Meter.left().let { if (it.isEmpty()) "" else " · $it" }
            Hub.mode == "drop" -> "Your drop is open: ${Hub.items.size} ${if (Hub.items.size == 1) "file" else "files"}"
            Hub.mode == "catch" -> "Waiting for someone to send"
            Hub.mode == "party" -> "Party Drop: ${Hub.album.size} pics · ${Hub.friendsIn()} friends in"
            else -> Hub.status.ifBlank { "Working…" }
        }
        getSystemService(NotificationManager::class.java).notify(1, build(text))
        Hub.changed()
    }

    private fun build(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, DropService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "drop").setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("OWO DROP")
            .setContentText(text).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }

    private fun stopSelfSoft() { main.postDelayed({ if (host == null && join == null) end() }, 500) }

    fun end(keepError: Boolean = false) {
        stopping = true
        main.removeCallbacks(tick)
        Catcher.hangUp(); server?.stop(); server = null
        val h = host; val j = join; host = null; join = null
        main.postDelayed({ h?.stop(); j?.leave() }, 300)          // the goodbye travels first, then the network goes
        Hub.net = null; Hub.lanKey = null
        val err = Hub.error; val st = Hub.status
        if (!keepError) { Hub.items = emptyList(); Hub.offers.clear() }; Hub.closeDoor()
        Hub.mode = ""; Hub.error = err; Hub.status = if (st == "landed" || st == "partial" || st.startsWith("sent:")) st else ""
        Hub.changed()
        try { wake?.release() } catch (_: Exception) {}; wake = null; radio?.off(); radio = null
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onDestroy() { running = null; main.removeCallbacks(tick); server?.stop(); host?.stop(); join?.leave(); super.onDestroy() }
}
