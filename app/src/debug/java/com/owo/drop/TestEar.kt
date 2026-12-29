package com.owo.drop

// Test copies only (src/debug never goes into a release): "hear" a phone over Wi-Fi Direct without having one.
// adb shell am broadcast -n com.owo.drop.test/com.owo.drop.TestEar --es rec '<what it announces, as JSON in base64>'
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class TestEar : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val r = org.json.JSONObject(String(android.util.Base64.decode(i.getStringExtra("rec") ?: return, android.util.Base64.DEFAULT)))
        Nearby.heard(c.applicationContext, r.keys().asSequence().associateWith { r.getString(it) })
    }
}
