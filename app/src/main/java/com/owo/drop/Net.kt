package com.owo.drop

// The magic trick: instead of hoping two phones find each other on some Wi-Fi (where LocalSend fails),
// the sending phone opens its OWN little 5 GHz network (a Wi-Fi Direct group). Your normal Wi-Fi stays on.
// iPhones and laptops join it like any Wi-Fi; another OWO DROP joins it as a Wi-Fi Direct client.
import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

object NetUtil {
    const val GO_IP = "192.168.49.1"            // a Wi-Fi Direct group owner is always here
    const val PORT = 8080
    fun ipv4(): List<Pair<String, String>> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { n -> n.inetAddresses.toList().filterIsInstance<Inet4Address>().map { it.hostAddress!! to n.name } }
    } catch (_: Exception) { emptyList() }
    /** this phone's address on the normal Wi-Fi (or hotspot / cable), never the drop network's */
    fun lanIp(): String? = ipv4().firstOrNull { (ip, n) -> (n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("ap") || n.startsWith("eth")) && !ip.startsWith("192.168.49.") }?.first
    /** still inside a drop's own network? (Wi-Fi Direct: once the sender closes it, it never comes back) */
    fun onDrop() = ipv4().any { it.first.startsWith("192.168.49.") }
    fun deviceName(c: Context): String =
        (Settings.Global.getString(c.contentResolver, "device_name") ?: Build.MODEL ?: "Phone").trim().ifBlank { "Phone" }
    fun open(net: Network?, url: String, timeoutMs: Int = 8000): HttpURLConnection =
        ((net?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection).apply {
            connectTimeout = timeoutMs; readTimeout = 20000; useCaches = false
        }
}

/** Opens this phone's own network. 5 GHz when the phone allows it, else whatever band works. */
@SuppressLint("MissingPermission")
class Host(private val c: Context, private val quiet: Boolean = false) {
    companion object {   // old-phone mode: open the drop on 2.4 GHz so phones/laptops without 5 GHz can see it
        private fun p(c: Context) = c.getSharedPreferences("net", Context.MODE_PRIVATE)
        fun oldPhones(c: Context) = p(c).getBoolean("oldPhones", false)
        fun setOldPhones(c: Context, on: Boolean) = p(c).edit().putBoolean("oldPhones", on).apply()
    }
    private val m = c.getSystemService(WifiP2pManager::class.java)
    private val ch = m.initialize(c, Looper.getMainLooper(), null)
    private val h = Handler(Looper.getMainLooper())
    @Volatile private var stopped = false

    fun start(done: (Hub.Net?, String?) -> Unit) {
        val name = NetUtil.deviceName(c).replace(Regex("[^A-Za-z0-9 '._-]"), "").take(14).trim().ifBlank { "Phone" }
        val ab = "abcdefghjkmnpqrstuvwxyz"
        val ssid = "DIRECT-" + ab.random() + ab.random() + "-OWO $name"
        // a phone tapped on the radar gets the way in sealed, nobody types it: random letters, no question at the door
        val sealed = quiet || Nearby.askFirst != null
        // easy to say and type for someone without the app (STAR, 2026-12-30): "TECNO Spark" -> owo-droptecnospark
        // anyone nearby who reads the network's name can work it out, so everyone who joins is let in by hand (Server.atDoor)
        // shortcut: that question doesn't stop someone recording the radio itself, go back to random letters if drops must stay private from experts
        val pass = if (sealed) (1..10).map { "abcdefghjkmnpqrstuvwxyz23456789".random() }.joinToString("") else "owo-drop" + name.lowercase(java.util.Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }
        fun create(band: Int, triesLeft: Int) {
            val cfg = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).setGroupOperatingBand(band).build()
            m.createGroup(ch, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { h.postDelayed({ info(ssid, pass, !sealed, 8, done) }, 700) }
                override fun onFailure(reason: Int) {
                    if (stopped) return
                    when {
                        band != WifiP2pConfig.GROUP_OWNER_BAND_AUTO -> create(WifiP2pConfig.GROUP_OWNER_BAND_AUTO, 2)
                        triesLeft > 0 -> { m.removeGroup(ch, null); h.postDelayed({ create(band, triesLeft - 1) }, 1500) }
                        else -> done(null, if (reason == WifiP2pManager.BUSY) "Wi-Fi is busy. Is the phone's hotspot on? Turn it off and try again."
                            else "Couldn't open the drop network (code $reason). Is Wi-Fi switched on?")
                    }
                }
            })
        }
        m.removeGroup(ch, null)
        val asked = !quiet && Nearby.ask(c, ssid, pass)
        h.postDelayed({ Nearby.letGo(); if (!stopped) create(if (oldPhones(c)) WifiP2pConfig.GROUP_OWNER_BAND_2GHZ else WifiP2pConfig.GROUP_OWNER_BAND_5GHZ, 1) }, if (asked) Nearby.HEAD_START else 600)
    }

    private fun info(ssid: String, pass: String, guarded: Boolean, tries: Int, done: (Hub.Net?, String?) -> Unit) {
        if (stopped) return
        m.requestGroupInfo(ch) { g ->
            val ip = NetUtil.ipv4().firstOrNull { it.second.startsWith("p2p") }?.first
            if (g != null && ip != null) done(Hub.Net(g.networkName ?: ssid, g.passphrase ?: pass, g.frequency, ip, NetUtil.PORT, guarded), null)
            else if (tries > 0) h.postDelayed({ info(ssid, pass, guarded, tries - 1, done) }, 600)
            else done(null, "The drop network didn't come up. Try again.")
        }
    }

    fun stop() { stopped = true; try { m.removeGroup(ch, null) } catch (_: Exception) {}; try { ch.close() } catch (_: Exception) {} }
}

