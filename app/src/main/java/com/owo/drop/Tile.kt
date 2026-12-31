package com.owo.drop

// STAR's rule (2026-12-31): a wide tile that stands for a file wears its picture, faint at the words and full at the far right,
// the way songs wear their cover in the picker. A file without a picture gets a glow in its colour. OWO holds up every file's sign.
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.util.LruCache
import android.view.Gravity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object FileTile {
    /** faint at the left, full at the right, baked in: drawing it while scrolling costs nothing */
    fun fade(pic: Bitmap, w: Int, h: Int): Bitmap {
        val src = if (pic.config == Bitmap.Config.HARDWARE) pic.copy(Bitmap.Config.ARGB_8888, false) else pic
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        val k = maxOf(w / src.width.toFloat(), h / src.height.toFloat()); val sw = w / k; val sh = h / k
        val top = (src.height - sh) * 0.4f                                         // faces and titles sit a little above the middle
        c.drawBitmap(src, Rect(((src.width - sw) / 2).toInt(), top.toInt(), ((src.width + sw) / 2).toInt(), (top + sh).toInt()), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        val fade = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(0x00000000, 0x26000000, 0x73000000, 0xE6000000.toInt(), 0xFF000000.toInt()), floatArrayOf(0f, 0.25f, 0.5f, 0.8f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = fade; xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }); return out
    }

    private val glows = HashMap<String, Bitmap>()
    /** no picture: a soft glow in the colour of that kind of file. OWO himself is on its [Sign]. Main thread only */
    fun glow(mime: String?, name: String, w: Int, h: Int): Bitmap { val tint = kindOf(mime, name).second and 0xFFFFFF
        return glows.getOrPut("$tint $w $h") { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint(Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, 0f, w.toFloat(), 0f, tint, tint or 0x4D000000, Shader.TileMode.CLAMP) }) } } }

    private val heads = HashMap<Int, Bitmap>()
    /** OWO holds up the sign that says what kind of file it is. He rises from behind it as the file comes in: [up] 0..1. Drawn on a 46 x 46 field */
    class Sign(private val c: Context, private val kind: String, private val tint: Int, private val up: Float = 1f) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(cv: Canvas) {
            val k = minOf(bounds.width(), bounds.height()) / 46f; if (k <= 0f) return
            cv.save(); cv.translate(bounds.exactCenterX() - 23 * k, bounds.exactCenterY() - 23 * k); cv.scale(k, k)
            val y = 15.5f + 14f * (1f - up.coerceIn(0f, 1f)); val px = (30 * k).toInt().coerceAtLeast(1)
            val head = heads.getOrPut(px) { Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { Pilot(c.applicationContext).face(Canvas(it), px / 2f, px / 2f, px * 13f / 30f) } }
            p.style = Paint.Style.FILL; p.isFilterBitmap = true; p.color = -1; cv.drawBitmap(head, null, RectF(8f, y - 15f, 38f, y + 15f), p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.3f; p.color = 0x9914324A.toInt(); cv.drawCircle(23f, y, 13f, p)      // white on a white tile needs an edge
            if (kind == "MP3") { p.style = Paint.Style.STROKE; p.strokeWidth = 2.6f; p.color = tint; cv.drawArc(RectF(8.8f, y - 15.2f, 37.2f, y + 13.2f), 180f, 180f, false, p)
                p.style = Paint.Style.FILL; for (x in floatArrayOf(6f, 34.4f)) cv.drawRoundRect(RectF(x, y - 3f, x + 5.6f, y + 6.4f), 2.6f, 2.6f, p) }
            p.style = Paint.Style.FILL; p.color = tint; cv.drawRoundRect(RectF(1f, 24.5f, 45f, 45f), 7f, 7f, p)
            for (x in floatArrayOf(9.5f, 36.5f)) { p.style = Paint.Style.FILL; p.color = -1; cv.drawCircle(x, 25f, 3f, p); p.style = Paint.Style.STROKE; p.strokeWidth = 0.9f; p.color = 0x9914324A.toInt(); cv.drawCircle(x, 25f, 3f, p) }
            p.style = Paint.Style.FILL; p.color = -1; p.textAlign = Paint.Align.CENTER; p.textSize = 10.5f; p.letterSpacing = 0.04f; p.typeface = HEAD; cv.drawText(kind, 23f, 38.8f, p)
            cv.restore()
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: android.graphics.ColorFilter?) {}
        @Deprecated("", ReplaceWith("")) override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** the tile itself: its colour, the picture at the right end, its outline. [strength] 0..255 = how much of the picture shows */
    fun dress(c: Context, pic: Bitmap, fill: Int, edge: Int, radius: Float = 16f, strength: Int = 255, line: Float = 1f): Drawable = LayerDrawable(arrayOf(c.round(fill, radius, 0, 0f),
        BitmapDrawable(c.resources, pic).apply { gravity = Gravity.END or Gravity.FILL_VERTICAL; alpha = strength }, c.round(0, radius, edge, line)))

    // ---------------------------------------------------------------- files on the move
    private val raw = LruCache<String, Bitmap>(60)                 // the small picture itself: OWO carries it
    private val baked = LruCache<String, Bitmap>(60)
    private val asked = ConcurrentHashMap.newKeySet<String>()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "tile").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }

    /** its picture so far; asks for it once, the screen redraws when it is there */
    fun small(c: Context, x: Hub.Xfer): Bitmap? {
        val app = c.applicationContext; val u: Uri? = x.src ?: x.uri; val key = "${x.id}"
        raw.get(key)?.let { return it }
        val peek = x.peek
        if ((u != null || peek != null) && asked.add("$key ${u != null}")) io.execute {
            val b = try { if (u != null) Thumbs.local(app, u, x.mime.ifBlank { Saver.mimeOf(x.name, null) }) ?: appIcon(app, u) else if (x.state == "go") peek?.invoke() else null } catch (_: Exception) { null }
            if (b != null) { raw.put(key, b); Hub.changed() }
        }
        return null
    }
    /** an app on its way out: its own icon says it best */
    private fun appIcon(c: Context, u: Uri): Bitmap? { val path = u.path?.takeIf { u.scheme == "file" && it.endsWith(".apk") } ?: return null
        val ai = c.packageManager.getPackageArchiveInfo(path, 0)?.applicationInfo ?: return null; ai.sourceDir = path; ai.publicSourceDir = path
        val d = ai.loadIcon(c.packageManager); val b = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888); d.setBounds(0, 0, 192, 192); d.draw(Canvas(b)); return b }

    fun of(c: Context, x: Hub.Xfer, w: Int, h: Int): Bitmap = small(c, x)?.let { s -> val key = "${x.id} $w $h"; baked.get(key) ?: fade(s, w, h).also { baked.put(key, it) } } ?: glow(x.mime, x.name, w, h)
}
