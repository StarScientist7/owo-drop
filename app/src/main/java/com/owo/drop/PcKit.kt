package com.owo.drop

// DROP FOR PC, FROM THE PHONE (STAR, 2026-12-23: "we are in an offline world"). A laptop with no app and no internet
// types the phone's address once, gets OWO DROP for PC from the phone itself, and after that finds phones by itself.
// Linux .deb ships inside the app (~330 KB). The Windows setup (~12 MB) is too big to ship: the phone keeps a copy,
// fetched quietly only on an unmetered connection, once a week at most.
import android.content.Context
import android.net.ConnectivityManager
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

    /** refresh the Windows copy: unmetered network only (data costs money), at most weekly, never during a drop */
    fun refresh(c: Context) {
        val app = c.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (cm.activeNetwork == null || cm.isActiveNetworkMetered || Hub.mode != "") return
        val f = exe(app); val p = app.getSharedPreferences("pckit", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - p.getLong("tried", 0) < 7 * 86_400_000L) return
        p.edit().putLong("tried", System.currentTimeMillis()).apply()
        thread {
            try {
                val h = URL(EXE_URL).openConnection() as HttpURLConnection
                h.connectTimeout = 15_000; h.readTimeout = 30_000; h.instanceFollowRedirects = true
                if (h.responseCode != 200) { h.disconnect(); return@thread }
                val len = h.contentLengthLong
                if (f.exists() && f.length() == len) { h.disconnect(); return@thread }        // already the newest
                f.parentFile?.mkdirs(); val part = File(f.path + ".part")
                h.inputStream.use { i -> part.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
                if (len <= 0 || part.length() == len) part.renameTo(f) else part.delete()
            } catch (_: Exception) {}
        }
    }
}
