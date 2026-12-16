package com.owo.drop

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "1.3"
    val ITEMS: List<Pair<String, String>> = listOf(
        "Pick your folder" to "Choose where caught files land, in i. Downloads, Documents, wherever you like.",
        "Send a note" to "Drop a link, a number or a shopping list. It pops up on their screen, ready to copy.",
        "Fresh no-app page" to "Friends without OWO DROP get a cleaner page in their browser, the same one DROP for PC uses.",
        "Now on Windows too" to "OWO DROP for PC flies to Windows laptops now. Your Windows friends just ran out of excuses.",
        "Your counts, your call" to "New switch in i: turn the anonymous daily counts off any time. No names, files or messages were ever in them.")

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
