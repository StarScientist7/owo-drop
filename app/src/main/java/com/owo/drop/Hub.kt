package com.owo.drop

// Shared state between the screen, the service and the little web server. Listeners run on the main thread.
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

object Hub {
    data class Item(val uri: Uri, val name: String, val size: Long, val mime: String)
    /** one file moving in or out */
    class Xfer(val name: String, val size: Long, val peer: String, val incoming: Boolean) {
        val id = ids.incrementAndGet()
        @Volatile var done = 0L
        @Volatile var state = "go"          // go, ok, fail
        @Volatile var full = false          // failed because the catching phone has no space left
        @Volatile var uri: Uri? = null       // where it landed (incoming)
        @Volatile var mime = ""
    }
    /** someone (a browser or another OWO DROP) asks to send files to this phone */
    class Offer(val id: String, val from: String, val files: List<Pair<String, Long>>, val text: String = "") {
        @Volatile var state = "wait"         // wait, yes, no
        @Volatile var lan = false             // from a computer on this Wi-Fi (DROP for PC)
        @Volatile var seen = System.currentTimeMillis()   // the sender's last "did they say yes?" check (every sender asks each second)
        @Volatile var ended = 0               // files of it that landed or failed
        @Volatile var full = false            // this phone ran out of space for it: the sender is told
        @Volatile var watched = false         // it fills the Catch screen, so that screen's Stop is its Stop
        @Volatile var over = false            // nothing more of it is coming
        val total get() = files.sumOf { it.second.coerceAtLeast(0) }
    }
    /** the network this phone opened */
    data class Net(val ssid: String, val pass: String, val freq: Int, val ip: String, val port: Int) {
        val wifiQr get() = "WIFI:T:WPA;S:${esc(ssid)};P:${esc(pass)};;"
        val url get() = "http://$ip:$port"
    }

    /** one picture or clip in a Party Drop album */
    class Pic(val id: Int, val name: String, val size: Long, val mime: String, val from: String, val uri: Uri?)
    val album = CopyOnWriteArrayList<Pic>()
    private val picIds = AtomicInteger()
    fun addPic(name: String, size: Long, mime: String, from: String, uri: Uri?) { album += Pic(picIds.incrementAndGet(), name, size, mime, from, uri); changed() }
    @Volatile var partyName = ""
    /** who is at the party: address -> (name, last seen) */
    val peers = ConcurrentHashMap<String, Pair<String, Long>>()
    fun friendsIn() = peers.values.count { System.currentTimeMillis() - it.second < 20_000 }

    private val ids = AtomicInteger()
    /** files with a name of their own (shared apps: "WhatsApp.apk", "WhatsApp+config.arm64_v8a.apk"): uri -> (name, mime) */
    val named = java.util.concurrent.ConcurrentHashMap<Uri, Pair<String, String>>()
    /** files picked as part of a folder: uri -> "Folder/sub/file.ext" (FOLDERS, DROP feature #5) */
    val paths = java.util.concurrent.ConcurrentHashMap<Uri, String>()
    /** a folder's files, already looked up while it was counted: asking Android again for thousands of them froze the screen */
    val known = java.util.concurrent.ConcurrentHashMap<Uri, Item>()
    @Volatile var mode = ""                  // "" idle, "drop" (sharing files), "catch" (letting others send to me), "join" (catching from someone)
    @Volatile var items: List<Item> = emptyList()
    @Volatile var net: Net? = null
    /** Same Wi-Fi mode: the drop is served on this phone's normal Wi-Fi (no network of its own); the laptop opens the link with this key */
    @Volatile var lanKey: String? = null
    @Volatile var status = ""                // one plain line about what is happening
    @Volatile var error = ""                 // plain words when something failed
    @Volatile var peerName = ""              // whose drop we are catching
    val xfers = CopyOnWriteArrayList<Xfer>()
    val offers = ConcurrentHashMap<String, Offer>()

    /** what didn't make it, ready for another try (nothing has to be picked twice) */
    @Volatile var left: List<Uri> = emptyList()
    fun missed(items: List<Item>): List<Uri> { val out = xfers.filter { !it.incoming }
        return if (out.size == items.size) items.filterIndexed { i, _ -> out[i].state != "ok" }.map { it.uri } else items.map { it.uri } }

    private val main = Handler(Looper.getMainLooper())
    /** when a file we were sending last ended, landed or broken off. The other phone gets a few seconds to fetch the next (or the rest) before we call it over */
    @Volatile var brokeAt = 0L
    fun broke() { brokeAt = System.currentTimeMillis(); main.postDelayed({ changed() }, GRACE + 200) }
    const val GRACE = 5_000L
    private val ls = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var queued = false
    fun listen(f: () -> Unit) { ls += f }
    fun unlisten(f: () -> Unit) { ls -= f }
    /** something changed: tell the screen, at most ~7 times a second */
    fun changed() {
        if (queued) return
        queued = true
        main.postDelayed({ queued = false; ls.forEach { it() } }, 140)
    }
    /** Stop on the catching side: the drop flowing in is cut off (call it while the offers are still listed) */
    fun halt() { offers.values.forEach { if (it.watched && !it.over) { it.over = true; it.state = "stopped" } } }
    fun reset() { halt(); mode = ""; items = emptyList(); net = null; status = ""; error = ""; peerName = ""; xfers.clear(); offers.clear(); album.clear(); peers.clear(); partyName = ""; left = emptyList(); Thumbs.clear(); changed() }

    fun esc(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")
    /** WIFI:T:WPA;S:name;P:pass;; -> (name, pass), or null when it's not a Wi-Fi code */
    fun parseWifi(qr: String): Pair<String, String>? {
        if (!qr.startsWith("WIFI:", ignoreCase = true)) return null
        val f = HashMap<String, String>(); var key = StringBuilder(); var v = StringBuilder(); var inVal = false; var i = 5
        while (i < qr.length) {
            val ch = qr[i]
            when {
                ch == '\\' && i + 1 < qr.length -> { (if (inVal) v else key).append(qr[i + 1]); i++ }
                !inVal && ch == ':' -> inVal = true
                inVal && ch == ';' -> { f[key.toString().uppercase()] = v.toString(); key = StringBuilder(); v = StringBuilder(); inVal = false }
                else -> (if (inVal) v else key).append(ch)
            }
            i++
        }
        val s = f["S"] ?: return null
        return s to (f["P"] ?: "")
    }
}
