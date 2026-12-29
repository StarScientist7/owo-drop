package com.owo.drop

// The OWO DROP-to-OWO DROP side: read someone's drop, catch every file (resuming if the link blips),
// or offer them files when they opened "Let someone send to me".
import android.content.Context
import android.net.Network
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

object Catcher {
    private val base = "http://${NetUtil.GO_IP}:${NetUtil.PORT}"
    private fun ua(c: Context) = "OWO-DROP/${BuildConfig.VERSION_NAME} ${NetUtil.deviceName(c)}"

    fun info(c: Context, net: Network?): JSONObject {
        val h = NetUtil.open(net, "$base/api/info").apply { setRequestProperty("User-Agent", ua(c)) }
        return h.inputStream.use { JSONObject(it.readBytes().decodeToString()) }.also { h.disconnect() }
    }

    /** catches every file of the drop; returns how many landed */
    fun catchAll(c: Context, net: Network?, files: JSONArray, from: String, stop: () -> Boolean): Int {
        val xs = (0 until files.length()).map { i -> files.getJSONObject(i).let { Hub.Xfer(it.optString("name", "file"), it.optLong("size", -1), from, true).apply { mime = it.optString("mime") } } }
        Hub.xfers.addAll(xs); Hub.changed()
        var ok = 0
        xs.forEachIndexed { i, x -> if (!stop() && one(c, net, i, x, stop)) ok++ }
        return ok
    }

    private fun one(c: Context, net: Network?, i: Int, x: Hub.Xfer, stop: () -> Boolean) = download(c, net, "$base/f/$i", x, "OWO DROP", stop)

    /** the connection a file is coming in on. Stop hangs up before it leaves the network, or the sender waits on a dead line */
    @Volatile private var line: java.net.HttpURLConnection? = null
    fun hangUp() { val l = line ?: return; line = null; Thread { try { l.disconnect() } catch (_: Exception) {} }.start() }

    private fun download(c: Context, net: Network?, url: String, x: Hub.Xfer, folder: String, stop: () -> Boolean): Boolean {
        if (!Saver.fits(c, x.size)) { x.full = true; x.state = "fail"; Hub.changed(); return false }
        val (u, os, mime) = try { Saver.split(x.name, folder).let { (dir, base) -> Saver.open(c, base, x.mime, dir) } } catch (_: Exception) { x.state = "fail"; Hub.changed(); return false }
        x.mime = mime
        var tries = 0
        os.use { o ->
            while (!stop()) {
                if (net == null && !NetUtil.onDrop()) break           // the sender closed the drop: no point in trying again
                try {
                    val h = NetUtil.open(net, url).apply { setRequestProperty("User-Agent", ua(c)); if (x.done > 0) setRequestProperty("Range", "bytes=${x.done}-") }
                    line = h
                    val code = h.responseCode
                    if (x.done > 0 && code == 200) throw IllegalStateException("no resume")   // started over: can't append safely
                    if (code != 200 && code != 206) throw IllegalStateException("http $code")
                    h.inputStream.use { s ->
                        val buf = ByteArray(256 * 1024)
                        while (!stop()) { val r = s.read(buf); if (r < 0) break
                            try { o.write(buf, 0, r) } catch (e: Exception) { x.full = true; throw e }      // half a piece may be written: never carry on after it
                            x.done += r; Hub.changed() }
                    }
                    h.disconnect()
                    if (x.size < 0 || x.done >= x.size) break
                } catch (e: Exception) {
                    if (x.full || e.message == "no resume" || ++tries > 6) break
                    Thread.sleep(1200L * tries)                       // the link blipped: wait, then carry on where we stopped
                }
            }
        }
        val good = !stop() && (x.size < 0 || x.done == x.size)
        if (good) { Saver.finish(c, u); x.uri = u; x.mime = mime; x.state = "ok"; Shelf.add(c, x) } else { Saver.drop(c, u); x.state = "fail" }
        Hub.changed()
        return good
    }

