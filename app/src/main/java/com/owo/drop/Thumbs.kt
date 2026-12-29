package com.owo.drop

// Little previews for the party album, loaded in the background and kept in memory.
import android.graphics.Bitmap
import android.util.LruCache

object Thumbs {
    private val cache = LruCache<String, Bitmap>(120)
    private val loading = HashSet<String>()
    private val failed = HashSet<String>()
    fun get(key: String, load: () -> Bitmap?): Bitmap? {
        cache.get(key)?.let { return it }
        synchronized(loading) { if (key in failed || !loading.add(key)) return null }
        Thread {
            val b = try { load() } catch (_: Exception) { null }
            synchronized(loading) { loading.remove(key); if (b == null) failed += key }
            if (b != null) { cache.put(key, b); Hub.changed() }
        }.start()
        return null
    }
    /** Android's own preview first; for plain picture files, shrink the picture itself */
    fun local(c: android.content.Context, u: android.net.Uri, mime: String, px: Int = 240): Bitmap? {
        try { return c.contentResolver.loadThumbnail(u, android.util.Size(px, px), null) } catch (_: Exception) {}
        if (!mime.startsWith("image/")) return null
        return try {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            c.contentResolver.openInputStream(u)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
            var s = 1; while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
            c.contentResolver.openInputStream(u)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = s }) }
        } catch (_: Exception) { null }
    }
    fun clear() { cache.evictAll(); synchronized(loading) { failed.clear() } }
}
