package com.owo.drop

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "1.6.0"
    val ITEMS: List<Pair<String, String>> = listOf(
        "Share from anywhere" to "In your gallery, WhatsApp or Files, tap Share, then OWO DROP. You land on the radar with your files in hand, and they wait on Home until they land or you tap ✕.",
        "Faster, even on slow Wi-Fi" to "Three files fly at once and big ones go in pieces, so a weak signal hurts less. For big drops a Linux computer can hop onto your phone's own fast Wi-Fi, if its person says yes.",
        "Add more mid-flight" to "Forgot one? Add it while the others fly. It joins the queue and nobody is asked twice.",
        "Watch the whole trip" to "OWO flies from phone to phone as your files do, with the time left beside the speed. Enough time for tea? Now you know.",
        "Let them in?" to "Whoever joins with your code or password waits for your yes before they see even a file name. And the password is one you can say out loud: owo-drop plus your phone's name.")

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
