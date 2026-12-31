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

    // ---------------------------------------------------------------- "Always let them in" (STAR, 2026-12-31: no question for trusted devices)
    /** a device this person always lets in. Browsers show [secret] as a cookie; another OWO DROP proves it has it, without saying it */
    class Pass(val id: String, val name: String, val secret: String, val since: Long)
    fun passes(c: Context): List<Pass> = try { JSONArray(p(c).getString("in", "[]")).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { Pass(it.getString("i"), it.getString("n"), it.getString("s"), it.optLong("t")) } } } } catch (_: Exception) { emptyList() }
    private fun keep(c: Context, l: List<Pass>) = p(c).edit().putString("in", JSONArray().apply { l.forEach { put(JSONObject().put("i", it.id).put("n", it.name).put("s", it.secret).put("t", it.since)) } }.toString()).apply()
    /** [app] = the other OWO DROP's own id, "" for a browser */
    @Synchronized fun letIn(c: Context, app: String, name: String): Pass { val n = Pass(app.ifEmpty { hex(rnd(8)) }, name, hex(rnd(32)), System.currentTimeMillis())
        keep(c, (passes(c).filter { it.id != n.id } + n).takeLast(50)); return n }
    @Synchronized fun forget(c: Context, id: String) = keep(c, passes(c).filter { it.id != id })
    /** the cookie carries this phone's own name for itself: every drop has the same address, so one browser may hold passes from many phones */
    private fun jar(c: Context) = "owo${myId(c).take(12)}"
    fun cookie(c: Context, x: Pass) = "Set-Cookie: ${jar(c)}=${x.id}.${x.secret}; Path=/; Max-Age=31536000; HttpOnly; SameSite=Strict\r\n"
    private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    fun byCookie(c: Context, cookies: String): Boolean { val v = cookies.split(';').map { it.trim() }.firstOrNull { it.startsWith(jar(c) + "=") }?.substringAfter('=') ?: return false
        return passes(c).any { same("${it.id}.${it.secret}", v) } }
    fun prove(secret: String, ask: String): String = hex(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }.doFinal("let me in|$ask".toByteArray()))
    /** "id:proof" over the one-time word this phone gave it */
    fun byProof(c: Context, ask: String, said: String): Boolean = passes(c).any { it.id == said.substringBefore(':') && same(prove(it.secret, ask), said.substringAfter(':')) }
    fun door(c: Context, host: String): String? = p(c).getString("d_$host", null)
    fun saveDoor(c: Context, host: String, secret: String) { if (host.length in 8..64 && secret.length == 64) p(c).edit().putString("d_$host", secret).apply() }
}
