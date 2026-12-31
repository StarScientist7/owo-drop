package com.owo.drop

// The tiny web server on the drop network. It listens ONLY on the drop network (never on your home or
// college Wi-Fi), and nothing lands on this phone without a "yes" on the screen.
//   GET  /               the page iPhones and laptops see
//   GET  /api/info       who is dropping what (JSON), used by other OWO DROP phones. On a network whose password can be guessed,
//                        only for devices this person let in: a browser is told "wait", another OWO DROP is kept on the line
//   GET  /f/<i>          one file (supports resume with Range)
//   GET  /t/<i>          a small preview picture
//   GET  /all.zip        everything in one zip (no compression: photos and videos are already packed)
//   GET  /owo-drop.apk   this app itself, so an Android friend can get it with no internet
//   POST /api/offer      "may I send you these?" -> {id}; GET /api/offer/<id> -> {state}
//   PUT  /up/<id>/<i>    the files of an accepted offer
import android.content.Context
import android.graphics.Bitmap
import android.provider.OpenableColumns
import android.util.Size
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

class Server(private val c: Context, private val onOffer: (Hub.Offer) -> Unit, private val onLanded: (Hub.Xfer) -> Unit, private val key: String? = null, private val inbox: Boolean = false, private val onGuest: ((Hub.Guest) -> Unit)? = null) {
    private var sock: ServerSocket? = null

    fun start(ip: String, port: Int = NetUtil.PORT) {
        stop()
        val s = ServerSocket(port, 50, InetAddress.getByName(ip)).apply { reuseAddress = true }
        sock = s
        thread(name = "drop-server") {
            while (!s.isClosed) { val k = try { s.accept() } catch (_: Exception) { break }; thread { lines += k; try { handle(k) } catch (_: Exception) {} finally { lines -= k; hang(k) } } }
        }
    }
    fun stop() { try { sock?.close() } catch (_: Exception) {}; sock = null; val l = lines.toList(); thread { l.forEach { hang(it) } } }
    /** every open connection: hung up when the drop closes, so nobody waits on a dead line */
    private val lines = java.util.concurrent.CopyOnWriteArrayList<Socket>()
    private fun hang(k: Socket) { try { k.close() } catch (_: Exception) {} }
    /** a file on its way to another OWO DROP, and when it last moved */
    private class Live(val k: Socket, val x: Hub.Xfer) { var done = -1L; var at = 0L }
    private val live = java.util.concurrent.CopyOnWriteArrayList<Live>()
    /** once a second: nothing moved for 15 s = that phone left without a word. (Browsers are left alone: they wait while a person picks a folder) */
    fun sweep() { val now = System.currentTimeMillis()
        shares.values.forEach { s -> synchronized(s) { if (s.open == 0 && s.x.state == "go" && now - s.at > 15_000) { s.x.state = "fail"; Hub.broke() } } }      // left between two pieces
        live.forEach { l -> if (l.x.done != l.done) { l.done = l.x.done; l.at = now } else if (now - l.at > 15_000) { live -= l; thread { hang(l.k) } } } }

