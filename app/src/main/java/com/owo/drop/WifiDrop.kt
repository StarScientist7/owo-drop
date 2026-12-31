package com.owo.drop

// A drop over the Wi-Fi both are on (a computer, or an older DROP) keeps going when you leave the app or the screen goes off.
// Without this Android cuts the app's network a few seconds after it leaves the screen (17 of 43 MB, 2026-12-29).
// Lives only while something is moving or waiting for a yes; direct drops have DropService.
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

class WifiDrop : Service() {
    companion object {
        private const val STOP = "stop"
        private const val NOTE = 4
        /** called while the app is on screen; if Android ever says no, the drop still runs as long as the app stays open */
        fun start(c: Context) { try { Hand.start(c, Intent(c, WifiDrop::class.java)) } catch (_: Exception) {} }
    }
    private val main = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var radio: Radio? = null
    private val tick = object : Runnable { override fun run() {
        if (!Lan.busy()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        getSystemService(NotificationManager::class.java).notify(NOTE, build()); main.postDelayed(this, 1000) } }

    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("drop", "Drops in progress", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTE, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (i?.action == STOP) Lan.stopByHand()
        if (wake == null) wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "owodrop:wifi").apply { acquire(3 * 60 * 60 * 1000L) }
        if (radio == null) radio = Radio(this)
        main.removeCallbacks(tick); main.post(tick)
        return START_NOT_STICKY
    }
    private fun build(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 4, Intent(this, WifiDrop::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Hub.xfers.count { it.state == "go" }
        return Notification.Builder(this, "drop").setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("OWO DROP")
            .setContentText(if (n > 0) "$n moving · ${Meter.rate(Meter.now())}" + Meter.left().let { if (it.isEmpty()) "" else " · $it" } else Hub.status.takeIf { !it.startsWith("sent:") && it.length > 9 } ?: "Working…")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }
    override fun onDestroy() { main.removeCallbacks(tick); try { wake?.release() } catch (_: Exception) {}; wake = null; radio?.off(); radio = null; super.onDestroy() }
}
