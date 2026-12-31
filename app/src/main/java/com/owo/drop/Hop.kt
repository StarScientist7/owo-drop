package com.owo.drop

// The fast lane: for one big drop a computer hops onto this phone's own 5 GHz network. Through a router every file crosses the air twice.
// The question, the yes and the way back all go over the Wi-Fi both are on; if anything here fails, the files simply go that way too.
import android.content.Context
import android.net.wifi.WifiManager
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object Hop {
    const val MIN = 20L shl 20                 // smaller drops land sooner than two changes of Wi-Fi take
    private var host: Host? = null; private var door: Server? = null
    @Volatile var net: Hub.Net? = null; private set

    fun can(c: Context) = Hub.mode == "" && net == null && able(c)
    fun able(c: Context) = !Host.oldPhones(c) && try { c.getSystemService(WifiManager::class.java).is5GHzBandSupported } catch (_: Exception) { false }

    /** opens it and waits (not on the main thread). null = no 5 GHz network to be had, so no detour */
    fun open(c: Context, landed: (Hub.Xfer) -> Unit): JSONObject? {
        close()
        val app = c.applicationContext; val h = Host(app, quiet = true); synchronized(this) { host = h }
        val gate = CountDownLatch(1); var got: Hub.Net? = null
        try { android.os.Handler(app.mainLooper).post { try { Nearby.letGo(); h.start { n, _ -> got = n; gate.countDown() } } catch (_: Exception) { gate.countDown() } }; gate.await(12, TimeUnit.SECONDS) } catch (_: Exception) {}
        val n = got
        if (n == null || n.freq < 4900 || synchronized(this) { host !== h }) { close(h); return null }
        return try { val s = Server(app, { Hub.changed() }, landed, inbox = true); s.start(n.ip, Lan.PORT); synchronized(this) { door = s; net = n }
            JSONObject().put("ssid", n.ssid).put("pass", n.pass) } catch (_: Exception) { close(h); null }
    }
    /** this phone said yes to a computer that would come: open the network, and close it when the drop is over */
    fun welcome(c: Context, o: Hub.Offer) {
        if (!o.hop) return
        o.roadIn = System.currentTimeMillis() + 15_000                 // the computer waits this long for it, then takes the router
        kotlin.concurrent.thread(name = "hop") {
            val key = open(c) { x -> Lan.landed(c.applicationContext, x) }
            if (key == null) { o.roadIn = 0; return@thread }
            o.road = key; val t0 = System.currentTimeMillis()
            // open while files come, or may still come: 3 s after the last one landed (more can join), 30 s when they went quiet halfway
            while (!o.over && o.state == "yes") { val quiet = System.currentTimeMillis() - maxOf(t0, o.at)
                if (quiet > (if (o.ended >= o.files.size) 3_000 else 30_000) && Hub.xfers.none { it.incoming && it.state == "go" && it.peer == o.from }) break
                Thread.sleep(500) }
            Thread.sleep(1500); close()                                // the last "got it" travels first
        }
    }
    /** the computer is here once it says hello from the new network */
    fun arrival(id: String, stop: () -> Boolean): String? {
        val t = System.currentTimeMillis()
        while (!stop() && System.currentTimeMillis() - t < 50_000) { Lan.pcs.values.firstOrNull { it.id == id && it.ip.startsWith("192.168.49.") }?.let { return "http://${it.ip}:${it.port}" }; Thread.sleep(300) }
        return null
    }
    fun close(only: Host? = null) { val (h, s) = synchronized(this) { if (only != null && host !== only) return only.stop(); val r = host to door; host = null; door = null; net = null; r }
        s?.stop(); h?.stop() }
}