    fun describe(uris: List<android.net.Uri>, wait: Boolean = true): List<Hub.Item> { if (wait) Hand.settle(); return named(uris) }
    /** one file, straight from its app */
    fun describe1(u: android.net.Uri) = named(listOf(u))[0]
    private fun named(uris: List<android.net.Uri>): List<Hub.Item> = describe0(uris).map { i -> Hub.paths[i.uri]?.let { Hub.Item(i.uri, it, i.size, i.mime) } ?: i }
    private fun describe0(uris: List<android.net.Uri>): List<Hub.Item> = uris.map { u ->
        Hub.known[u]?.let { return@map it }
        Hub.named[u]?.let { (n, m) -> return@map Hub.Item(u, n, u.path?.let { java.io.File(it).length() } ?: -1L, m) }   // a shared app's part
        var name = "file"; var size = -1L
        if (u.scheme == "file") u.path?.let { java.io.File(it) }?.let { name = it.name; size = it.length() }
        else try {
            c.contentResolver.query(u, null, null, null, null)?.use { q ->
                if (q.moveToFirst()) {
                    q.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { q.getString(it)?.let { n -> name = n } }
                    q.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { if (!q.isNull(it)) size = q.getLong(it) }
                    // the photo picker hides real names ("73781.jpg" is just its id): name it by when it was taken, like a camera would
                    if (name.substringBeforeLast('.').all { it.isDigit() }) {
                        val t = listOf("date_taken_ms", "datetaken", "date_added").firstNotNullOfOrNull { col -> q.getColumnIndex(col).takeIf { it >= 0 && !q.isNull(it) }?.let { q.getLong(it) }?.takeIf { it > 0 }?.let { if (col == "date_added") it * 1000 else it } }
                        if (t != null) {
                            val ext = name.substringAfterLast('.', "").ifBlank { Saver.mimeOf(name, c.contentResolver.getType(u)).substringAfter('/').replace("jpeg", "jpg") }
                            val kind = if (c.contentResolver.getType(u)?.startsWith("video") == true) "VID" else "IMG"
                            name = kind + java.text.SimpleDateFormat("_yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date(t)) + "." + ext
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        Hub.Item(u, name, size, Saver.mimeOf(name, c.contentResolver.getType(u)))
    }

    private fun handle(k: Socket) {
        k.soTimeout = 30000
        val inp = BufferedInputStream(k.getInputStream(), 64 * 1024)
        while (one(k, inp)) { }
    }
    /** one request. True = the line stays open for the next (an OWO DROP that asked for that, after a file that went well) */
    private fun one(k: Socket, inp: BufferedInputStream): Boolean {
        val line = readLine(inp) ?: return false
        val hdr = HashMap<String, String>()
        while (true) { val h = readLine(inp) ?: return false; if (h.isEmpty()) break
            val i = h.indexOf(':'); if (i > 0) hdr[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim() }
        val parts = line.split(' ')
        val method = parts.getOrElse(0) { "" }; val path = parts.getOrElse(1) { "/" }.substringBefore('?')
        val out = k.getOutputStream()
        // Same Wi-Fi mode: anyone on this Wi-Fi could knock, so only the browser that opened the full link (with its key) gets in
        var cookie = ""
        if (key != null) {
            val qk = parts.getOrElse(1) { "" }.substringAfter('?', "").split('&').firstOrNull { it.startsWith("k=") }?.removePrefix("k=")
            val ck = (hdr["cookie"] ?: "").split(';').map { it.trim() }.firstOrNull { it.startsWith("owo=") }?.removePrefix("owo=")
            if (qk != key && ck != key) { text(out, 403, "text/html; charset=utf-8", "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><body style='font:18px sans-serif;padding:24px;color:#1d2b53'>Almost! Type the <b>whole</b> link shown on the phone, including the part after the <b>?</b>"); return false }
            if (qk == key) cookie = "Set-Cookie: owo=$key; Path=/; SameSite=Strict\r\n"
        }
        val who = whoIs(hdr["user-agent"] ?: "", k.inetAddress.hostAddress ?: "")
        if (inbox) {   // DROP for PC: computers may only ask to send (the person still says yes); nothing here can be read
            val from = Lan.pcs[k.inetAddress.hostAddress ?: ""]?.name ?: who
            when {
                method == "GET" && path == "/api/info" -> text(out, 200, "application/json", JSONObject().put("app", "owo-drop").put("v", 1).put("kind", "phone").put("name", NetUtil.deviceName(c)).put("mode", "inbox").toString())
                method == "POST" && path.startsWith("/api/offer/") && path.endsWith("/more") -> more(out, inp, hdr, path.substringAfter("/api/offer/").removeSuffix("/more"))
                method == "POST" && path == "/api/offer" -> offer(out, inp, hdr, from)
                method == "GET" && path.startsWith("/api/offer/") -> { val o = Hub.offers[path.removePrefix("/api/offer/")]; o?.seen = System.currentTimeMillis(); val soon = o?.state == "yes" && o.road == null && System.currentTimeMillis() < o.roadIn      // the fast lane is still opening
                    text(out, if (o == null) 404 else 200, "application/json", JSONObject().put("full", o?.full == true).put("state", if (soon) "wait" else o?.state ?: "gone").apply { o?.road?.let { put("hop", it) } }.toString()) }
                method == "PUT" && path.startsWith("/up/") -> return upload(out, inp, path.removePrefix("/up/"), hdr)
                method == "DELETE" && path.startsWith("/up/") -> letGo(out, path)
                else -> text(out, 404, "text/plain", "not here")
            }
            return false
        }
        if (onGuest != null && !atDoor(out, method, path, hdr, k.inetAddress.hostAddress ?: "", who)) return false
        if (Hub.mode == "party") k.inetAddress.hostAddress?.let { ip -> Hub.peers[ip] = (Hub.peers[ip]?.first?.takeIf { n -> n != who } ?: who) to System.currentTimeMillis() }
        when {
            method == "GET" && path == "/" -> text(out, 200, "text/html; charset=utf-8", Page.html, cookie)
            method == "GET" && path == "/api/info" -> handOver(out, k.inetAddress.hostAddress ?: "", hdr)
            method == "GET" && path.startsWith("/f/") && hdr["x-owo-piece"] != null -> return piece(out, path.removePrefix("/f/").toIntOrNull() ?: -1, hdr, who, k)
            method == "GET" && path.startsWith("/f/") -> return file(out, Hub.items.getOrNull(path.removePrefix("/f/").toIntOrNull() ?: -1), hdr["range"], who, k.takeIf { hdr["user-agent"]?.startsWith("OWO-DROP") == true }, hdr["x-owo-keep"] != null)
            method == "GET" && path.startsWith("/t/") -> thumb(out, Hub.items.getOrNull(path.removePrefix("/t/").toIntOrNull() ?: -1))
            method == "GET" && path.startsWith("/a/") -> file(out, pic(path.removePrefix("/a/")), hdr["range"], who)
            method == "GET" && path.startsWith("/at/") -> thumb(out, pic(path.removePrefix("/at/")))
            method == "GET" && path == "/album.zip" -> zip(out, who, Hub.album.mapNotNull { p -> p.uri?.let { Hub.Item(it, p.name, p.size, p.mime) } }, "${Hub.partyName.ifBlank { "Party" }}.zip")
            method == "GET" && path == "/all.zip" -> zip(out, who, Hub.items, "OWO DROP.zip")
            method == "GET" && path == "/owo-drop.apk" -> apk(out)
            method == "GET" && path == "/owo-drop-pc.deb" -> pc(out, "deb")
            method == "GET" && path == "/owo-drop-pc-setup.exe" -> pc(out, "exe")
            method == "POST" && path.startsWith("/api/offer/") && path.endsWith("/more") -> more(out, inp, hdr, path.substringAfter("/api/offer/").removeSuffix("/more"))
                method == "POST" && path == "/api/offer" -> offer(out, inp, hdr, who)
            method == "GET" && path.startsWith("/api/offer/") -> {
                val o = Hub.offers[path.removePrefix("/api/offer/")] ?: run { text(out, 404, "application/json", "{\"state\":\"gone\"}"); return false }
                o.seen = System.currentTimeMillis()
                text(out, 200, "application/json", JSONObject().put("state", o.state).put("full", o.full).toString())
            }
            method == "PUT" && path.startsWith("/up/") -> return upload(out, inp, path.removePrefix("/up/"), hdr)
            method == "DELETE" && path.startsWith("/up/") -> letGo(out, path)
            else -> text(out, 404, "text/plain", "not here")
        }
        return false
    }

    /** "Let them in?": true = this device may have what it asks for. If not, it has been answered here.
     *  Open to all: the page itself, the installers, and offers to THIS phone (they ask their own question; at a party they don't, so there they wait too). */
    private fun atDoor(out: OutputStream, method: String, path: String, hdr: Map<String, String>, ip: String, who: String): Boolean {
        val ua = hdr["user-agent"] ?: ""
        if (Hub.mode == "catch" || path == "/" || path == "/owo-drop.apk" || path.startsWith("/owo-drop-pc")) return true
        if (path.startsWith("/up/") || path.startsWith("/api/offer") && (Hub.mode == "drop" || method == "GET")) return true
        val info = path == "/api/info"
        if (!info || ua.startsWith("Dalvik")) {      // a file, or another DROP only testing the line: no question for that
            if (Hub.guests[ip]?.state == "yes") return true
            if (!info) { text(out, 403, "text/plain", "ask first"); return false }
            text(out, 200, "application/json", waiting("wait", ip)); return false
        }
        val said = hdr["x-owo-pass"] ?: ""; val word = Hub.words[ip]
        val known = Trust.byCookie(c, hdr["cookie"] ?: "") || word != null && Trust.byProof(c, word, said)
        val app = if (ua.startsWith("OWO-DROP/")) said.substringBefore(':').takeIf { it.length == 32 && it.all { ch -> ch in "0123456789abcdef" } } else ""
        val (g, fresh) = Hub.knock(ip, who, app, known); if (fresh) onGuest?.invoke(g)
        if (!ua.startsWith("OWO-DROP/")) { if (g.state == "yes") return true; text(out, 200, "application/json", waiting(if (g.state == "no") "no" else "wait", ip)); return false }
        // another OWO DROP: older ones ask only once and wait 20 s for the answer, so the answer waits for the person
        val t0 = System.currentTimeMillis()
        while (g.state == "wait" && sock?.isClosed == false && System.currentTimeMillis() - t0 < 17_000) { g.seen = System.currentTimeMillis(); Thread.sleep(150) }
        if (g.state == "yes") return true
        text(out, if (g.state == "no") 410 else 403, "text/plain", "not yet"); return false
    }
    /** the drop's list. After "Always let them in" it carries their pass, until they show they have it (an iPhone's
     *  pop-up browser and Safari are two browsers on one device: each needs its own copy) */
    private fun handOver(out: OutputStream, ip: String, hdr: Map<String, String>) {
        val g = Hub.guests[ip]; val j = info(); var cookie = ""
        if (g != null && g.always) synchronized(g) {
            val x = g.pass ?: Trust.letIn(c, g.app ?: "", g.who).also { g.pass = it }
            if (g.app == "") { if (!Trust.byCookie(c, hdr["cookie"] ?: "")) cookie = Trust.cookie(c, x) }
            else if ("x-owo-pass" in hdr) j.put("pass", x.secret).put("id", Trust.myId(c)) }
        text(out, 200, "application/json", j.toString(), cookie)
    }
    private fun waiting(mode: String, ip: String) = JSONObject().put("app", "owo-drop").put("v", 1).put("id", Trust.myId(c)).put("word", Hub.words.getOrPut(ip) { java.util.UUID.randomUUID().toString() }).put("name", NetUtil.deviceName(c)).put("mode", mode).put("pc", JSONArray(PcKit.kinds(c))).put("files", JSONArray()).toString()

    private fun whoIs(ua: String, ip: String) = when {
        ua.contains("OWO-DROP/") -> ua.substringAfter("OWO-DROP/").substringAfter(' ').take(30).ifBlank { "A phone" }
        ua.contains("iPhone") -> "an iPhone"
        ua.contains("iPad") -> "an iPad"
        ua.contains("Android") -> "an Android phone"
        ua.contains("Macintosh") || ua.contains("Windows") || ua.contains("Linux") || ua.contains("CrOS") -> "a laptop"
        else -> "a device ($ip)"
    }

    private fun pic(id: String): Hub.Item? = Hub.album.firstOrNull { it.id.toString() == id }?.let { p -> p.uri?.let { Hub.Item(it, p.name, p.size, p.mime) } }

    private fun info() = JSONObject()
        .put("app", "owo-drop").put("v", 1)
        .put("name", NetUtil.deviceName(c))
        .put("mode", Hub.mode).put("lanes", Lanes.N)
        .put("move", Mover.moving)                          // "New phone? Move in": the catcher says welcome
        .put("pc", JSONArray(PcKit.kinds(c)))                // what OWO DROP for PC copies this phone can hand out
        .put("files", JSONArray().apply { Hub.items.forEach { put(JSONObject().put("name", it.name).put("size", it.size).put("mime", it.mime)) } })
        .apply { if (Hub.mode == "party") {
            put("party", Hub.partyName); put("friends", Hub.friendsIn())
            put("album", JSONArray().apply { val host = NetUtil.deviceName(c)   // the host's own pics are "You" only on the host
                Hub.album.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("size", it.size).put("mime", it.mime).put("from", if (it.from == "You") host else it.from)) } })
        } }

    private fun file(out: OutputStream, item: Hub.Item?, range: String?, who: String, k: Socket? = null, keep: Boolean = false): Boolean {
        val f = item ?: return no(out, "gone")
        val rm = range?.let { Regex("bytes=(\\d+)-(\\d*)").find(it) }
        val from = rm?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val until = rm?.groupValues?.get(2)?.toLongOrNull()          // asked for a slice (Safari previews do this)
        val pfd = c.contentResolver.openFileDescriptor(f.uri, "r") ?: return no(out, "gone")
        pfd.use {
            val size = if (f.size >= 0) f.size else pfd.statSize
            val fin = FileInputStream(pfd.fileDescriptor)
            if (from > 0) fin.channel.position(from)
            val head = StringBuilder(if (rm != null && size >= 0) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            head.append("Content-Type: ${f.mime}\r\nAccept-Ranges: bytes\r\n")
            val last = if (size >= 0) minOf(until ?: (size - 1), size - 1) else -1L
            if (size >= 0) { head.append("Content-Length: ${last - from + 1}\r\n"); if (rm != null) head.append("Content-Range: bytes $from-$last/$size\r\n") }
            head.append("Content-Disposition: attachment; filename=\"${f.name.replace("\"", "")}\"; filename*=UTF-8''${java.net.URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")}\r\n")
            val stay = keep && size >= 0; head.append(if (stay) "\r\n" else "Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray())
            val x = Hub.Xfer(f.name, size, who, false).also { x -> x.done = from; x.src = f.uri; x.mime = f.mime; Hub.xfers += x; Hub.changed() }
            x.all = k != null; val l = k?.let { Live(it, x) }?.also { live += it }
            try { pump(fin, out, x, if (size >= 0) last - from + 1 else Long.MAX_VALUE); out.flush(); x.state = "ok"; Hub.broke()
                if (Hub.mode == "drop" && (size < 0 || last == size - 1)) Shelf.sent(c, f, who) }        // the last piece went: the whole file is theirs catch (e: Exception) { x.state = "fail"; Hub.broke(); throw e }
            finally { if (l != null) live -= l; Stats.moved(c, x.done - from); Hub.changed() }   // what we send counts as data saved too
            return stay
        }
    }
    private fun no(out: OutputStream, why: String): Boolean { text(out, 404, "text/plain", why); return false }

    /** a big file that another OWO DROP fetches in pieces: one line on this screen, however many lines carry it */
    private class Share(val x: Hub.Xfer) { val sent = HashMap<Long, Long>(); var open = 0; @Volatile var at = System.currentTimeMillis()
        /** [from] = where the piece starts, [n] = how much of it is gone out. True = that was the last of the file */
        @Synchronized fun count(from: Long, n: Long): Boolean { sent[from] = n; x.done = sent.values.sum(); at = System.currentTimeMillis(); return x.done >= x.size } }
    private val shares = ConcurrentHashMap<String, Share>()
    private fun piece(out: OutputStream, i: Int, hdr: Map<String, String>, who: String, k: Socket): Boolean {
        val f = Hub.items.getOrNull(i) ?: return no(out, "gone"); val start = hdr["x-owo-piece"]!!.toLongOrNull() ?: return no(out, "what?")
        val (from, last) = Regex("bytes=(\\d{1,15})-(\\d{1,15})").matchEntire(hdr["range"] ?: "")?.destructured?.let { (a, b) -> a.toLong() to b.toLong() } ?: return no(out, "what?")
        if (f.size <= 0 || start < 0 || from < start || last < from || last >= f.size) return no(out, "what?")
        val s = shares.getOrPut("$who $i") { Share(Hub.Xfer(f.name, f.size, who, false).also { x -> x.src = f.uri; x.mime = f.mime; x.all = true; Hub.xfers += x }) }; val x = s.x
        val pfd = c.contentResolver.openFileDescriptor(f.uri, "r") ?: return no(out, "gone")
        val l = Live(k, x); synchronized(s) { s.open++; if (x.state == "fail") x.state = "go" }; live += l; var fine = false; var sent = 0L
        try { pfd.use { FileInputStream(it.fileDescriptor).use { fin ->
            if (!Lanes.seeks(it)) { synchronized(s) { if (x.done == 0L) { Hub.xfers -= x; shares.remove("$who $i") } }; fine = true; text(out, 409, "text/plain", "whole only", keep = true); return true }
            fin.channel.position(from)
            out.write("HTTP/1.1 206 Partial Content\r\nContent-Type: ${f.mime}\r\nContent-Length: ${last - from + 1}\r\nContent-Range: bytes $from-$last/${f.size}\r\n\r\n".toByteArray())
            val buf = ByteArray(256 * 1024); var pos = from
            while (pos <= last) { val r = fin.read(buf, 0, minOf(buf.size.toLong(), last + 1 - pos).toInt()); if (r < 0) throw java.io.IOException("shorter than it was")
                out.write(buf, 0, r); pos += r; sent += r; if (s.count(start, pos - start) && x.state == "go") { x.state = "ok"; Hub.broke(); if (Hub.mode == "drop") Shelf.sent(c, f, who) }; Hub.changed() } } }
            out.flush(); fine = true }
        finally { live -= l; synchronized(s) { s.open--; if (!fine && s.open == 0 && x.state == "go") { x.state = "fail"; Hub.broke() } }; Stats.moved(c, sent); Hub.changed() }
        return true
    }

    /** the sender gave up on one of its files */
    private fun letGo(out: OutputStream, path: String) { val r = path.removePrefix("/up/"); r.substringAfter('/').toIntOrNull()?.let { Hub.offers[r.substringBefore('/')]?.sinks?.get(it)?.drop() }; text(out, 200, "text/plain", "ok") }
    /** one piece of a big file, "where it starts/size of the whole" */
    private fun pieceIn(out: OutputStream, inp: InputStream, o: Hub.Offer, i: Int, name: String, size: Long, len: Long, spec: String): Boolean {
        val m = Regex("(\\d{1,15})/(\\d{1,15})").matchEntire(spec) ?: return no(out, "what?"); val from = m.groupValues[1].toLong()
        if (len < 1 || size != m.groupValues[2].toLong() || from + len > size) return no(out, "what?")
        fun full(): Boolean { o.full = true; text(out, 507, "text/plain", "no space"); return false }
        val s = synchronized(o.sinks) { o.sinks[i] ?: run {
            if (!Saver.fits(c, size)) { Hub.xfers += Hub.Xfer(name, size, o.from, true).apply { full = true; state = "fail" }; synchronized(o) { o.ended++ }; return full() }
            val x = Hub.Xfer(name, size, o.from, true)
            Sink(c, x, name, "OWO DROP", { o.state == "yes" }) { ok -> synchronized(o) { o.ended++; o.at = System.currentTimeMillis() }; if (ok) onLanded(x) }.also { o.sinks[i] = it; Hub.xfers += x; Hub.changed() } } }
        if (s.over) { text(out, if (s.x.full) 507 else 410, "text/plain", "over"); return false }
        val buf = ByteArray(256 * 1024); var n = 0L; var fine = false
        try { while (n < len) { val r = inp.read(buf, 0, minOf(buf.size.toLong(), len - n).toInt()); if (r < 0) break; s.write(buf, r, from + n); n += r }
            fine = n == len && s.done(from, len) }
        finally { if (!fine) { if (!s.over) s.x.add(-n); if (s.x.full) { o.full = true; s.drop() } } }      // it comes again, whole
        if (fine) text(out, 200, "text/plain", "ok", keep = true) else text(out, if (o.full) 507 else 500, "text/plain", "again")
        return fine
    }

    private fun pump(fin: InputStream, out: OutputStream, x: Hub.Xfer?, limit: Long = Long.MAX_VALUE, halt: () -> Boolean = { false }): Long {
        val buf = ByteArray(256 * 1024); var n = 0L
        while (n < limit) {
            if (halt()) break
            val r = fin.read(buf, 0, minOf(buf.size.toLong(), limit - n).toInt()); if (r < 0) break
            out.write(buf, 0, r); n += r
            if (x != null) { x.add(r.toLong()); Hub.changed() }
        }
        return n
    }

    private fun thumb(out: OutputStream, item: Hub.Item?) {
        val it = item ?: return text(out, 404, "text/plain", "gone")
        val bmp = Thumbs.local(c, it.uri, it.mime) ?: return text(out, 404, "text/plain", "no preview")
        val b = ByteArrayOutputStream().also { s -> bmp.compress(Bitmap.CompressFormat.JPEG, 78, s) }.toByteArray()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${b.size}\r\nCache-Control: max-age=600\r\nConnection: close\r\n\r\n".toByteArray()); out.write(b); out.flush()
    }

    private fun zip(out: OutputStream, who: String, list: List<Hub.Item>, fname: String) {
        if (list.isEmpty()) return text(out, 404, "text/plain", "nothing to zip")
        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Disposition: attachment; filename=\"${fname.replace("\"", "")}\"\r\nConnection: close\r\n\r\n".toByteArray())
        val x = Hub.Xfer("All ${list.size} files (zip)", list.sumOf { it.size.coerceAtLeast(0) }, who, false).also { Hub.xfers += it }
        val z = ZipOutputStream(out).apply { setLevel(0) }
        val used = HashSet<String>()
        try {
            for (it in list) {
                var n = it.name; var k = 2
                while (!used.add(n)) { n = it.name.substringBeforeLast('.') + " ($k)" + (if (it.name.contains('.')) "." + it.name.substringAfterLast('.') else ""); k++ }
                z.putNextEntry(ZipEntry(n))
                c.contentResolver.openInputStream(it.uri)?.use { s -> pump(s, z, x) }
                z.closeEntry()
            }
            z.finish(); out.flush(); x.state = "ok"
            if (Hub.mode == "drop") list.forEach { Shelf.sent(c, it, who) }
        } catch (e: Exception) { x.state = "fail" } finally { Stats.moved(c, x.done); Hub.changed() }
    }

    private fun apk(out: OutputStream) {
        val f = java.io.File(c.applicationInfo.sourceDir)
        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\nContent-Length: ${f.length()}\r\nContent-Disposition: attachment; filename=\"OWO-DROP.apk\"\r\nConnection: close\r\n\r\n".toByteArray())
        f.inputStream().use { pump(it, out, null) }; out.flush()
    }