    // ---------------------------------------------------------------- Party Drop (guest side)
    /** adds my pics to the party album; returns how many made it */
    fun partyAdd(c: Context, net: Network?, items: List<Hub.Item>, stop: () -> Boolean): Int {
        val body = JSONObject().put("from", NetUtil.deviceName(c)).put("files", JSONArray().apply { items.forEach { put(JSONObject().put("name", it.name).put("size", it.size)) } }).toString().toByteArray()
        val h = NetUtil.open(net, "$base/api/offer").apply { requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/json"); setRequestProperty("User-Agent", ua(c)); setFixedLengthStreamingMode(body.size) }
        h.outputStream.use { it.write(body) }
        val id = h.inputStream.use { JSONObject(it.readBytes().decodeToString()).getString("id") }; h.disconnect()
        val xs = items.map { Hub.Xfer(it.name, it.size, "the album", false) }; Hub.xfers.addAll(xs); Hub.changed()
        var ok = 0
        items.forEachIndexed { i, it ->
            if (stop()) return@forEachIndexed
            val x = xs[i]
            try {
                c.contentResolver.openFileDescriptor(it.uri, "r")!!.use { p ->
                    val len = if (it.size >= 0) it.size else p.statSize
                    val q = NetUtil.open(net, "$base/up/$id/$i").apply { requestMethod = "PUT"; doOutput = true; setFixedLengthStreamingMode(len); setRequestProperty("User-Agent", ua(c)) }
                    try { java.io.FileInputStream(p.fileDescriptor).use { s -> q.outputStream.use { o -> val buf = ByteArray(256 * 1024)
                        while (!stop()) { val r = s.read(buf); if (r < 0) break; o.write(buf, 0, r); x.done += r; Hub.changed() } } }
                    if (q.responseCode == 200) { x.state = "ok"; ok++; Shelf.sent(c, it, Hub.partyName.ifBlank { "the party" }) } else x.state = "fail"
                    } finally { q.disconnect() }      // stopped or failed halfway: hang up, or the other side waits for the rest
                }
            } catch (_: Exception) { x.state = "fail" }
            Hub.changed()
        }
        return ok
    }

    /** downloads every album pic I don't have yet into Pictures (or Movies) › OWO DROP › <party> */
    fun partyGet(c: Context, net: Network?, pics: List<JSONObject>, party: String, got: MutableSet<Int>, stop: () -> Boolean): Int {
        var ok = 0
        for (pj in pics) {
            if (stop()) break
            val id = pj.optInt("id"); if (id in got) continue
            val x = Hub.Xfer(pj.optString("name", "pic"), pj.optLong("size", -1), pj.optString("from"), true).apply { mime = pj.optString("mime") }
            Hub.xfers += x; Hub.changed()
            if (download(c, net, "$base/a/$id", x, "OWO DROP/" + Saver.clean(party.ifBlank { "Party" }), stop)) { got += id; ok++ }
        }
        return ok
    }

    /** small preview for the album grid */
    fun thumb(net: Network?, id: Int): android.graphics.Bitmap? = try {
        val h = NetUtil.open(net, "$base/at/$id", 4000)
        if (h.responseCode != 200) null else h.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }.also { h.disconnect() }
    } catch (_: Exception) { null }

    /** offers a note to a phone (or a computer) and waits for its yes; nothing else moves. Returns a plain-words result. */
    fun sendNote(c: Context, net: Network?, note: String, to: String, base: String = this.base, stop: () -> Boolean): String {
        val body = JSONObject().put("from", NetUtil.deviceName(c)).put("files", JSONArray()).put("text", note).toString().toByteArray()
        val h = NetUtil.open(net, "$base/api/offer").apply {
            requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/json"); setRequestProperty("User-Agent", ua(c)); setFixedLengthStreamingMode(body.size)
        }
        h.outputStream.use { it.write(body) }
        val id = h.inputStream.use { JSONObject(it.readBytes().decodeToString()).getString("id") }; h.disconnect()
        Hub.status = "Waiting for $to to tap yes…"; Hub.changed()
        val t0 = System.currentTimeMillis()
        while (true) {
            if (stop()) return "Stopped."
            Thread.sleep(1000)
            val s = NetUtil.open(net, "$base/api/offer/$id").let { q -> q.inputStream.use { JSONObject(it.readBytes().decodeToString()) }.also { q.disconnect() } }.optString("state")
            if (s == "yes") return "Note delivered to $to."
            if (s == "no") return "$to said no thanks."
            if (s != "wait" || System.currentTimeMillis() - t0 > 180_000) return "$to didn't answer."
        }
    }

