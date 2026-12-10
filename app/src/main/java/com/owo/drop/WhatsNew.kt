package com.owo.drop

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "1.0.3"
    val ITEMS: List<Pair<String, String>> = listOf(
        "Joins more patiently" to "Some phones take a few seconds to settle on a drop's Wi-Fi. OWO now waits up to 15 seconds instead of giving up.",
        "Replies from STAR" to "Write to STAR from Support & feedback and the reply now waits for you until you tap Thanks.")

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
