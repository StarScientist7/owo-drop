package com.owo.drop

// NEARBY PHONES, NO CODE (STAR, 2026-12-23; DROP feature #3). With DROP open, phones announce themselves over Wi-Fi Direct
// service discovery: no shared Wi-Fi, no hotspot, no internet. Tap a phone -> pick files -> this phone opens its usual drop
// network and announces "for <that phone>" with the network's name + password ENCRYPTED to that phone's key (ECDH P-256 +
// AES-GCM), so nobody else nearby can join. The other phone asks its person first, then joins like after a scan.
// Best effort: some phones discover slowly or not at all, so the QR code always stays.
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object Nearby {
    private const val TYPE = "_owodrop._tcp"
    /** [old] = DROP 1.4.0 or before (it doesn't say "v"): it joins the moment its person says yes and never tells us the answer.
     *  heard over Wi-Fi Direct (slow, so it stays 90 s) and/or over the Wi-Fi both phones are on (every 3 s) */
    class Phone(val id: String, val name: String, val key: String) { @Volatile var old = false; @Volatile var seen = 0L; @Volatile var lanSeen = 0L
        fun here() = System.currentTimeMillis().let { it - seen < 90_000 || it - lanSeen < 12_000 } }
    /** [files] and [bytes] say what is coming, so one question is enough; -1 = an older DROP that doesn't tell */
    class Knock(val id: String, val from: String, val ssid: String, val pass: String, val blob: String, val files: Int, val bytes: Long, val first: String)
    val phones = ConcurrentHashMap<String, Phone>()
    fun list() = phones.values.filter { it.here() }.sortedBy { it.name.lowercase() }
    @Volatile var knock: Knock? = null                 // someone nearby wants to drop to this phone
    @Volatile var asking: Knock? = null                // the question on screen; null again when the sender gave up
    @Volatile var answer = ""                          // what the phone we are dropping to said: "", "yes", "no"
    @Volatile var offeredAt = 0L
    private val answered = HashSet<String>()           // knocks already asked about (by encrypted blob)

    private var mgr: WifiP2pManager? = null; private var ch: WifiP2pManager.Channel? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var on = false
    private class Offer(val to: String, val ssid: String, val e: String, val m: String)
    @Volatile private var offer: Offer? = null         // while this phone is dropping to a nearby phone: who, and the sealed way in
    @Volatile private var reply = ""                   // this phone's yes/no to the last knock, told for a minute
    private fun log(c: Context, m: String) { if (BuildConfig.DEBUG) try { java.io.File(c.filesDir, "nearby.log").appendText("${System.currentTimeMillis() % 100_000_000} $m\n") } catch (_: Exception) {} }

    fun allowed(c: Context) = c.checkSelfPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun id(c: Context) = Trust.myId(c).take(12)

    // ---------------------------------------------------------------- keys
    private fun prefs(c: Context) = c.getSharedPreferences("nearby", Context.MODE_PRIVATE)
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
    @Synchronized private fun keys(c: Context): Pair<String, String> {
        val p = prefs(c)
        p.getString("pub", null)?.let { return it to p.getString("priv", "")!! }
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val r = b64(kp.public.encoded) to b64(kp.private.encoded)
        p.edit().putString("pub", r.first).putString("priv", r.second).apply(); return r
    }
    private fun secret(c: Context, theirPub: String): SecretKeySpec {
        val kf = KeyFactory.getInstance("EC")
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(kf.generatePrivate(PKCS8EncodedKeySpec(unb64(keys(c).second)))); ka.doPhase(kf.generatePublic(X509EncodedKeySpec(unb64(theirPub))), true)
        return SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(ka.generateSecret()), "AES")
    }
    private fun seal(c: Context, theirPub: String, text: String): String {
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val ci = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret(c, theirPub), GCMParameterSpec(128, iv)) }
        return b64(iv + ci.doFinal(text.toByteArray()))
    }
    private fun open(c: Context, theirPub: String, blob: String): String? = try {
        val b = unb64(blob)
        val ci = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(c, theirPub), GCMParameterSpec(128, b, 0, 12)) }
        String(ci.doFinal(b, 12, b.size - 12))
    } catch (_: Exception) { null }

    // ---------------------------------------------------------------- announcing + listening
    @SuppressLint("MissingPermission")
    fun start(c: Context) {
        main.removeCallbacks(late)
        if (on || !allowed(c)) return
        val app = c.applicationContext
        val m = app.getSystemService(WifiP2pManager::class.java) ?: return
        mgr = m; ch = m.initialize(app, Looper.getMainLooper(), null) ?: return
        on = true
        m.setDnsSdResponseListeners(ch, { _, _, _ -> }, { _, rec, _ -> heard(app, rec ?: return@setDnsSdResponseListeners) })
        announce(app); tick(app)
    }
    fun stop() {
        main.removeCallbacks(late)
        if (!on) return; on = false; letGo(); main.removeCallbacksAndMessages(null)
        try { mgr?.clearServiceRequests(ch, null); mgr?.clearLocalServices(ch, null); mgr?.stopPeerDiscovery(ch, null) } catch (_: Exception) {}
        phones.values.forEach { it.seen = 0 }; phones.values.removeIf { !it.here() }
    }
    private val late = Runnable { stop() }
    /** the screen left for a moment (choosing photos, scanning a code): stay visible a little longer */
    fun stopIn(ms: Long) { main.removeCallbacks(late); main.postDelayed(late, ms) }
    /** look again right now (the radar just opened) */
    fun kick(c: Context) { if (on) { main.removeCallbacksAndMessages(TICK); tick(c.applicationContext) } }
    private val TICK = Any()
    @Volatile private var searching = false
    /** how long before asking again (a test can change it) */
    @Volatile var gap = 8_000L
    @Volatile var hold = true
    @Volatile private var still = false
    /** we heard them, but a phone that is busy searching answers badly: hold still for a moment so they can hear us too */
    @SuppressLint("MissingPermission")
    private fun holdStill(c: Context) {
        if (!on || !hold || still || Build.VERSION.SDK_INT < 33 || Hub.mode != "" || offer != null || Hub.xfers.any { it.state == "go" }) return
        still = true; searching = false
        try { mgr?.stopPeerDiscovery(ch, null)
            mgr?.startListening(ch!!, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { log(c, "holding still") }
                override fun onFailure(r: Int) { log(c, "hold failed $r") } }) } catch (e: Exception) { log(c, "hold ${e.message}") }
        main.removeCallbacksAndMessages(TICK); main.postDelayed({ tick(c) }, TICK, 4_000)
    }
    /** a drop network is about to open or be joined: let go first. A phone still listening keeps leaving the channel, and nobody can join it */
    fun letGo() { if (still && Build.VERSION.SDK_INT >= 33) { still = false; try { mgr?.stopListening(ch!!, null) } catch (_: Exception) {} } }
    /** files started moving: a search still running would share the antenna with them */
    fun quiet() { if (!searching) return; searching = false; try { mgr?.stopPeerDiscovery(ch, null) } catch (_: Exception) {} }
    /** what this phone says about itself, on both roads. "m" (what is coming) and "r" (the answer) are ignored by DROP 1.4.0 */
    fun record(c: Context): HashMap<String, String> = HashMap<String, String>().apply {
        put("n", NetUtil.deviceName(c).take(40).replace('=', '-')); put("i", id(c)); put("k", keys(c).first); put("v", "2")
        offer?.let { put("t", it.to); put("e", it.e); put("m", it.m) }
        if (reply.isNotEmpty()) put("r", reply)
    }
    @SuppressLint("MissingPermission")
    private fun announce(c: Context) {
        val m = mgr ?: return
        val rec = record(c)
        try { m.clearLocalServices(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { try { m.addLocalService(ch, WifiP2pDnsSdServiceInfo.newInstance("OWO DROP", TYPE, rec), null) } catch (_: Exception) {} }
            override fun onFailure(r: Int) { try { m.addLocalService(ch, WifiP2pDnsSdServiceInfo.newInstance("OWO DROP", TYPE, rec), null) } catch (_: Exception) {} }
        }) } catch (_: Exception) {}
    }
    /** Android asks each phone once per search, and answers get lost: ask again every [gap] while nothing is going on */
    @SuppressLint("MissingPermission")
    private fun tick(c: Context) {
        if (!on) return
        val m = mgr ?: return
        if (Hub.xfers.none { it.state == "go" }) try {      // never search while files fly: it slows them down
            letGo()
            m.clearServiceRequests(ch, null)
            m.addServiceRequest(ch, WifiP2pDnsSdServiceRequest.newInstance(), null)
            m.discoverServices(ch, null); searching = true
        } catch (_: Exception) {}
        if (phones.values.removeIf { !it.here() }) Hub.changed()
        main.postDelayed({ tick(c) }, TICK, if (Hub.mode == "") gap else 25_000)
    }
    /** another phone's record arrived, over Wi-Fi Direct or ([lan]) over the Wi-Fi both are on */
    @Synchronized fun heard(c: Context, rec: Map<String, String>, lan: Boolean = false) {
        // Android's Wi-Fi Direct cuts the "=" off the end of a value, the shared Wi-Fi keeps it: without this, one phone looks like two
        val pid = rec["i"]?.take(12) ?: return; val key = rec["k"]?.trimEnd('=') ?: return; val e = rec["e"]?.trimEnd('=')
        if (pid == id(c)) return
        val name = rec["n"]?.take(40)?.ifBlank { null } ?: "A phone"
        val old = phones[pid]; val now = System.currentTimeMillis()
        if (old != null && old.key != key && old.here()) return      // someone else using that phone's id: the first one keeps it
        val p = if (old == null || old.name != name || old.key != key) Phone(pid, name, key).also { n -> old?.let { n.seen = it.seen; n.lanSeen = it.lanSeen }; phones[pid] = n; log(c, "found $name lan=$lan"); Hub.changed() } else old
        p.old = rec["v"] == null
        if (lan) p.lanSeen = now else { p.seen = now; main.post { holdStill(c) } }
        // their answer to our drop
        val o = offer; val r = rec["r"] ?: ""
        if (o != null && o.to == pid && answer != "no" && r.endsWith(o.e.take(20)) && r.substringBefore(':') != answer) { answer = r.substringBefore(':'); log(c, "answer $answer"); Hub.changed() }
        // the question on screen is about a drop that is gone (Wi-Fi Direct may repeat an old record: the shared Wi-Fi knows better)
        asking?.let { if ((lan || p.lanSeen == 0L) && it.id == pid && e != it.blob) { asking = null; Hub.changed() } }
        // a drop meant for this phone?
        if (rec["t"] == id(c) && e != null && e !in answered && (Hub.mode == "" || Hub.mode == "catch") && Hub.xfers.none { it.state == "go" }) {
            val plain = open(c, key, e) ?: return
            val what = rec["m"]?.let { open(c, key, it) }?.split('\n')
            answered += e; log(c, "knock from $name ${e.take(6)} lan=$lan")
            knock = Knock(pid, name, plain.substringBefore('\n'), plain.substringAfter('\n'), e, what?.getOrNull(0)?.toIntOrNull() ?: -1, what?.getOrNull(1)?.toLongOrNull() ?: -1L, what?.getOrNull(2) ?: "")
            Hub.changed()
        }
    }
    /** tell the phone that knocked what this person said */
    fun reply(c: Context, k: Knock, yes: Boolean) {
        asking = null; reply = (if (yes) "yes:" else "no:") + k.blob.take(20)
        if (on && !yes) announce(c.applicationContext)       // a yes joins right away: nothing may touch Wi-Fi Direct now
        Lan.shout(c)
        val mine = reply; Handler(Looper.getMainLooper()).postDelayed({ if (reply == mine) { reply = ""; if (on) announce(c.applicationContext) } }, 60_000)
    }

    // ---------------------------------------------------------------- dropping to a nearby phone
    /** this phone's drop network is up: tell [to] (and only [to]) how to join and what is coming. Once per network:
     *  sealing again would look like a new drop, and the other phone would ask its person again. */
    fun offerTo(c: Context, to: Phone, net: Hub.Net, items: List<Hub.Item>) {
        offer?.let { if (it.to == to.id && it.ssid == net.ssid) return }
        val what = "${items.size}\n${items.sumOf { it.size.coerceAtLeast(0) }}\n${items.firstOrNull()?.name?.substringAfterLast('/')?.take(30) ?: ""}"
        answer = ""; offeredAt = System.currentTimeMillis()
        offer = Offer(to.id, net.ssid, seal(c, to.key, "${net.ssid}\n${net.pass}"), seal(c, to.key, what))
        log(c, "offer to ${to.name} ${offer?.e?.take(6)} ${net.ssid}"); if (on) announce(c.applicationContext); Lan.shout(c)
    }
    /** who we are about to drop to; the drop network asks them before it opens */
    @Volatile var askFirst: Phone? = null
    const val HEAD_START = 7_000L
    /** Ask FIRST, open the network after: a phone running its own network is hard to hear for one that isn't on it (a Galaxy A56
     *  went unheard for 45 s). Not needed when both share a Wi-Fi: that road asks in 2 s. true = give the question its head start */
    @SuppressLint("MissingPermission")
    fun ask(c: Context, ssid: String, pass: String): Boolean {
        val to = askFirst ?: return false; askFirst = null
        if (!on || to.old) return false      // an older DROP needs the network up BEFORE the question: hostView asks once it is
        offerTo(c, to, Hub.Net(ssid, pass, 0, "", 0), Hub.items)
        if (System.currentTimeMillis() - to.lanSeen < 12_000) return false
        main.removeCallbacksAndMessages(TICK); main.postDelayed({ tick(c.applicationContext) }, TICK, 25_000)
        try { if (Build.VERSION.SDK_INT >= 33) { still = true; searching = false; mgr?.stopPeerDiscovery(ch, null); mgr?.startListening(ch!!, null) } else mgr?.discoverPeers(ch, null) } catch (_: Exception) {}
        return true
    }
    fun endOffer(c: Context) { askFirst = null; if (offer != null) { offer = null; answer = ""; if (on) announce(c.applicationContext); Lan.shout(c) } }
}