    /** offers files to a phone in "Let someone send to me"; waits for its yes, then sends. Returns a plain-words result. */
    fun send(c: Context, net: Network?, items: List<Hub.Item>, to: String, base: String = this.base, trustPc: String = "", stop: () -> Boolean): String {
        val offer = JSONObject().put("from", NetUtil.deviceName(c)).put("files", JSONArray().apply { items.forEach { put(JSONObject().put("name", it.name).put("size", it.size)) } })
        if (trustPc.isNotBlank()) Trust.sign(c, trustPc, offer)   // a computer: say who this phone is, and sign if it trusts us
        val body = offer.toString().toByteArray()
        val h = NetUtil.open(net, "$base/api/offer").apply {
            requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/json"); setRequestProperty("User-Agent", ua(c)); setFixedLengthStreamingMode(body.size)
        }
        h.outputStream.use { it.write(body) }
        val id = h.inputStream.use { JSONObject(it.readBytes().decodeToString()).getString("id") }; h.disconnect()
        Hub.status = "Waiting for $to to tap yes…"; Hub.changed()
        val t0 = System.currentTimeMillis()
        while (true) {
            if (stop()) return "Stopped."
            Thread.sleep(1000)
            val a = NetUtil.open(net, "$base/api/offer/$id").let { q -> q.inputStream.use { JSONObject(it.readBytes().decodeToString()) }.also { q.disconnect() } }
            if (trustPc.isNotBlank()) Trust.took(c, trustPc, a)
            val s = a.optString("state")
            if (s == "yes") break
            if (s == "no") return "$to said no thanks."
            if (s != "wait" || System.currentTimeMillis() - t0 > 180_000) return "$to didn't answer."
        }
        Hub.status = "Dropping to $to"; Hub.changed()
        val xs = items.map { Hub.Xfer(it.name, it.size, to, false) }; Hub.xfers.addAll(xs); Hub.changed()
        var ok = 0; var full = false; var gone = 0       // gone: deleted after it was picked, so coming closer won't help
        items.forEachIndexed { i, it ->
            if (stop()) return@forEachIndexed
            val x = xs[i]
            try {
                val pfd = try { c.contentResolver.openFileDescriptor(it.uri, "r") } catch (_: java.io.FileNotFoundException) { gone++; null } ?: throw IllegalStateException("can't read")
                pfd.use { p ->
                    val len = if (it.size >= 0) it.size else p.statSize
                    val q = NetUtil.open(net, "$base/up/$id/$i").apply { requestMethod = "PUT"; doOutput = true; setFixedLengthStreamingMode(len); setRequestProperty("User-Agent", ua(c)) }
                    try { java.io.FileInputStream(p.fileDescriptor).use { s -> q.outputStream.use { o -> val buf = ByteArray(256 * 1024)
                        while (!stop()) { val r = s.read(buf); if (r < 0) break; o.write(buf, 0, r); x.done += r; Hub.changed() } } }
                    if (q.responseCode == 200) { x.state = "ok"; ok++; Shelf.sent(c, it, to) } else x.state = "fail"
                    } finally { q.disconnect() }      // stopped or failed halfway: hang up, or the other side waits for the rest
                }
            } catch (_: Exception) { x.state = "fail" }
            // it failed: ask why, so nobody is told to "stay close" when the other phone is simply full
            if (x.state == "fail" && !stop() && try { NetUtil.open(net, "$base/api/offer/$id").let { q -> q.inputStream.use { JSONObject(it.readBytes().decodeToString()) }.also { q.disconnect() } }.optBoolean("full") } catch (_: Exception) { false }) { x.full = true; full = true }
            Hub.changed()
        }
        return if (ok == items.size) "Landed! ${items.size} ${if (items.size == 1) "file" else "files"} dropped to $to." else if (full) "$ok of ${items.size} landed. $to is out of space." else if (gone > 0 && ok + gone == items.size) "$ok of ${items.size} landed. ${if (gone == 1) "The other one is" else "The other $gone are"} no longer on this phone." else "$ok of ${items.size} landed. Stay close and try the rest again."
    }

}
