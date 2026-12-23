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
    class Phone(val id: String, val name: String, val key: String) { @Volatile var seen = System.currentTimeMillis() }
    class Knock(val from: String, val ssid: String, val pass: String)
    val phones = ConcurrentHashMap<String, Phone>()
    fun list() = phones.values.filter { System.currentTimeMillis() - it.seen < 90_000 }.sortedBy { it.name.lowercase() }
    @Volatile var knock: Knock? = null                 // someone nearby wants to drop to this phone
    private val answered = HashSet<String>()           // knocks already asked about (by encrypted blob)

    private var mgr: WifiP2pManager? = null; private var ch: WifiP2pManager.Channel? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var on = false
    private var offer: Pair<String, String>? = null    // (to id, encrypted "ssid\npass") while this phone is dropping to a nearby phone

    fun allowed(c: Context) = c.checkSelfPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun id(c: Context) = Trust.myId(c).take(12)

    // ---------------------------------------------------------------- keys
    private fun prefs(c: Context) = c.getSharedPreferences("nearby", Context.MODE_PRIVATE)
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
    private fun keys(c: Context): Pair<String, String> {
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
        if (on || !allowed(c)) return
        val app = c.applicationContext
        val m = app.getSystemService(WifiP2pManager::class.java) ?: return
        mgr = m; ch = m.initialize(app, Looper.getMainLooper(), null) ?: return
        on = true
        m.setDnsSdResponseListeners(ch, { _, _, _ -> }, { _, rec, _ -> heard(app, rec ?: return@setDnsSdResponseListeners) })
        announce(app); tick(app)
    }
    fun stop() {
        if (!on) return; on = false; main.removeCallbacksAndMessages(null)
        try { mgr?.clearServiceRequests(ch, null); mgr?.clearLocalServices(ch, null); mgr?.stopPeerDiscovery(ch, null) } catch (_: Exception) {}
        phones.clear()
    }
    @SuppressLint("MissingPermission")
    private fun announce(c: Context) {
        val m = mgr ?: return
        val rec = HashMap<String, String>().apply {
            put("n", NetUtil.deviceName(c).take(40)); put("i", id(c)); put("k", keys(c).first)
            offer?.let { (to, e) -> put("t", to); put("e", e) }
        }
        try { m.clearLocalServices(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { try { m.addLocalService(ch, WifiP2pDnsSdServiceInfo.newInstance("OWO DROP", TYPE, rec), null) } catch (_: Exception) {} }
            override fun onFailure(r: Int) { try { m.addLocalService(ch, WifiP2pDnsSdServiceInfo.newInstance("OWO DROP", TYPE, rec), null) } catch (_: Exception) {} }
        }) } catch (_: Exception) {}
    }
    /** discovery stops by itself after a while: ask again every 25 s while DROP is open */
    @SuppressLint("MissingPermission")
    private fun tick(c: Context) {
        if (!on) return
        val m = mgr ?: return
        try {
            m.clearServiceRequests(ch, null)
            m.addServiceRequest(ch, WifiP2pDnsSdServiceRequest.newInstance(), null)
            m.discoverServices(ch, null)
        } catch (_: Exception) {}
        if (phones.values.removeIf { System.currentTimeMillis() - it.seen > 90_000 }) Hub.changed()
        main.postDelayed({ tick(c) }, 25_000)
    }
    private fun heard(c: Context, rec: Map<String, String>) {
        val pid = rec["i"]?.take(12) ?: return; val key = rec["k"] ?: return
        if (pid == id(c)) return
        val name = rec["n"]?.take(40)?.ifBlank { null } ?: "A phone"
        val old = phones[pid]
        if (old == null || old.name != name) { phones[pid] = Phone(pid, name, key); Hub.changed() } else old.seen = System.currentTimeMillis()
        // a drop meant for this phone?
        val e = rec["e"]
        if (rec["t"] == id(c) && e != null && e !in answered && Hub.mode == "") {
            val plain = open(c, key, e) ?: return
            answered += e
            knock = Knock(name, plain.substringBefore('\n'), plain.substringAfter('\n')); Hub.changed()
        }
    }

    // ---------------------------------------------------------------- dropping to a nearby phone
    /** this phone's drop network is up: tell [to] (and only [to]) how to join */
    fun offerTo(c: Context, to: Phone, net: Hub.Net) { offer = to.id to seal(c, to.key, "${net.ssid}\n${net.pass}"); if (on) announce(c) }
    fun endOffer(c: Context) { if (offer != null) { offer = null; if (on) announce(c) } }
}
