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
    fun deviceName(c: Context): String =
        (Settings.Global.getString(c.contentResolver, "device_name") ?: Build.MODEL ?: "Phone").trim().ifBlank { "Phone" }
    fun open(net: Network?, url: String, timeoutMs: Int = 8000): HttpURLConnection =
        ((net?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection).apply {
            connectTimeout = timeoutMs; readTimeout = 20000; useCaches = false
        }
}

/** Opens this phone's own network. 5 GHz when the phone allows it, else whatever band works. */
@SuppressLint("MissingPermission")
class Host(private val c: Context) {
    private val m = c.getSystemService(WifiP2pManager::class.java)
    private val ch = m.initialize(c, Looper.getMainLooper(), null)
    private val h = Handler(Looper.getMainLooper())
    @Volatile private var stopped = false

    fun start(done: (Hub.Net?, String?) -> Unit) {
        val name = NetUtil.deviceName(c).replace(Regex("[^A-Za-z0-9 '._-]"), "").take(14).trim().ifBlank { "Phone" }
        val ab = "abcdefghjkmnpqrstuvwxyz"
        val ssid = "DIRECT-" + ab.random() + ab.random() + "-OWO $name"
        val pass = (1..10).map { "abcdefghjkmnpqrstuvwxyz23456789".random() }.joinToString("")
        fun create(band: Int, triesLeft: Int) {
            val cfg = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).setGroupOperatingBand(band).build()
            m.createGroup(ch, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { h.postDelayed({ info(ssid, pass, 8, done) }, 700) }
                override fun onFailure(reason: Int) {
                    if (stopped) return
                    when {
                        band == WifiP2pConfig.GROUP_OWNER_BAND_5GHZ -> create(WifiP2pConfig.GROUP_OWNER_BAND_AUTO, 2)
                        triesLeft > 0 -> { m.removeGroup(ch, null); h.postDelayed({ create(band, triesLeft - 1) }, 1500) }
                        else -> done(null, if (reason == WifiP2pManager.BUSY) "Wi-Fi is busy. Is the phone's hotspot on? Turn it off and try again."
                            else "Couldn't open the drop network (code $reason). Is Wi-Fi switched on?")
                    }
                }
            })
        }
        m.removeGroup(ch, null)
        h.postDelayed({ if (!stopped) create(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ, 1) }, 600)
    }

    private fun info(ssid: String, pass: String, tries: Int, done: (Hub.Net?, String?) -> Unit) {
        if (stopped) return
        m.requestGroupInfo(ch) { g ->
            val ip = NetUtil.ipv4().firstOrNull { it.second.startsWith("p2p") }?.first
            if (g != null && ip != null) done(Hub.Net(g.networkName ?: ssid, g.passphrase ?: pass, g.frequency, ip, NetUtil.PORT), null)
            else if (tries > 0) h.postDelayed({ info(ssid, pass, tries - 1, done) }, 600)
            else done(null, "The drop network didn't come up. Try again.")
        }
    }

    fun stop() { stopped = true; try { m.removeGroup(ch, null) } catch (_: Exception) {}; try { ch.close() } catch (_: Exception) {} }
}

/** Joins someone else's drop network. First as a Wi-Fi Direct client (keeps your normal Wi-Fi on);
 *  if that fails, as a normal Wi-Fi network (Android asks you once to allow it). */
@SuppressLint("MissingPermission")
class Join(private val c: Context) {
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
            m.connect(ch, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {}
                override fun onFailure(reason: Int) { if (!over) plain(ssid, pass, ::end) }
            })
            val start = System.currentTimeMillis()
            fun poll() {
                if (over || finished) return
                Thread {
                    val ok = reachable(null)
                    h.post {
                        when {
                            ok -> end(true, null)
                            System.currentTimeMillis() - start > 16000 -> { m.cancelConnect(ch, null); plain(ssid, pass, ::end) }
                            else -> h.postDelayed({ poll() }, 900)
                        }
                    }
                }.start()
            }
            h.postDelayed({ poll() }, 1500)
        }, 500)
    }

    private var plainTried = false
    private fun plain(ssid: String, pass: String, end: (Boolean, String?) -> Unit) {
        if (plainTried || over) return
        plainTried = true
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(pass).build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val k = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { Thread { val t0 = System.currentTimeMillis(); var ok = reachable(n); while (!ok && !over && System.currentTimeMillis() - t0 < 15000) { Thread.sleep(1000); ok = reachable(n) }; h.post { if (ok) { network = n; end(true, null) } else end(false, "Joined, but the drop didn't answer.") } }.start() }
            override fun onUnavailable() { h.post { end(false, "Couldn't join the drop. Move closer and scan again.") } }
        }
        cb = k
        cm.requestNetwork(req, k, 45000)
    }

    private fun reachable(n: Network?) = try {
        NetUtil.open(n, "http://${NetUtil.GO_IP}:${NetUtil.PORT}/api/info", 1500).run { val ok = responseCode == 200; disconnect(); ok }
    } catch (_: Exception) { false }

    fun leave() {
        over = true
        cb?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }; cb = null
        try { m.cancelConnect(ch, null); m.removeGroup(ch, null) } catch (_: Exception) {}
        h.postDelayed({ try { ch.close() } catch (_: Exception) {} }, 800)
    }
}
