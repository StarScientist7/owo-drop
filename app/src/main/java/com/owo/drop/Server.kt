package com.owo.drop

// The tiny web server on the drop network. It listens ONLY on the drop network (never on your home or
// college Wi-Fi), and nothing lands on this phone without a "yes" on the screen.
//   GET  /               the page iPhones and laptops see
//   GET  /api/info       who is dropping what (JSON), used by other OWO DROP phones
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

class Server(private val c: Context, private val onOffer: (Hub.Offer) -> Unit, private val onLanded: (Hub.Xfer) -> Unit, private val key: String? = null, private val inbox: Boolean = false) {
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
        live.forEach { l -> if (l.x.done != l.done) { l.done = l.x.done; l.at = now } else if (now - l.at > 15_000) { live -= l; thread { hang(l.k) } } } }

    fun describe(uris: List<android.net.Uri>): List<Hub.Item> = describe0(uris).map { i -> Hub.paths[i.uri]?.let { Hub.Item(i.uri, it, i.size, i.mime) } ?: i }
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
        val line = readLine(inp) ?: return
        val hdr = HashMap<String, String>()
        while (true) { val h = readLine(inp) ?: return; if (h.isEmpty()) break
            val i = h.indexOf(':'); if (i > 0) hdr[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim() }
        val parts = line.split(' ')
        val method = parts.getOrElse(0) { "" }; val path = parts.getOrElse(1) { "/" }.substringBefore('?')
        val out = k.getOutputStream()
        // Same Wi-Fi mode: anyone on this Wi-Fi could knock, so only the browser that opened the full link (with its key) gets in
        var cookie = ""
        if (key != null) {
            val qk = parts.getOrElse(1) { "" }.substringAfter('?', "").split('&').firstOrNull { it.startsWith("k=") }?.removePrefix("k=")
            val ck = (hdr["cookie"] ?: "").split(';').map { it.trim() }.firstOrNull { it.startsWith("owo=") }?.removePrefix("owo=")
            if (qk != key && ck != key) return text(out, 403, "text/html; charset=utf-8", "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><body style='font:18px sans-serif;padding:24px;color:#1d2b53'>Almost! Type the <b>whole</b> link shown on the phone, including the part after the <b>?</b>")
            if (qk == key) cookie = "Set-Cookie: owo=$key; Path=/; SameSite=Strict\r\n"
        }
        val who = whoIs(hdr["user-agent"] ?: "", k.inetAddress.hostAddress ?: "")
        if (inbox) {   // DROP for PC: computers may only ask to send (the person still says yes); nothing here can be read
            val from = Lan.pcs[k.inetAddress.hostAddress ?: ""]?.name ?: who
            return when {
                method == "GET" && path == "/api/info" -> text(out, 200, "application/json", JSONObject().put("app", "owo-drop").put("v", 1).put("kind", "phone").put("name", NetUtil.deviceName(c)).put("mode", "inbox").toString())
                method == "POST" && path == "/api/offer" -> offer(out, inp, hdr, from)
                method == "GET" && path.startsWith("/api/offer/") -> { val o = Hub.offers[path.removePrefix("/api/offer/")]; o?.seen = System.currentTimeMillis(); text(out, if (o == null) 404 else 200, "application/json", JSONObject().put("full", o?.full == true).put("state", o?.state ?: "gone").toString()) }
                method == "PUT" && path.startsWith("/up/") -> upload(out, inp, path.removePrefix("/up/"), hdr)
                else -> text(out, 404, "text/plain", "not here")
            }
        }
        if (Hub.mode == "party") k.inetAddress.hostAddress?.let { ip -> Hub.peers[ip] = (Hub.peers[ip]?.first?.takeIf { n -> n != who } ?: who) to System.currentTimeMillis() }
        when {
            method == "GET" && path == "/" -> text(out, 200, "text/html; charset=utf-8", Page.html, cookie)
            method == "GET" && path == "/api/info" -> text(out, 200, "application/json", info().toString())
            method == "GET" && path.startsWith("/f/") -> file(out, Hub.items.getOrNull(path.removePrefix("/f/").toIntOrNull() ?: -1), hdr["range"], who, k.takeIf { hdr["user-agent"]?.startsWith("OWO-DROP") == true })
            method == "GET" && path.startsWith("/t/") -> thumb(out, Hub.items.getOrNull(path.removePrefix("/t/").toIntOrNull() ?: -1))
            method == "GET" && path.startsWith("/a/") -> file(out, pic(path.removePrefix("/a/")), hdr["range"], who)
            method == "GET" && path.startsWith("/at/") -> thumb(out, pic(path.removePrefix("/at/")))
            method == "GET" && path == "/album.zip" -> zip(out, who, Hub.album.mapNotNull { p -> p.uri?.let { Hub.Item(it, p.name, p.size, p.mime) } }, "${Hub.partyName.ifBlank { "Party" }}.zip")
            method == "GET" && path == "/all.zip" -> zip(out, who, Hub.items, "OWO DROP.zip")
            method == "GET" && path == "/owo-drop.apk" -> apk(out)
            method == "GET" && path == "/owo-drop-pc.deb" -> pc(out, "deb")
            method == "GET" && path == "/owo-drop-pc-setup.exe" -> pc(out, "exe")
            method == "POST" && path == "/api/offer" -> offer(out, inp, hdr, who)
            method == "GET" && path.startsWith("/api/offer/") -> {
                val o = Hub.offers[path.removePrefix("/api/offer/")] ?: return text(out, 404, "application/json", "{\"state\":\"gone\"}")
                o.seen = System.currentTimeMillis()
                text(out, 200, "application/json", JSONObject().put("state", o.state).put("full", o.full).toString())
            }
            method == "PUT" && path.startsWith("/up/") -> upload(out, inp, path.removePrefix("/up/"), hdr)
            else -> text(out, 404, "text/plain", "not here")
        }
    }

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
        .put("mode", Hub.mode)
        .put("move", Mover.moving)                          // "New phone? Move in": the catcher says welcome
        .put("pc", JSONArray(PcKit.kinds(c)))                // what OWO DROP for PC copies this phone can hand out
        .put("files", JSONArray().apply { Hub.items.forEach { put(JSONObject().put("name", it.name).put("size", it.size).put("mime", it.mime)) } })
        .apply { if (Hub.mode == "party") {
            put("party", Hub.partyName); put("friends", Hub.friendsIn())
            put("album", JSONArray().apply { val host = NetUtil.deviceName(c)   // the host's own pics are "You" only on the host
                Hub.album.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("size", it.size).put("mime", it.mime).put("from", if (it.from == "You") host else it.from)) } })
        } }

    private fun file(out: OutputStream, item: Hub.Item?, range: String?, who: String, k: Socket? = null) {
        val f = item ?: return text(out, 404, "text/plain", "gone")
        val rm = range?.let { Regex("bytes=(\\d+)-(\\d*)").find(it) }
        val from = rm?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val until = rm?.groupValues?.get(2)?.toLongOrNull()          // asked for a slice (Safari previews do this)
        val pfd = c.contentResolver.openFileDescriptor(f.uri, "r") ?: return text(out, 404, "text/plain", "gone")
        pfd.use {
            val size = if (f.size >= 0) f.size else pfd.statSize
            val fin = FileInputStream(pfd.fileDescriptor)
            if (from > 0) fin.channel.position(from)
            val head = StringBuilder(if (rm != null && size >= 0) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            head.append("Content-Type: ${f.mime}\r\nAccept-Ranges: bytes\r\n")
            val last = if (size >= 0) minOf(until ?: (size - 1), size - 1) else -1L
            if (size >= 0) { head.append("Content-Length: ${last - from + 1}\r\n"); if (rm != null) head.append("Content-Range: bytes $from-$last/$size\r\n") }
            head.append("Content-Disposition: attachment; filename=\"${f.name.replace("\"", "")}\"; filename*=UTF-8''${java.net.URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")}\r\n")
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray())
            val x = Hub.Xfer(f.name, size, who, false).also { x -> x.done = from; Hub.xfers += x; Hub.changed() }
            val l = k?.let { Live(it, x) }?.also { live += it }
            try { pump(fin, out, x, if (size >= 0) last - from + 1 else Long.MAX_VALUE); out.flush(); x.state = "ok"; Hub.broke()
                if (Hub.mode == "drop" && (size < 0 || last == size - 1)) Shelf.sent(c, f, who) }        // the last piece went: the whole file is theirs catch (e: Exception) { x.state = "fail"; Hub.broke(); throw e }
            finally { if (l != null) live -= l; Stats.moved(c, x.done - from); Hub.changed() }   // what we send counts as data saved too
        }
    }

    private fun pump(fin: InputStream, out: OutputStream, x: Hub.Xfer?, limit: Long = Long.MAX_VALUE, halt: () -> Boolean = { false }): Long {
        val buf = ByteArray(256 * 1024); var n = 0L
        while (n < limit) {
            if (halt()) break
            val r = fin.read(buf, 0, minOf(buf.size.toLong(), limit - n).toInt()); if (r < 0) break
            out.write(buf, 0, r); n += r
            if (x != null) { x.done += r; Hub.changed() }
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
        val o = Hub.Offer(java.util.UUID.randomUUID().toString().take(12), from, files, if (files.isEmpty()) note else "").apply { lan = inbox }
        if (Hub.mode == "party" && !inbox && o.text.isEmpty()) o.state = "yes"           // at a party, joining with the code is the invitation: pics go straight into the album
        Hub.offers[o.id] = o; Hub.changed(); if (o.state == "wait") onOffer(o)
        text(out, 200, "application/json", JSONObject().put("id", o.id).toString())
    }

    private fun upload(out: OutputStream, inp: InputStream, rest: String, hdr: Map<String, String>) {
        val o = Hub.offers[rest.substringBefore('/')] ?: return text(out, 404, "text/plain", "no such offer")
        if (o.state != "yes") return text(out, 403, "text/plain", "not accepted")
        val (name, size) = o.files.getOrNull(rest.substringAfter('/').toIntOrNull() ?: -1) ?: return text(out, 404, "text/plain", "no such file")
        val len = hdr["content-length"]?.toLongOrNull() ?: return text(out, 411, "text/plain", "length needed")
        if (hdr["expect"]?.equals("100-continue", true) == true) { out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); out.flush() }
        val x = Hub.Xfer(name, if (size >= 0) size else len, o.from, true).also { Hub.xfers += it; Hub.changed() }
        try { receive(out, inp, o, x, name, len) } finally { synchronized(o) { o.ended++ }; Hub.changed() }      // counted however it ends
    }
    private fun receive(out: OutputStream, inp: InputStream, o: Hub.Offer, x: Hub.Xfer, name: String, len: Long) {
        val party = Hub.mode == "party" && !inbox
        if (!Saver.fits(c, len)) { x.full = true; o.full = true; x.state = "fail"; return text(out, 507, "text/plain", "no space") }
        val (u, os, mime) = try { Saver.split(name, if (party) "OWO DROP/" + Saver.clean(Hub.partyName.ifBlank { "Party" }) else "OWO DROP").let { (dir, base) -> Saver.open(c, base, null, dir) } } catch (e: Exception) { x.state = "fail"; Hub.changed(); return text(out, 507, "text/plain", "storage said no") }
        x.mime = mime
        val n = try { os.use { pump(inp, it, x, len) { o.state != "yes" } } } catch (_: Exception) { -1L }
        if (n == len) { Saver.finish(c, u); x.uri = u; x.mime = mime; x.state = "ok"; Shelf.add(c, x); if (party) Hub.addPic(name, n, mime, o.from, u) else onLanded(x); text(out, 200, "text/plain", "ok") }
        else { Saver.drop(c, u); x.full = o.state == "yes" && !Saver.fits(c, len); if (x.full) o.full = true; x.state = "fail"; try { text(out, 500, "text/plain", "short") } catch (_: Exception) {} }
    }

    private fun text(out: OutputStream, code: Int, type: String, body: String, extra: String = "") {
        val b = body.toByteArray()
        out.write("HTTP/1.1 $code X\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\n${extra}Connection: close\r\n\r\n".toByteArray()); out.write(b); out.flush()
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
