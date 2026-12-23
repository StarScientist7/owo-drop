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
    fun nearby() = pcs.values.filter { System.currentTimeMillis() - it.seen < 12_000 }.sortedBy { it.name.lowercase() }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var sock: DatagramSocket? = null
    private var inbox: Server? = null
    private var lock: WifiManager.MulticastLock? = null
    @Volatile private var myIp = ""
    @Volatile var shown = false        // the screen is in front

    @Synchronized fun start(c: Context) {
        shown = true
        if (sock != null) return
        val ip = NetUtil.lanIp() ?: return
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
    fun stopWhenIdle() {
        shown = false
        thread { var t = 0     // a minute's grace: picking files or answering a message leaves the screen for a moment
            while (!shown && (t < 60 || Hub.xfers.any { it.state == "go" })) { Thread.sleep(3000); t += 3 }
            if (!shown) stopNow() }
    }

    @Synchronized private fun stopNow() {
        try { sock?.close() } catch (_: Exception) {}; sock = null
        inbox?.stop(); inbox = null
        try { lock?.release() } catch (_: Exception) {}; lock = null
        pcs.clear(); Hub.changed()
    }

    private fun me(c: Context) = JSONObject().put("owo", "drop").put("v", 1).put("kind", "phone").put("id", Trust.myId(c)).put("name", NetUtil.deviceName(c)).put("port", PORT).put("caps", org.json.JSONArray().put("text")).toString().toByteArray()

    private fun hello(c: Context, s: DatagramSocket, to: InetAddress?) {
        val b = me(c)
        val targets = if (to != null) listOf(to) else listOfNotNull(InetAddress.getByName("255.255.255.255"),
            myIp.substringBeforeLast('.').let { runCatching { InetAddress.getByName("$it.255") }.getOrNull() })
        targets.forEach { a -> try { s.send(DatagramPacket(b, b.size, a, UDP)) } catch (_: Exception) {} }
    }

    private fun heard(c: Context, s: DatagramSocket, p: DatagramPacket) {
        val ip = p.address?.hostAddress ?: return
        if (ip == myIp) return
        val j = try { JSONObject(String(p.data, 0, p.length)) } catch (_: Exception) { return }
        val kind = j.optString("kind")
        if (j.optString("owo") != "drop" || (kind != "pc" && kind != "phone")) return          // phones too (STAR, 2026-12-23)
        val name = j.optString("name").take(40).ifBlank { if (kind == "phone") "A phone" else "A computer" }
        val id = j.optString("id").take(64)
        val old = pcs[ip]
        if (old == null || old.name != name || old.id != id) { pcs[ip] = Peer(name, ip, j.optInt("port", PORT), kind, id); hello(c, s, p.address); Hub.changed() } else old.seen = System.currentTimeMillis()
    }

    private fun expire() { val n = pcs.size; pcs.values.removeIf { System.currentTimeMillis() - it.seen > 12_000 }; if (pcs.size != n) Hub.changed() }

    /** a file from a computer landed in this phone's inbox */
    private fun landed(c: Context, x: Hub.Xfer) {
        Stats.moved(c, x.done)
        Stats.addLanded(c, x.name, x.peer, x.done, 0)
        if (Hub.xfers.none { it.incoming && it.state == "go" }) { Hub.status = if (Hub.xfers.any { it.incoming && it.state == "fail" }) "partial" else "landed"; Hub.changed() }
    }

    /** this phone sends a note to a computer */
    fun sendNote(c: Context, to: Peer, note: String) {
        Hub.peerName = to.name; Hub.status = ""; Hub.changed()
        thread {
            val msg = try { Catcher.sendNote(c, null, note, to.name, base = "http://${to.ip}:${to.port}") { false } } catch (_: Exception) { "That didn't go through. Is DROP still open on ${to.name}?" }
            Hub.status = "sent:$msg"; Hub.changed()
        }
    }

    /** this phone sends files to a computer (it asks its person first) */
    fun send(c: Context, to: Peer, uris: List<Uri>) {
        Hub.peerName = to.name; Hub.status = ""; Hub.changed()
        thread {
            val items = Server(c, {}, {}).describe(uris)
            val msg = try { Catcher.send(c, null, items, to.name, base = "http://${to.ip}:${to.port}", trustPc = if (to.kind == "pc") to.id else "") { false } } catch (_: Exception) { "That didn't go through. Is DROP still open on ${to.name}?" }
            Stats.moved(c, Hub.xfers.filter { !it.incoming && it.state == "ok" }.sumOf { it.done })
            Hub.status = "sent:$msg"; Hub.changed()
        }
    }
}