/** Joins someone else's drop network. First as a Wi-Fi Direct client (keeps your normal Wi-Fi on);
 *  if that fails, as a normal Wi-Fi network (Android asks you once to allow it). */
@SuppressLint("MissingPermission")
class Join(private val c: Context) {
    private val t00 = System.currentTimeMillis()
    private fun log(m: String) { if (BuildConfig.DEBUG) try { java.io.File(c.filesDir, "join.log").appendText("${(System.currentTimeMillis() - t00) / 100 / 10.0}s $m\n") } catch (_: Exception) {} }
    private val m = c.getSystemService(WifiP2pManager::class.java)
    private val ch = m.initialize(c, Looper.getMainLooper(), null)
    private val cm = c.getSystemService(ConnectivityManager::class.java)
    private val h = Handler(Looper.getMainLooper())
    private var cb: ConnectivityManager.NetworkCallback? = null
    @Volatile private var over = false
    @Volatile var network: Network? = null      // null = reached over Wi-Fi Direct (plain sockets work)

    fun go(ssid: String, pass: String, done: (Boolean, String?) -> Unit) {
        var finished = false
        fun end(ok: Boolean, why: String?) { if (!finished) { finished = true; done(ok, why) } }
        val cfg = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).build()
        m.cancelConnect(ch, null); m.removeGroup(ch, null)
        h.postDelayed({
            var tried = System.currentTimeMillis(); var tries = 1
            m.connect(ch, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { log("p2p connect accepted") }
                override fun onFailure(reason: Int) { log("p2p connect failed $reason"); if (!over) plain(ssid, pass, ::end) }
            })
            val start = System.currentTimeMillis()
            fun poll() {
                if (over || finished) return
                Thread {
                    val ok = reachable(null); log("p2p reach $ok")
                    h.post {
                        when {
                            ok -> end(true, null)
                            System.currentTimeMillis() - start > 20000 -> {   // leave the half-joined Wi-Fi Direct group first: two links on 192.168.49.x
                                m.cancelConnect(ch, null); m.removeGroup(ch, null)   //  (Android 16 keeps a dead p2p0) and nothing gets through
                                h.postDelayed({ plain(ssid, pass, ::end) }, 1500) }
                            else -> {   // Android looks for the drop once and gives up after 4 s if it missed it (a Galaxy A56 did): knock again
                                if (tries < 5 && System.currentTimeMillis() - tried > 3000) m.requestNetworkInfo(ch) { ni ->
                                    if (!over && !finished && !ni.isConnectedOrConnecting) {
                                        tries++; tried = System.currentTimeMillis(); log("p2p connect again, try $tries")
                                        m.connect(ch, cfg, object : WifiP2pManager.ActionListener {
                                            override fun onSuccess() {}
                                            override fun onFailure(reason: Int) { log("p2p connect again failed $reason") } }) } }
                                h.postDelayed({ poll() }, 900) }
                        }
                    }
                }.start()
            }
            h.postDelayed({ poll() }, 1500)
        }, 500)
    }

    private var plainTried = false
    /** A quick look first: if a fresh scan can't see the drop, say so now instead of making Android search for a
     *  minute (and then show its own "the application cancelled" box). If the scan can't be trusted, Android searches. */
    @Suppress("DEPRECATION")
    private fun plain(ssid: String, pass: String, end: (Boolean, String?) -> Unit) {
        if (plainTried || over) return
        plainTried = true
        val wm = c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
        val asked = System.currentTimeMillis()
        try { wm.startScan() } catch (_: Exception) {}
        h.postDelayed({
            if (over) return@postDelayed
            val res = try { wm.scanResults } catch (_: Exception) { null }.orEmpty()
            val now = android.os.SystemClock.elapsedRealtime()
            val fresh = res.filter { now - it.timestamp / 1000 < 30000 }   // seen in the last 30 s
            val seen = res.any { it.SSID == ssid || it.wifiSsid?.toString()?.trim('"') == ssid }
            log("scan ${res.size} results, ${fresh.size} fresh, drop seen $seen (${System.currentTimeMillis() - asked} ms)")
            if (!seen && fresh.size >= 2) end(false, "Can't find that drop. Is it still open on the other phone? Move closer and scan again.")
            else plainJoin(ssid, pass, end)
        }, 4000)
    }

    private fun plainJoin(ssid: String, pass: String, end: (Boolean, String?) -> Unit) {
        log("plain start")
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(pass).build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val k = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { log("plain available ${cm.getLinkProperties(n)?.linkAddresses}"); Thread { val t0 = System.currentTimeMillis(); var ok = reachable(n); while (!ok && !over && System.currentTimeMillis() - t0 < 15000) { Thread.sleep(1000); ok = reachable(n) }; h.post { if (ok) { network = n; end(true, null) } else end(false, "Joined, but the drop didn't answer.") } }.start() }
            override fun onUnavailable() { log("plain unavailable"); h.post { end(false, "Couldn't join the drop. Move closer and scan again.") } }
        }
        cb = k
        cm.requestNetwork(req, k)   // no timeout of ours: cutting Android off makes it show "the application cancelled"
    }

    private fun reachable(n: Network?) = try {
        NetUtil.open(n, "http://${NetUtil.GO_IP}:${NetUtil.PORT}/api/info", 1500).run { val ok = responseCode == 200; disconnect(); ok }
    } catch (e: Exception) { log("reach ${if (n == null) "p2p" else "net"} failed: ${e.javaClass.simpleName} ${e.message?.take(90)}"); false }

    fun leave() {
        over = true
        cb?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }; cb = null
        try { m.cancelConnect(ch, null); m.removeGroup(ch, null) } catch (_: Exception) {}
        h.postDelayed({ try { ch.close() } catch (_: Exception) {} }, 800)
    }
}

