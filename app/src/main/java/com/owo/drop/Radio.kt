package com.owo.drop

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/** Wi-Fi without its naps while files fly: between packets a phone's radio likes to doze, and every nap is time nothing moves */
class Radio(c: Context) {
    // Android 14 retired the old kind; the new one works while DROP is on screen and does no harm behind it
    @Suppress("DEPRECATION")
    private val lock = try { c.applicationContext.getSystemService(WifiManager::class.java).createWifiLock(if (Build.VERSION.SDK_INT >= 34) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "owodrop:fast").apply { setReferenceCounted(false); acquire() } } catch (_: Exception) { null }
    fun off() { try { lock?.release() } catch (_: Exception) {} }
}
