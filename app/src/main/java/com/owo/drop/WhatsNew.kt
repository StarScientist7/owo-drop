package com.owo.drop

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "1.1"
    val ITEMS: List<Pair<String, String>> = listOf(
        "Friend keepsakes" to "Bring 5 friends to OWO for a Silver Pin, 20 for a Gold Crown. Each phone counts once, so your cousin's three tablets count as one.",
        "Gold Crown perk" to "First Class: gold wings on OWO's plane and a boarding pass for every drop. Champagne not included. Widgets glow gold too.",
        "Show it off" to "Every keepsake comes with a card to share, with your code on it.",
        "Works on newer phones" to "Catching with the app now works on Android 16, and trying to join a drop that has closed now fails cleanly.",
        "Old phones welcome" to "Friend can't see the drop? Tap old-phone mode on the drop card (2.4 GHz). The password now shows on the card, and party photos show who sent them.")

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
