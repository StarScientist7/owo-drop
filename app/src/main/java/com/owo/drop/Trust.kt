package com.owo.drop

// Trusted computers (DROP for PC). When the computer's person ticks "Trust" while catching from this phone, the computer
// hands this phone a secret key once. After that, every offer to that computer is signed with it: a fresh one-time
// signature over the exact files, so nobody else on the Wi-Fi can pretend to be this phone. The computer can un-trust any time.
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object Trust {
    private fun p(c: Context) = c.getSharedPreferences("trust", Context.MODE_PRIVATE)
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun rnd(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

    /** this phone's own id, made once (random; nothing personal in it) */
    fun myId(c: Context): String = p(c).getString("me", null) ?: hex(rnd(16)).also { p(c).edit().putString("me", it).apply() }
    fun key(c: Context, pc: String): String? = p(c).getString("k_$pc", null)
    fun save(c: Context, pc: String, key: String) { if (pc.isNotBlank() && key.length == 64) p(c).edit().putString("k_$pc", key).apply() }

    /** the same file list digest the computer makes: name, NUL, size, newline for each file */
    private fun digest(files: JSONArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (i in 0 until files.length()) { val f = files.getJSONObject(i); md.update("${f.optString("name")}\u0000${f.optLong("size", -1)}\n".toByteArray()) }
        return hex(md.digest())
    }

    /** adds this phone's id to an offer, and a signature when this computer trusts it */
    fun sign(c: Context, pc: String, offer: JSONObject) {
        val me = myId(c); offer.put("id", me)
        val k = key(c, pc) ?: return
        val ts = System.currentTimeMillis(); val nonce = hex(rnd(16))
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k.toByteArray(), "HmacSHA256")) }
        val proof = hex(mac.doFinal("$me|$ts|$nonce|${digest(offer.getJSONArray("files"))}".toByteArray()))
        offer.put("ts", ts).put("nonce", nonce).put("proof", proof)
    }

    /** the computer answered: keep the key it handed over, if it's for the computer we're sending to */
    fun took(c: Context, pc: String, answer: JSONObject) {
        val t = answer.optJSONObject("trust") ?: return
        if (t.optString("pc") == pc) save(c, pc, t.optString("key"))
    }
}
