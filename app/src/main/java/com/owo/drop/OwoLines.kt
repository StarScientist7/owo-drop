package com.owo.drop

// OWO's little lines. Data jokes only where data is costly; the rest nudge sharing and coming back.
import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

object Region {
    private val costly = setOf("ug", "ke", "tz", "rw", "bi", "ss", "cd", "ng", "gh", "za", "zm", "zw", "mw", "mz", "et", "cm", "ci", "sn", "bj", "tg", "bf", "ml", "ne",
        "sl", "lr", "gm", "gn", "mg", "ao", "na", "bw", "ls", "sz", "in", "pk", "bd", "np", "lk", "ph", "id", "mm", "kh", "la", "vn", "eg", "ma", "dz", "tn", "sd", "ye", "ht", "bo", "ni", "hn", "gt")
    fun dataCostly(c: Context): Boolean {
        val cc = (c.getSystemService(TelephonyManager::class.java)?.networkCountryIso?.takeIf { it.isNotBlank() } ?: Locale.getDefault().country).lowercase()
        return cc in costly
    }
}

object OwoLines {
    fun tap(c: Context) = (listOf("Wheee!", "Loop-de-loop!", "Captain OWO, at your service.", "Fasten your seatbelt.", "Next stop: your friend's phone.")
        + if (Region.dataCostly(c)) listOf("Flying on zero data.") else listOf("No cloud needed. I AM the cloud.")).random()
    fun crate(c: Context) = (listOf("Special delivery!", "Signed, sealed, dropped.", "Tell a friend: no app? Just scan.", "Air mail, OWO style.")
        + if (Region.dataCostly(c)) listOf("Zero MB were harmed.") else listOf("Faster than the cloud.")).random()
    fun banner(c: Context) = if (Region.dataCostly(c)) listOf("ZERO DATA, ALL VIBES", "DROP IT LIKE IT'S FREE").random() else listOf("NO CLOUD. NO WAIT.", "DROP IT TO A FRIEND").random()
    fun whoa() = listOf("Whoa!", "Easy, easy!", "I'm the pilot here!", "Okay, you fly.").random()
    fun wake() = listOf("Huh? I'm up!", "Was I snoring?", "Ready for take-off!").random()
    fun landed() = listOf("Touchdown!", "All landed!", "Smooth delivery!").random()
}
