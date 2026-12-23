package com.owo.drop

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "1.4.0"
    val ITEMS: List<Pair<String, String>> = listOf(
        "Apps, Music, Folders and more" to "One picker with tabs. Share apps too: they install on the other phone.",
        "New phone? Move in" to "Move apps, music, photos and files to your new phone. No data, no cable.",
        "Phones nearby, no code" to "Phones with DROP open just show up. Tap one to send.",
        "Caught shelf" to "Everything you received, sorted by who sent it. Search it, open it, pass it on.",
        "Simpler screens" to "One code to scan. Everything else hides behind one button. Fewer taps, more drops.")

    private fun p(c: Context) = c.getSharedPreferences("whatsnew", Context.MODE_PRIVATE)
    private fun ver(c: Context) = (c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "").removeSuffix("-test")
    /** fresh install: these notes are old news */
    fun mark(c: Context) { p(c).edit().putString("seen", ver(c)).apply() }
    /** true once per new version, if there are notes for it (test copies always have them) */
    fun due(c: Context): Boolean {
        val v = ver(c)
        if (p(c).getString("seen", null) == v) return false
        mark(c)
        val debug = c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return (ITEMS.isNotEmpty() && (v == FOR || debug)).also { if (it) shownNow = true }
    }
    /** What's new was shown in this run: other nudges (tips) wait for another day */
    @Volatile var shownNow = false
}
