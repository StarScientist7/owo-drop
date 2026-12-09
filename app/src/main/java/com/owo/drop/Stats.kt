package com.owo.drop

// Tiny local memory: total moved, and the "Landed recently" list on the home screen. Never leaves the phone.
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object Stats {
    private fun p(c: Context) = c.getSharedPreferences("stats", Context.MODE_PRIVATE)
    fun total(c: Context) = p(c).getLong("moved", 0)
    @Synchronized fun moved(c: Context, bytes: Long) { if (bytes > 0) { p(c).edit().putLong("moved", total(c) + bytes).apply(); Widgets.refresh(c) } }
    fun landed(c: Context, label: String, from: String, bytes: Long, secs: Long) { moved(c, bytes); addLanded(c, label, from, bytes, secs) }
    fun addLanded(c: Context, label: String, from: String, bytes: Long, secs: Long) {
        val a = recent(c)
        val n = JSONArray().put(JSONObject().put("l", label).put("f", from).put("b", bytes).put("s", secs).put("t", System.currentTimeMillis()))
        for (i in 0 until minOf(a.length(), 9)) n.put(a.get(i))
        p(c).edit().putString("recent", n.toString()).apply()
    }
    fun recent(c: Context): JSONArray = try { JSONArray(p(c).getString("recent", "[]")) } catch (_: Exception) { JSONArray() }
}