/** A drop network left open when the app was killed (force-stop, update, reinstall): Android keeps the group up
 *  with nobody serving it. Closed on the next start, only if it's ours ("-OWO " in the name) and no drop is running. */
@SuppressLint("MissingPermission")
object Leftover {
    private fun idle() = DropService.running == null && Hub.mode == ""
    fun close(c: Context) {
        if (!idle()) return
        try {
            val m = c.getSystemService(WifiP2pManager::class.java) ?: return
            val ch = m.initialize(c, Looper.getMainLooper(), null) ?: return
            m.requestGroupInfo(ch) { g ->
                if (g != null && g.isGroupOwner && g.networkName?.contains("-OWO ") == true && idle())
                    m.removeGroup(ch, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { if (BuildConfig.DEBUG) android.util.Log.i("OwoDrop", "closed leftover ${g.networkName}"); ch.close() }
                        override fun onFailure(r: Int) { ch.close() } })
                else ch.close()
            }
        } catch (_: Exception) {}
    }
}

/** wakes the app right after an update or reinstall, so a leftover drop network closes without opening the app */
class ReplacedReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: android.content.Intent) {
        val p = goAsync(); Leftover.close(c.applicationContext); Handler(Looper.getMainLooper()).postDelayed({ p.finish() }, 3000)
    }
}