    /** OWO DROP for PC, straight from this phone (no internet needed) */
    private fun pc(out: OutputStream, kind: String) {
        val (i, len, name) = PcKit.open(c, kind) ?: return text(out, 404, "text/plain", "not on this phone")
        val type = if (kind == "exe") "application/vnd.microsoft.portable-executable" else "application/vnd.debian.binary-package"
        out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: $len\r\nContent-Disposition: attachment; filename=\"$name\"\r\nConnection: close\r\n\r\n".toByteArray())
        i.use { pump(it, out, null) }; out.flush()
    }

    /** their person picked more while the drop flies: same drop, same yes. Only while it really is flying */
    private fun more(out: OutputStream, inp: InputStream, hdr: Map<String, String>, id: String) {
        val o = Hub.offers[id]; val len = hdr["content-length"]?.toIntOrNull()?.takeIf { it in 1..200_000 }
        if (o == null || len == null) return text(out, 404, "text/plain", "no such offer")
        val body = ByteArray(len); var got = 0
        while (got < len) { val r = inp.read(body, got, len - got); if (r < 0) break; got += r }
        val new = try { JSONObject(String(body, 0, got)).getJSONArray("files").let { a -> (0 until minOf(a.length(), 2000)).map { i -> a.getJSONObject(i).let { f -> Saver.clean(f.optString("name", "file")) to f.optLong("size", -1) } } } } catch (_: Exception) { emptyList() }
        val first = synchronized(o) { val quiet = System.currentTimeMillis() - o.at
            if (new.isEmpty() || o.state != "yes" || o.over || o.text.isNotEmpty() || o.files.size + new.size > 5000 || quiet > (if (o.ended < o.files.size) 60_000 else 5_000)) null
            else o.files.size.also { o.files = o.files + new; o.at = System.currentTimeMillis() } } ?: return text(out, 410, "text/plain", "over")
        Hub.changed(); text(out, 200, "application/json", JSONObject().put("first", first).toString())
    }
    private fun offer(out: OutputStream, inp: InputStream, hdr: Map<String, String>, who: String) {
        val len = hdr["content-length"]?.toIntOrNull()?.takeIf { it in 1..200_000 } ?: return text(out, 411, "text/plain", "length needed")
        val body = ByteArray(len); var got = 0
        while (got < len) { val r = inp.read(body, got, len - got); if (r < 0) break; got += r }
        val j = try { JSONObject(String(body, 0, got)) } catch (_: Exception) { return text(out, 400, "text/plain", "bad offer") }
        val arr = j.optJSONArray("files") ?: org.json.JSONArray()
        val files = (0 until minOf(arr.length(), 2000)).map { arr.getJSONObject(it).let { f -> Saver.clean(f.optString("name", "file")) to f.optLong("size", -1) } }
        val note = j.optString("text").take(100_000).trim()              // a note (text or a link) instead of files
        if (files.isEmpty() && note.isEmpty()) return text(out, 400, "text/plain", "no files")
        val from = j.optString("from").take(30).ifBlank { who }
        val o = Hub.Offer(java.util.UUID.randomUUID().toString().take(12), from, files, if (files.isEmpty()) note else "").apply { lan = inbox; hop = inbox && j.optBoolean("hop") && total >= Hop.MIN && Hop.can(c); if (hop) roadIn = Long.MAX_VALUE }
        if (Hub.mode == "party" && !inbox && o.text.isEmpty()) { o.at = System.currentTimeMillis(); o.state = "yes" }           // at a party, joining with the code is the invitation: pics go straight into the album
        Hub.offers[o.id] = o; Hub.changed(); if (o.state == "wait") onOffer(o)
        text(out, 200, "application/json", JSONObject().put("id", o.id).put("lanes", if (Hub.mode == "party" && !inbox) 1 else Lanes.N).put("more", true).toString())
    }

    private fun upload(out: OutputStream, inp: InputStream, rest: String, hdr: Map<String, String>): Boolean {
        val o = Hub.offers[rest.substringBefore('/')] ?: return no(out, "no such offer")
        if (o.state != "yes") { text(out, 403, "text/plain", "not accepted"); return false }
        o.at = System.currentTimeMillis()
        val (name, size) = o.files.getOrNull(rest.substringAfter('/').toIntOrNull() ?: -1) ?: return no(out, "no such file")
        val len = hdr["content-length"]?.toLongOrNull() ?: run { text(out, 411, "text/plain", "length needed"); return false }
        if (hdr["expect"]?.equals("100-continue", true) == true) { out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); out.flush() }
        hdr["x-owo-piece"]?.let { return pieceIn(out, inp, o, rest.substringAfter('/').toInt(), name, size, len, it) }
        val x = Hub.Xfer(name, if (size >= 0) size else len, o.from, true).also { Hub.xfers += it; Hub.changed() }
        try { receive(out, inp, o, x, name, len, hdr["x-owo-keep"] != null) } finally { synchronized(o) { o.ended++; o.at = System.currentTimeMillis() }; Hub.changed() }      // counted however it ends
        return x.state == "ok" && hdr["x-owo-keep"] != null
    }
    private fun receive(out: OutputStream, inp: InputStream, o: Hub.Offer, x: Hub.Xfer, name: String, len: Long, keep: Boolean) {
        val party = Hub.mode == "party" && !inbox
        if (!Saver.fits(c, len)) { x.full = true; o.full = true; x.state = "fail"; return text(out, 507, "text/plain", "no space") }
        val (u, os, mime) = try { Saver.split(name, if (party) "OWO DROP/" + Saver.clean(Hub.partyName.ifBlank { "Party" }) else "OWO DROP").let { (dir, base) -> Saver.open(c, base, null, dir) } } catch (e: Exception) { x.state = "fail"; Hub.changed(); return text(out, 507, "text/plain", "storage said no") }
        x.mime = mime
        val n = try { os.use { pump(inp, it, x, len) { o.state != "yes" } } } catch (_: Exception) { -1L }
        if (n == len) { Saver.finish(c, u); x.uri = u; x.mime = mime; x.state = "ok"; Shelf.add(c, x); if (party) Hub.addPic(name, n, mime, o.from, u) else onLanded(x); text(out, 200, "text/plain", "ok", keep = keep) }
        else { Saver.drop(c, u); x.full = o.state == "yes" && !Saver.fits(c, len); if (x.full) o.full = true; x.state = "fail"; try { text(out, 500, "text/plain", "short") } catch (_: Exception) {} }
    }

    private fun text(out: OutputStream, code: Int, type: String, body: String, extra: String = "", keep: Boolean = false) {
        val b = body.toByteArray()
        out.write("HTTP/1.1 $code X\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\n$extra${if (keep) "" else "Connection: close\r\n"}\r\n".toByteArray()); out.write(b); out.flush()
    }

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        try {
            while (true) { val b = i.read(); if (b < 0) { if (sb.isEmpty()) return null else break }
                if (b == '\n'.code) break; sb.append(b.toChar()); if (sb.length > 8192) return null }
        } catch (_: SocketTimeoutException) { return null }
        return sb.toString().trimEnd('\r')
    }
}
