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

    class NotNow : Exception()
    /** what is in the drop. null = their person hasn't answered "Let them in?" yet; NotNow = they said no */
    fun info(c: Context, net: Network?, inside: Boolean = false): JSONObject? {
        // look at the door first (no User-Agent of ours: that asks nobody anything). If they always let us in, show the pass
        val door = if (inside) JSONObject() else try { NetUtil.open(net, "$base/api/info").run { inputStream.use { JSONObject(it.readBytes().decodeToString()) }.also { disconnect() } } } catch (_: Exception) { JSONObject() }
        val secret = Trust.door(c, door.optString("id"))
        val h = NetUtil.open(net, "$base/api/info").apply { setRequestProperty("User-Agent", ua(c))
            if (door.has("word")) setRequestProperty("X-OWO-Pass", Trust.myId(c) + ":" + (secret?.let { Trust.prove(it, door.getString("word")) } ?: "")) }
        when (h.responseCode) { 403 -> { h.disconnect(); return null }; 410 -> { h.disconnect(); throw NotNow() } }
        return h.inputStream.use { JSONObject(it.readBytes().decodeToString()) }.also { h.disconnect(); if (it.has("pass")) Trust.saveDoor(c, it.optString("id"), it.optString("pass")) }
    }

    /** catches every file of the drop from number [first] on; returns how many landed. Three lines at once if their DROP can ([lanes]) */
    fun catchAll(c: Context, net: Network?, files: JSONArray, from: String, lanes: Int = 1, first: Int = 0, stop: () -> Boolean): Int {
        val xs = (first until files.length()).map { i -> files.getJSONObject(i).let { Hub.Xfer(it.optString("name", "file"), it.optLong("size", -1), from, true).apply { mime = it.optString("mime"); peek = { small(c, net, "$base/t/$i") } } } }
        Hub.xfers.addAll(xs); Hub.changed()
        val sinks = java.util.concurrent.ConcurrentHashMap<Int, Sink>(); val whole = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        fun sink(i: Int): Sink? = synchronized(sinks) { sinks[i] ?: try { val x = xs[i]
            if (!Saver.fits(c, x.size)) { x.full = true; x.state = "fail"; Hub.changed(); null } else Sink(c, x, x.name, "OWO DROP", { !stop() }) { }.also { sinks[i] = it } } catch (_: Exception) { null } }
        Lanes.run(Lanes.cut(xs.map { it.size }, lanes), lanes, stop) { p -> val x = xs[p.i]; val url = "$base/f/${p.i + first}"
            if (!p.cut) download(c, net, url, x, "OWO DROP", lanes > 1, stop)
            else if (x.state == "go" && p.i !in whole) { val s = sink(p.i)
                val r = if (s == null) 409 else piece(c, net, url, s, p, stop)
                if (r == 409 && x.state == "go" && whole.add(p.i)) { sinks[p.i]?.drop(); synchronized(x) { x.done = 0; x.state = "go" }; download(c, net, url, x, "OWO DROP", true, stop) }      // can't be cut (a pipe, or a folder that writes only from the start)
                else if (r == 0) s?.drop() } }
        xs.forEach { if (it.state == "go") it.state = "fail" }; Hub.changed()       // stopped before their turn
        return xs.count { it.state == "ok" }
    }
    /** one piece of a big file. 200 = in, 409 = this file only goes whole, 0 = given up */
    private fun piece(c: Context, net: Network?, url: String, s: Sink, p: Lanes.Piece, stop: () -> Boolean): Int {
        var got = 0L; var tries = 0; val buf = ByteArray(256 * 1024)
        while (!stop() && !s.over) {
            if (net == null && !NetUtil.onDrop()) break
            var h: java.net.HttpURLConnection? = null
            try {
                h = NetUtil.open(net, url).apply { setRequestProperty("User-Agent", ua(c)); setRequestProperty("X-OWO-Piece", p.from.toString()); setRequestProperty("Range", "bytes=${p.from + got}-${p.from + p.len - 1}") }
                lines += h
                when (h.responseCode) { 206 -> {}; 409 -> { h.errorStream?.use { it.readBytes() }; return 409 }; else -> throw IllegalStateException("http ${h.responseCode}") }
                h.inputStream.use { i -> while (!stop() && got < p.len) { val r = i.read(buf, 0, minOf(buf.size.toLong(), p.len - got).toInt()); if (r < 0) break; s.write(buf, r, p.from + got); got += r } }
                if (got == p.len) return if (s.done(p.from, p.len)) 200 else 0
                throw java.io.IOException("cut off")
            } catch (_: Exception) { h?.disconnect(); if (s.x.full || s.over || stop() || ++tries > 6) break; Thread.sleep(1200L * tries) }      // the link blipped: carry on where this piece stopped
            finally { h?.let { lines -= it } }
        }
        return if (s.x.state == "ok") 200 else 0
    }

    /** the connections files are moving on. Stop hangs up before it leaves the network, or the sender waits on a dead line */
    private val lines = java.util.concurrent.ConcurrentHashMap.newKeySet<java.net.HttpURLConnection>()
    fun hangUp() { val l = lines.toList(); lines.clear(); if (l.isNotEmpty()) Thread { l.forEach { try { it.disconnect() } catch (_: Exception) {} } }.start() }

    private fun download(c: Context, net: Network?, url: String, x: Hub.Xfer, folder: String, keep: Boolean, stop: () -> Boolean): Boolean {
        if (!Saver.fits(c, x.size)) { x.full = true; x.state = "fail"; Hub.changed(); return false }
        val (u, os, mime) = try { Saver.split(x.name, folder).let { (dir, base) -> Saver.open(c, base, x.mime, dir) } } catch (_: Exception) { x.state = "fail"; Hub.changed(); return false }
        x.mime = mime
        var tries = 0; var now: java.net.HttpURLConnection? = null
        os.use { o ->
            while (!stop()) {
                if (net == null && !NetUtil.onDrop()) break           // the sender closed the drop: no point in trying again
                try {
                    val h = NetUtil.open(net, url).apply { setRequestProperty("User-Agent", ua(c)); if (keep) setRequestProperty("X-OWO-Keep", "1"); if (x.done > 0) setRequestProperty("Range", "bytes=${x.done}-") }
                    now?.let { lines -= it }; now = h; lines += h
                    val code = h.responseCode
                    if (x.done > 0 && code == 200) throw IllegalStateException("no resume")   // started over: can't append safely
                    if (code != 200 && code != 206) throw IllegalStateException("http $code")
                    h.inputStream.use { s ->
                        val buf = ByteArray(256 * 1024)
                        while (!stop()) { val r = s.read(buf); if (r < 0) break
                            try { o.write(buf, 0, r) } catch (e: Exception) { x.full = true; throw e }      // half a piece may be written: never carry on after it
                            x.done += r; Hub.changed() }
                    }
                    if (!keep) h.disconnect()
                    if (x.size < 0 || x.done >= x.size) break
                } catch (e: Exception) {
                    if (x.full || e.message == "no resume" || ++tries > 6) break
                    Thread.sleep(1200L * tries)                       // the link blipped: wait, then carry on where we stopped
                }
            }
        }
        now?.let { lines -= it }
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
            if (download(c, net, "$base/a/$id", x, "OWO DROP/" + Saver.clean(party.ifBlank { "Party" }), false, stop)) { got += id; ok++ }
        }
        return ok
    }

    /** small preview for the album grid */
    fun thumb(net: Network?, id: Int) = small(null, net, "$base/at/$id")
    private fun small(c: Context?, net: Network?, url: String): android.graphics.Bitmap? = try {
        val h = NetUtil.open(net, url, 4000).apply { if (c != null) setRequestProperty("User-Agent", ua(c)) }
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

    /** a drop on its way out. What is picked meanwhile joins it: no second question */
    class Out(first: List<Hub.Item>) {
        @Volatile var items = first; internal set                    // all of it, in the order it goes
        internal val wait = ArrayDeque<List<Hub.Item>>(); internal val next = ArrayDeque<Pair<Int, List<Hub.Item>>>()
        @Volatile var open = true; internal set
        internal var tell: ((List<Hub.Item>) -> Int?)? = null         // asks the other side to make room; null = it can't (an older DROP, or it is just over)
        internal val busy = Any()
        val behind get() = synchronized(wait) { wait.sumOf { l -> l.sumOf { it.size.coerceAtLeast(0) } } + next.sumOf { l -> l.second.sumOf { it.size.coerceAtLeast(0) } } }
        val queued get() = synchronized(wait) { wait.sumOf { it.size } + next.sumOf { it.second.size } }
        /** not on the main thread. false = too late, it is over */
        fun add(more: List<Hub.Item>): Boolean { synchronized(wait) { if (!open || more.isEmpty()) return false; wait += more }; Hub.changed(); grow(); return true }
        internal fun grow() { synchronized(busy) { while (true) { val l = synchronized(wait) { wait.firstOrNull() } ?: return; val t = tell ?: return
            val at = try { t(l) } catch (_: Exception) { null }; if (at == null) { tell = null; return }
            synchronized(wait) { wait.removeAt(0); next += at to l }; Hub.changed() } } }
    }
    private fun post(c: Context, net: Network?, url: String, j: JSONObject): JSONObject? { val body = j.toString().toByteArray()
        val h = NetUtil.open(net, url).apply { requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/json"); setRequestProperty("User-Agent", ua(c)); setFixedLengthStreamingMode(body.size) }
        try { h.outputStream.use { it.write(body) }; return if (h.responseCode != 200) null else h.inputStream.use { JSONObject(it.readBytes().decodeToString().ifBlank { "{}" }) } } finally { h.disconnect() } }
    private fun names(l: List<Hub.Item>) = JSONArray().apply { l.forEach { put(JSONObject().put("name", it.name).put("size", it.size)) } }

    /** offers files to a phone in "Let someone send to me" or a computer; waits for its yes, then sends. Returns a plain-words result.
     *  [hop] = the computer's id when it may come onto this phone's own network for it */
    fun send(c: Context, net: Network?, out: Out, to: String, base: String = this.base, trustPc: String = "", hop: Boolean = false, stop: () -> Boolean): String {
        var ok = 0; var n = 0; var full = false; var gone = 0; var batch = out.items      // gone: deleted after it was picked, so coming closer won't help
        fun ending() = if (n > 0 && ok == n) "Landed! $n ${if (n == 1) "file" else "files"} dropped to $to." else if (full) "$ok of $n landed. $to is out of space." else if (gone > 0 && ok + gone == n) "$ok of $n landed. ${if (gone == 1) "The other one is" else "The other $gone are"} no longer on this phone." else "$ok of $n landed. Stay close and try the rest again."
        try { while (true) {
            var road = base; val size = batch.sumOf { it.size.coerceAtLeast(0) }; val fast = hop && size >= Hop.MIN && Hop.can(c)
            val offer = JSONObject().put("from", NetUtil.deviceName(c)).put("files", names(batch)); if (fast) offer.put("hop", true)
            if (trustPc.isNotBlank()) Trust.sign(c, trustPc, offer)   // a computer: say who this phone is, and sign if it trusts us
            val said = post(c, net, "$base/api/offer", offer) ?: throw IllegalStateException("no offer"); val id = said.getString("id")
            Hub.status = "Waiting for $to to tap yes…"; Hub.changed()
            val t0 = System.currentTimeMillis(); var comes = false
            while (true) {
                if (stop()) return "Stopped."
                Thread.sleep(1000)
                val a = NetUtil.open(net, "$base/api/offer/$id").let { q -> q.inputStream.use { JSONObject(it.readBytes().decodeToString()) }.also { q.disconnect() } }
                if (trustPc.isNotBlank()) Trust.took(c, trustPc, a)
                val s = a.optString("state")
                if (s == "yes") { comes = fast && a.optBoolean("hop"); break }
                if (s == "no") return if (n > 0) ending() else "$to said no thanks."
                if (s != "wait" || System.currentTimeMillis() - t0 > 180_000) return if (n > 0) ending() else "$to didn't answer."
            }
            if (comes) { Hub.status = "Opening the fast lane…"; Hub.changed()
                val key = Hop.open(c) { }
                if (key != null && try { post(c, net, "$base/api/hop/$id", key) } catch (_: Exception) { null } != null)
                    Hop.arrival(trustPc, stop)?.let { road = it } ?: run { Hop.close(); val t = System.currentTimeMillis()      // no luck: the Wi-Fi both know, once the computer is back on it
                        while (!stop() && System.currentTimeMillis() - t < 40_000) try { NetUtil.open(net, "$base/api/info", 2000).run { responseCode; disconnect() }; break } catch (_: Exception) { Thread.sleep(1000) } }
                else Hop.close() }
            val lanes = said.optInt("lanes", 1).coerceIn(1, Lanes.N)
            if (said.optBoolean("more")) { val r = road; out.tell = { l -> post(c, net, "$r/api/offer/$id/more", JSONObject().put("files", names(l)))?.optInt("first", -1)?.takeIf { it >= 0 } } }
            Hub.status = "Dropping to $to"; Hub.changed()
            var first = 0; var todo: List<Hub.Item>? = batch
            while (todo != null) {
                n += todo.size; val r = sendBatch(c, net, road, id, todo, first, to, lanes, stop); ok += r[0]; full = full || r[1] > 0; gone += r[2]
                out.grow()                                   // waits for one that is just being added
                todo = synchronized(out.wait) { if (stop()) null else (if (out.next.isEmpty()) null else out.next.removeAt(0)) }?.let { (at, l) -> first = at; out.items = out.items + l; l }
            }
            out.tell = null; if (road != base) Hop.close()
            // an older DROP can't take them into the same drop: they go right after it, with a question of their own
            batch = synchronized(out.wait) { if (stop() || out.wait.isEmpty()) { out.open = false; null } else out.wait.flatten().also { out.wait.clear() } } ?: break
            out.items = out.items + batch
        } } finally { synchronized(out.wait) { out.open = false; out.items = out.items + out.next.flatMap { it.second } + out.wait.flatten(); out.next.clear(); out.wait.clear() }; if (hop) Hop.close() }
        return ending()
    }

    /** [batch] = files [first]… of an accepted offer. (landed, the other side is full, no longer here) */
    private fun sendBatch(c: Context, net: Network?, base: String, id: String, batch: List<Hub.Item>, first: Int, to: String, lanes: Int, stop: () -> Boolean): IntArray {
        val xs = batch.map { Hub.Xfer(it.name, it.size, to, false).apply { src = it.uri; mime = it.mime } }; Hub.xfers.addAll(xs); Hub.changed()
        val gone = java.util.concurrent.atomic.AtomicInteger(); val full = java.util.concurrent.atomic.AtomicBoolean(); val need = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        // a file that can't be read from the middle goes whole
        val ps = Lanes.cut(batch.map { it.size.takeIf { s -> lanes > 1 && s > 2 * Lanes.PIECE && try { c.contentResolver.openFileDescriptor(it.uri, "r")?.use { p -> Lanes.seeks(p) && p.statSize == s } == true } catch (_: Exception) { false } } ?: -1L }, lanes)
        ps.forEach { need.merge(it.i, 1, Int::plus) }
        Lanes.run(ps, lanes, stop) { p ->
            val x = xs[p.i]; val it = batch[p.i]; if (x.state == "fail") return@run
            var good = false; var t = 0; val goes = if (lanes > 1) 3 else 1        // a blip costs one piece, not the whole file
            while (!good && !stop() && x.state == "go" && t < goes) { if (t > 0) Thread.sleep(1000L * t); t++
                var sent = 0L; var q: java.net.HttpURLConnection? = null
                try {
                    val pfd = try { c.contentResolver.openFileDescriptor(it.uri, "r") } catch (_: java.io.FileNotFoundException) { gone.incrementAndGet(); x.state = "fail"; null } ?: break
                    pfd.use { fd ->
                        val len = if (p.cut) p.len else if (it.size >= 0) it.size else fd.statSize
                        q = NetUtil.open(net, "$base/up/$id/${p.i + first}").apply { requestMethod = "PUT"; doOutput = true; readTimeout = 40_000; setFixedLengthStreamingMode(len); setRequestProperty("User-Agent", ua(c))
                            if (lanes > 1) setRequestProperty("X-OWO-Keep", "1"); if (p.cut) setRequestProperty("X-OWO-Piece", "${p.from}/${it.size}") }
                        val l = q!!; lines += l
                        java.io.FileInputStream(fd.fileDescriptor).use { s -> if (p.cut) s.channel.position(p.from)
                            l.outputStream.use { o -> val buf = ByteArray(256 * 1024)
                                while (!stop() && x.state == "go") { val r = s.read(buf, 0, if (len >= 0) minOf(buf.size.toLong(), len - sent).toInt() else buf.size); if (r <= 0) break; o.write(buf, 0, r); sent += r; x.add(r.toLong()); Hub.changed() } } }
                        val code = l.responseCode; good = code == 200
                        if (good) l.inputStream.use { b -> b.readBytes() } else if (code == 507) { full.set(true); x.full = true; x.state = "fail" }
                        Unit
                    }
                } catch (_: Exception) {}
                q?.let { l -> lines -= l; if (!good || lanes < 2) l.disconnect() }      // stopped or failed halfway: hang up, or the other side waits for the rest
                if (!good) x.add(-sent)
            }
            if (good) { if (need.merge(p.i, -1, Int::plus) == 0) { x.state = "ok"; Shelf.sent(c, it, to) } }
            else { val was = synchronized(x) { (x.state == "go").also { x.state = "fail" } }
                // it failed: ask why, so nobody is told to "stay close" when the other phone is simply full
                if (was && !stop() && try { NetUtil.open(net, "$base/api/offer/$id").let { q -> q.inputStream.use { JSONObject(it.readBytes().decodeToString()) }.also { q.disconnect() } }.optBoolean("full") } catch (_: Exception) { false }) { x.full = true; full.set(true) }
                if (p.cut) try { NetUtil.open(net, "$base/up/$id/${p.i + first}", 3000).run { requestMethod = "DELETE"; setRequestProperty("User-Agent", ua(c)); responseCode; disconnect() } } catch (_: Exception) {} }
            Hub.changed()
        }
        xs.forEach { if (it.state == "go") it.state = "fail" }; Hub.changed()
        return intArrayOf(xs.count { it.state == "ok" }, if (full.get()) 1 else 0, gone.get())
    }

}
