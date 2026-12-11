package com.owo.drop

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "1.2"
    val ITEMS: List<Pair<String, String>> = listOf(
        "Drop to computers" to "Get OWO DROP for PC and your computer shows up under Computers on this Wi-Fi. Tap it, pick files, done. Tell your laptop friends: OWO now flies to desks too.",
        "Same Wi-Fi mode" to "Laptop on the same Wi-Fi as you? Send without switching networks, so the laptop keeps its internet.",
        "Trusted computers" to "When a computer ticks Trust, your next drops to it land without asking.",
        "Speed meter" to "Watch your files fly in MB/s, with the average at the end. Bragging rights included.",
        "Smoother landings" to "Saying No thanks to a drop no longer sets off the victory fireworks.")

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
