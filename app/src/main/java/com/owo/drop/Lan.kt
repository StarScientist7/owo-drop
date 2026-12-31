package com.owo.drop

// DROP for PC: while OWO DROP is open on a Wi-Fi, it says hello on that Wi-Fi every few seconds and listens for computers
// running DROP for PC. Computers show up on Home ("Send to a computer"), and they can send to this phone (it always asks first).
// Only an inbox is served here: nothing on this phone can be read from the Wi-Fi.
import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

object Lan {
    const val UDP = 48080           // hellos
    const val PORT = 48081          // inboxes (this phone's, and every computer's)
    class Peer(val name: String, val ip: String, val port: Int, val kind: String, val id: String = "") { @Volatile var seen = System.currentTimeMillis() }
    /** computers seen on this Wi-Fi in the last few seconds: ip -> peer */
    val pcs = ConcurrentHashMap<String, Peer>()
    fun nearby() = pcs.values.filter { System.currentTimeMillis() - it.seen < 12_000 }.sortedBy { if (it.ip.startsWith("192.168.49.")) 1 else 0 }.distinctBy { it.id.ifEmpty { it.ip } }.sortedBy { it.name.lowercase() }      // a computer on the fast lane is heard twice

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var sock: DatagramSocket? = null
    private var inbox: Server? = null
    private var lock: WifiManager.MulticastLock? = null
    @Volatile private var myIp = ""
    /** phones heard on this Wi-Fi in the last 90 s. Wi-Fi never resends a broadcast, and a phone searching on another channel misses it:
     *  what is sent straight to an address gets resent until it arrives */
    private val told = ConcurrentHashMap<String, Long>()
    @Volatile var shown = false        // the screen is in front

