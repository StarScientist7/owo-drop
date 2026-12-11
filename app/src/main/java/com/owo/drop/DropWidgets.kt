package com.owo.drop

import android.content.Context
import android.graphics.*

/** DROP's widgets: a little piece of OWO's sky, with a sunset glow rising from the bottom edge. */
private fun Canvas.sky(w: Float, h: Float) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(Pal.sky, Pal.skyMid), null, Shader.TileMode.CLAMP) }
    drawRoundRect(RectF(2f, 2f, w - 2f, h - 2f), 22f, 22f, p)
}
/** sunset glow (orange, peach, pale gold) into the spare space below [end] */
private fun Canvas.sunset(w: Float, h: Float, end: Float) = glow(w, h, h - 2f, end + 6f, (if (Perk.on) intArrayOf(0xFFB8860B.toInt(), 0xFFFFE08A.toInt(), 0xFFB8860B.toInt()) else intArrayOf(Pal.orange, Pal.peach, 0xFFFFC66B.toInt())), 22f, 0xB4)
/** a soft cloud */
private fun Canvas.cloud(x: Float, y: Float, s: Float) {
    for ((dx, dy, r) in listOf(Triple(0f, 0f, 9f), Triple(10f, -5f, 11f), Triple(21f, 0f, 8f))) dot(x + dx * s, y + dy * s, r * s, 0xCCFFFFFF.toInt())
}
/** OWO's plane, side on, tiny */
private fun Canvas.plane(x: Float, y: Float, s: Float) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = Pal.orange; drawRoundRect(RectF(x - 14 * s, y - 3.5f * s, x + 12 * s, y + 3.5f * s), 4 * s, 4 * s, p)   // body
    p.color = Pal.RUST; drawRect(x - 4 * s, y - 1f * s, x + 4 * s, y + 9 * s - 7 * s, p)
    drawRoundRect(RectF(x - 6 * s, y - 1 * s, x + 5 * s, y + 2 * s), 2 * s, 2 * s, p)                                    // wing
    val t = Path().apply { moveTo(x - 14 * s, y - 2 * s); lineTo(x - 18 * s, y - 9 * s); lineTo(x - 11 * s, y - 3 * s); close() }; drawPath(t, p)
    p.color = Pal.WHITE; drawCircle(x + 1 * s, y - 6 * s, 4 * s, p)                                                       // OWO
    p.color = Pal.NAVY; drawRect(x + 12 * s, y - 6 * s, x + 13.5f * s, y + 6 * s, p)                                     // prop
}

/** one tap straight to the code scanner */
class CatchWidget : OwoWidget() {
    override fun tap(c: Context) = Widgets.open(c, "catch")
    override fun paint(c: Context, cv: Canvas, w: Float, h: Float) {
        cv.sky(w, h)
        val small = h < 70f
        val r = if (small) 14f else 20f
        val cy = if (small) h / 2 else 20f + r
        cv.sunset(w, h, if (small) h else cy + r + 34f)
        cv.cloud(w - 46f, 18f, 0.8f)
        cv.dot(14f + r, cy, r, Pal.white)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = if (small) 2.4f else 3f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Pal.rust }
        val k = r / 14f; val x = 14f + r
        cv.drawPath(Path().apply { moveTo(x, cy - 7 * k); lineTo(x, cy + 7 * k); moveTo(x - 6 * k, cy + 1 * k); lineTo(x, cy + 7 * k); lineTo(x + 6 * k, cy + 1 * k) }, p)
        val tx = 14f + 2 * r + 12f
        if (small) {
            cv.text("Catch", tx, cy + 6f, 17f, Pal.navy, HEAD, max = w - tx - 8f)
        } else {
            cv.text("Catch", tx, cy - 2f, 20f, Pal.navy, HEAD, max = w - tx - 10f)
            cv.text("Scan a friend's code", tx, cy + 16f, 12f, Pal.ink2, MED, max = w - tx - 10f)
            if (h > 120f) cv.text("No data. No waiting.", w / 2, h - 16f, 12f, Pal.navy, HEAD, Paint.Align.CENTER, max = w - 20f)
        }
    }
}

/** how much has flown with zero data */
class SavedWidget : OwoWidget() {
    override fun paint(c: Context, cv: Canvas, w: Float, h: Float) {
        cv.sky(w, h)
        val moved = Stats.total(c)
        val small = h < 70f
        cv.sunset(w, h, if (small) h else 70f)
        cv.cloud(18f, if (small) 14f else 20f, 0.7f)
        cv.plane(w - 30f, if (small) h / 2 - 2f else 26f, if (small) 0.9f else 1.15f)
        val big = if (moved <= 0) "0 MB" else mb(moved)
        if (small) {
            cv.text(big, 14f, h / 2 + 2f, 18f, Pal.navy, HEAD, max = w - 70f)
            cv.text("dropped, zero data", 14f, h / 2 + 17f, 10.5f, Pal.ink2, MED, max = w - 70f)
        } else {
            cv.text(big, 14f, 52f, 26f, Pal.navy, HEAD, max = w - 28f)
            cv.text("dropped with zero data", 14f, 70f, 12f, Pal.ink2, MED, max = w - 28f)
            if (h > 120f) cv.text(if (moved <= 0) "OWO is waiting for his first crate" else if (Region.dataCostly(c)) "That's a lot of data bundles you didn't buy" else "Not one byte through the cloud",
                w / 2, h - 16f, 11.5f, Pal.navy, HEAD, Paint.Align.CENTER, max = w - 20f)
        }
    }
}
