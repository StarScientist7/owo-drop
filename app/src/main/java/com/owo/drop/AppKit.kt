package com.owo.drop

// SHARE AN APP (STAR, 2026-12-23: "the sharing app feature is where i was headed"). Offline, like Xender/SHAREit.
// SENDING: any app on the home screen (no "see all apps" permission: a launcher <queries> is enough). Most Play apps come in
// parts (base + splits); each part goes as its own file: "WhatsApp.apk", "WhatsApp+config.arm64_v8a.apk" ...
// CATCHING: DROP groups the parts by name and installs them together through Android's own installer (it asks first).
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import java.io.File

object AppKit {
    const val APK = "application/vnd.android.package-archive"
    class App(val pkg: String, val name: String, val files: List<File>, val owo: Boolean) {
        val size get() = files.sumOf { it.length() }
        val parts get() = files.size
    }

    /** apps a person could share: on the home screen, installed by the person (system apps only if updated). OWO apps first */
    fun list(c: Context): List<App> {
        val pm = c.packageManager
        val ris = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        return ris.parallelStream().map { one(it, pm) }.toArray().mapNotNull { it as App? }       // names come out of each app's own files: slow one by one
            .distinctBy { it.pkg }.sortedWith(compareBy<App>({ it.pkg != c.packageName }, { !it.owo }, { it.name.lowercase() }))
    }
    private fun one(ri: android.content.pm.ResolveInfo, pm: android.content.pm.PackageManager): App? {
            val ai = ri.activityInfo?.applicationInfo ?: return null
            val sys = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0 && ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
            if (sys) return null
            val files = listOf(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            val fs = files.map { File(it) }.filter { it.canRead() }
            if (fs.isEmpty()) return null
            return App(ai.packageName, ai.loadLabel(pm).toString().trim(), fs, ai.packageName.startsWith("com.owo."))
    }
    fun icon(c: Context, pkg: String): Drawable? = try { c.packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }

    /** the files to send, each with its own clear name (registered so every way of sending names them the same) */
    fun items(a: App): List<Uri> {
        val base = a.name.replace(Regex("[\\\\/:*?\"<>|+]"), " ").trim().ifBlank { a.pkg }
        return a.files.mapIndexed { i, f ->
            val n = if (i == 0) "$base.apk" else "$base+${f.nameWithoutExtension.removePrefix("split_")}.apk"
            Uri.fromFile(f).also { Hub.named[it] = n to APK }
        }
    }

    /** caught files that are apps, grouped: app name -> its parts (base first) */
    fun groups(xs: List<Hub.Xfer>): Map<String, List<Hub.Xfer>> =
        xs.filter { it.incoming && it.state == "ok" && it.uri != null && it.name.endsWith(".apk", true) }
            .groupBy { it.name.removeSuffix(".apk").removeSuffix(".APK").substringBefore('+') }
            .mapValues { (_, v) -> v.sortedBy { it.name.contains('+') } }

    private var waiting: List<Hub.Xfer>? = null
    /** a move brings many apps: install them one after another (each one still asks) */
    private val queue = ArrayDeque<List<Hub.Xfer>>()
    @Volatile private var home: java.lang.ref.WeakReference<Activity>? = null
    fun installAll(a: Activity, groups: Collection<List<Hub.Xfer>>) { queue.clear(); queue.addAll(groups); home = java.lang.ref.WeakReference(a); next() }
    fun next() { val a = home?.get() ?: return; val g = queue.removeFirstOrNull() ?: return; a.runOnUiThread { install(a, g) } }
    val left get() = queue.size
    /** installs one app's parts in one go. Android shows its own "Install?" screen first */
    fun install(a: Activity, parts: List<Hub.Xfer>) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            waiting = parts
            Toast.makeText(a, "Allow OWO DROP to install apps, then come back", Toast.LENGTH_LONG).show()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))); return
        }
        try {
            val pi = a.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            val id = pi.createSession(params)
            pi.openSession(id).use { s ->
                parts.forEachIndexed { i, x ->
                    a.contentResolver.openInputStream(x.uri!!)!!.use { inp -> s.openWrite("part$i.apk", 0, if (x.size > 0) x.size else -1).use { out -> inp.copyTo(out, 64 * 1024); s.fsync(out) } }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                s.commit(PendingIntent.getBroadcast(a, id, Intent(a, AppInstallReceiver::class.java), flags).intentSender)
            }
        } catch (e: Exception) { Toast.makeText(a, "Couldn't open that app: some parts may be missing. Ask them to send it again.", Toast.LENGTH_LONG).show() }
    }
    /** call from onResume: carries on after "install unknown apps" was allowed */
    fun resume(a: Activity) { val w = waiting ?: return; if (a.packageManager.canRequestPackageInstalls()) { waiting = null; install(a, w) } }
}

class AppInstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> { Toast.makeText(c, if (AppKit.left > 0) "Installed ✓ ${AppKit.left} to go" else "Installed ✓ Find it on your home screen.", Toast.LENGTH_LONG).show(); AppKit.next() }
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppKit.next()
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> Toast.makeText(c, "This app doesn't fit this phone (too old, or made for another kind of phone).", Toast.LENGTH_LONG).show()
            PackageInstaller.STATUS_FAILURE_CONFLICT -> Toast.makeText(c, "A different copy of this app is already here. Uninstall it first, then try again.", Toast.LENGTH_LONG).show()
            else -> { Toast.makeText(c, "Didn't install: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled"}", Toast.LENGTH_LONG).show(); AppKit.next() }
        }
        if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99).let { it == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE || it == PackageInstaller.STATUS_FAILURE_CONFLICT }) AppKit.next()
    }
}
