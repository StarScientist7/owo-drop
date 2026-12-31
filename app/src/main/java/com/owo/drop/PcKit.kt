package com.owo.drop

// DROP FOR PC, FROM THE PHONE (STAR, 2026-12-23: "we are in an offline world"). A laptop with no app and no internet
// types the phone's address once, gets OWO DROP for PC from the phone itself, and after that finds phones by itself.
// Linux .deb ships inside the app (~350 KB). The Windows setup (~17 MB) is too big to ship: the phone keeps a copy,
// fetched quietly only on an unmetered connection, or when the person taps the line that says it is missing.
import android.content.Context
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object PcKit {
    private const val EXE_URL = "https://github.com/StarScientist7/owo-drop-pc/releases/latest/download/owo-drop-pc-setup.exe"
    private fun exe(c: Context) = File(c.filesDir, "pc/owo-drop-pc-setup.exe")
    fun hasDeb(c: Context) = try { c.assets.open("pc/owo-drop-pc.deb").close(); true } catch (_: Exception) { false }
    fun hasExe(c: Context) = exe(c).let { it.exists() && it.length() > 1_000_000 }
    fun kinds(c: Context) = listOfNotNull(if (hasExe(c)) "exe" else null, if (hasDeb(c)) "deb" else null)

    /** (stream, size, file name) for a laptop's download */
    fun open(c: Context, kind: String): Triple<InputStream, Long, String>? = try {
        when (kind) {
            "deb" -> c.assets.openFd("pc/owo-drop-pc.deb").let { fd -> Triple(fd.createInputStream(), fd.length, "owo-drop-pc.deb") }
            "exe" -> exe(c).takeIf { hasExe(c) }?.let { Triple(it.inputStream(), it.length(), "owo-drop-pc-setup.exe") }
            else -> null
        }
    } catch (_: Exception) { null }

    private const val EXE_MB = 17                       // shown before anyone spends data on it
    var url = EXE_URL                                   // test copies point it at the laptop
    @Volatile private var getting = false
    @Volatile private var pct = 0
    @Volatile private var trouble = ""                  // why the last tap didn't work

    /** one line for the screen, and whether tapping it does something */
    fun line(c: Context): Pair<String, Boolean> = when {
        getting && !hasExe(c) -> "OWO DROP for Windows: getting it… $pct%" to false
        hasExe(c) -> "OWO DROP for Windows: ready to hand out ✓" to false
        trouble.isNotEmpty() -> "$trouble Tap to try again ›" to true
        else -> "OWO DROP for Windows: get it now, $EXE_MB MB ›" to true
    }

    /** Keep the Windows copy fresh. Quietly: unmetered network only (data costs money), never during a drop, weekly once
     *  it is here; a failed try is repeated the next time DROP opens. [asked] = the person tapped "get it now". */
    fun refresh(c: Context, asked: Boolean = false) {
        val app = c.applicationContext
        if (getting) return
        if (!Updater.online(app)) { if (asked) trouble = "No internet right now."; return }
        val p = app.getSharedPreferences("pckit", Context.MODE_PRIVATE)
        if (!asked && (Updater.metered(app) || Hub.mode != "" || hasExe(app) && System.currentTimeMillis() - p.getLong("checked", 0) < 7 * 86_400_000L)) return
        getting = true; pct = 0; trouble = ""
        thread {
            try { fetch(exe(app), p); p.edit().putLong("checked", System.currentTimeMillis()).apply() }
            catch (e: Exception) { if (asked) trouble = if (e is NoRoom) "Not enough room on this phone." else "It didn't arrive." }
            finally { getting = false }
        }
    }
    private class NoRoom : java.io.IOException()

    /** a cut-off download goes on where it stopped, unless a newer version came out meanwhile (If-Range) */
    private fun fetch(f: File, p: android.content.SharedPreferences) {
        f.parentFile?.mkdirs(); val part = File(f.path + ".part")
        val had = part.length(); val tag = p.getString("tag", "") ?: ""
        val h = URL(url).openConnection() as HttpURLConnection
        try {
            h.connectTimeout = 15_000; h.readTimeout = 30_000; h.instanceFollowRedirects = true
            h.setRequestProperty("Accept-Encoding", "identity")
            if (had > 0 && tag.isNotEmpty()) { h.setRequestProperty("Range", "bytes=$had-"); h.setRequestProperty("If-Range", tag) }
            val code = h.responseCode; val more = code == 206
            if (code == 416) part.delete()
            if (code != 200 && !more) throw java.io.IOException("answered $code")
            val len = h.contentLengthLong + if (more) had else 0
            if (len < 1_000_000) throw java.io.IOException("no size")
            if (!more && f.length() == len) return                                   // already the newest
            if ((f.parentFile?.usableSpace ?: 0) < len + 50_000_000) throw NoRoom()    // never fill somebody's phone for this
            p.edit().putString("tag", h.getHeaderField("ETag") ?: "").commit()   // on disk before the first byte
            var got = if (more) had else 0L
            h.inputStream.use { i -> java.io.FileOutputStream(part, more).use { o ->
                val b = ByteArray(64 * 1024)
                while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); got += n; pct = (got * 100 / len).toInt() } } }
            if (part.length() > len) part.delete()
            if (part.length() != len || !part.renameTo(f)) throw java.io.IOException("cut off")
        } finally { h.disconnect() }
    }
}