    @Synchronized fun start(c: Context) {
        shown = true
        val ip = NetUtil.lanIp()
        if (sock != null) { if (ip == null || ip == myIp) return; stopNow() }      // moved to another Wi-Fi: start fresh there
        if (ip == null) return
        myIp = ip
        val app = c.applicationContext
        try {
            lock = app.getSystemService(WifiManager::class.java).createMulticastLock("owodrop-lan").apply { setReferenceCounted(false); acquire() }
            val s = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(UDP)) }
            sock = s
            inbox = Server(app, { Hub.changed() }, { x -> landed(app, x) }, inbox = true).apply { start(ip, PORT) }
            thread(name = "lan-listen") { val buf = ByteArray(2048)
                while (!s.isClosed) { val p = DatagramPacket(buf, buf.size); try { s.receive(p) } catch (_: Exception) { break }; heard(app, s, p) } }
            thread(name = "lan-hello") { while (!s.isClosed) { hello(app, s, null); expire(); try { Thread.sleep(3000) } catch (_: Exception) { break } } }
        } catch (_: Exception) { stopNow() }
    }

    /** the screen went away: keep going while something is moving, then go quiet */
    fun stopWhenIdle(grace: Int = 60) {
        shown = false
        thread { var t = 0     // a minute's grace: picking files or answering a message leaves the screen for a moment
            while (!shown && (t < grace || busy() || Hub.xfers.any { it.state == "go" })) { Thread.sleep(3000); t += 3 }
            if (!shown) stopNow() }
    }

    @Synchronized private fun stopNow() {
        try { sock?.close() } catch (_: Exception) {}; sock = null
        inbox?.stop(); inbox = null
        try { lock?.release() } catch (_: Exception) {}; lock = null
        pcs.clear(); told.clear(); Hub.changed()
    }

    private fun me(c: Context) = JSONObject().put("owo", "drop").put("v", 1).put("kind", "phone").put("id", Trust.myId(c)).put("name", NetUtil.deviceName(c)).put("port", PORT).put("caps", org.json.JSONArray().put("text").put("more").apply { if (Hop.able(c)) put("hop") }).put("near", JSONObject(Nearby.record(c) as Map<*, *>)).toString().toByteArray()

    /** say hello right now: a drop for a phone on this Wi-Fi, or an answer to one, shouldn't wait for the next hello */
    fun shout(c: Context) { val s = sock ?: return; val app = c.applicationContext; thread { repeat(3) { try { hello(app, s, null); Thread.sleep(250) } catch (_: Exception) {} } } }

    private fun hello(c: Context, s: DatagramSocket, to: InetAddress?) {
        val b = me(c)
        val targets = if (to != null) listOf(to) else listOfNotNull(InetAddress.getByName("255.255.255.255"),
            myIp.substringBeforeLast('.').let { runCatching { InetAddress.getByName("$it.255") }.getOrNull() })
        val now = System.currentTimeMillis(); told.values.removeIf { now - it > 90_000 }
        val direct = if (to != null) emptyList() else told.keys.take(20).mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
        (targets + direct).forEach { a -> try { s.send(DatagramPacket(b, b.size, a, UDP)) } catch (_: Exception) {} }
    }

    private fun heard(c: Context, s: DatagramSocket, p: DatagramPacket) {
        val ip = p.address?.hostAddress ?: return
        if (ip == myIp) return
        val j = try { JSONObject(String(p.data, 0, p.length)) } catch (_: Exception) { return }
        val kind = j.optString("kind")
        if (j.optString("owo") != "drop" || (kind != "pc" && kind != "phone")) return          // phones too (STAR, 2026-12-23)
        val name = j.optString("name").take(40).ifBlank { if (kind == "phone") "A phone" else "A computer" }
        val id = j.optString("id").take(64)
        if (kind == "phone") j.optJSONObject("near")?.let { r -> try { Nearby.heard(c, r.keys().asSequence().associateWith { k -> r.optString(k).take(600) }, lan = true) } catch (_: Exception) {} }
        if (id.isNotEmpty() && id == Trust.myId(c)) return       // this phone hearing itself through its other address (hotspot + Wi-Fi)
        if (kind == "phone") told[ip] = System.currentTimeMillis()
        val old = pcs[ip]
        if (old == null || old.name != name || old.id != id) { pcs[ip] = Peer(name, ip, j.optInt("port", PORT), kind, id); hello(c, s, p.address); Hub.changed() } else old.seen = System.currentTimeMillis()
    }

    private fun expire() { val n = pcs.size; pcs.values.removeIf { System.currentTimeMillis() - it.seen > 12_000 }; if (pcs.size != n) Hub.changed() }

    /** a file from a computer landed in this phone's inbox */
    internal fun landed(c: Context, x: Hub.Xfer) {
        Stats.moved(c, x.done)
        Stats.addLanded(c, x.name, x.peer, x.done, 0)
    }

    /** a drop from this Wi-Fi was accepted: say "landed" only when every promised file is in, and stop waiting when the sender goes quiet */
    fun watch(c: Context, o: Hub.Offer) { o.watched = true; watching.incrementAndGet(); WifiDrop.start(c)
        thread(name = "lan-watch") { try { var quiet = 0; var last = -1
            while (!o.over && o.ended < o.files.size) { Thread.sleep(500)
                if (o.ended != last || Hub.xfers.any { it.incoming && it.state == "go" }) { quiet = 0; last = o.ended } else if (++quiet > 24) break }      // 12 s of nothing
            if (synchronized(o) { val was = o.over; o.over = true; !was }) {
                Hub.status = if (o.ended >= o.files.size && Hub.xfers.none { it.incoming && it.state == "fail" }) "landed" else "partial"; Hub.changed() } } finally { watching.decrementAndGet() } }
    }
    private val watching = java.util.concurrent.atomic.AtomicInteger()
    /** something of ours is moving on this Wi-Fi, or waiting for a yes */
    fun busy() = job != null || watching.get() > 0

    /** this phone sends a note to a computer */
    fun sendNote(c: Context, to: Peer, note: String) {
        cancel(); val me = Job(); job = me; WifiDrop.start(c)
        Hub.peerName = to.name; Hub.status = ""; Hub.changed()
        thread {
            val msg = try { Catcher.sendNote(c, null, note, to.name, base = "http://${to.ip}:${to.port}") { me.stop } } catch (_: Exception) { "That didn't go through. Is DROP still open on ${to.name}?" }
            if (me.stop) return@thread
            Hub.status = "sent:$msg"; job = null; Hub.changed()
        }
    }

    private class Job { @Volatile var stop = false; @Volatile var out: Catcher.Out? = null; val items get() = out?.items ?: emptyList() }
    /** files are on their way to someone and more can join them */
    fun growing() = job?.out?.open == true
    val out get() = job?.out
    @Volatile private var job: Job? = null
    /** Stop was tapped: really stop sending */
    fun cancel() { Hub.halt(); job?.stop = true; job = null }
    /** Stop on the notification: the screen may be far away, so leave it an ending to show */
    fun stopByHand() { val j = job; if (!busy()) return; cancel()
        if (j != null) Hub.left = Hub.missed(j.items)
        // caught some before the Stop: keep the ending that says where they are
        Hub.status = if (j == null && Hub.xfers.any { it.incoming && it.state == "ok" }) "partial" else "sent:Stopped."; Hub.changed() }

    /** this phone sends files to a computer (it asks its person first) */
    fun send(c: Context, to: Peer, uris: List<Uri>) {
        cancel(); val me = Job(); job = me; WifiDrop.start(c)
        Hub.peerName = to.name; Hub.status = ""; Hub.left = emptyList(); Hub.changed()
        thread {
            val out = Catcher.Out(Server(c, {}, {}).describe(uris)); me.out = out
            val msg = try { Catcher.send(c, null, out, to.name, base = "http://${to.ip}:${to.port}", trustPc = if (to.kind == "pc") to.id else "", hop = to.kind == "pc" && to.id.isNotEmpty()) { me.stop } } catch (_: Exception) { "That didn't go through. Is DROP still open on ${to.name}?" }
            if (me.stop) return@thread                 // stopped by hand: the screen has already moved on
            Stats.moved(c, Hub.xfers.filter { !it.incoming && it.state == "ok" }.sumOf { it.done })
            Hub.left = Hub.missed(out.items); Hub.status = "sent:$msg"; job = null; Hub.changed()
        }
    }
}
