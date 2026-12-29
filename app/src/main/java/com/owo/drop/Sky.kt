package com.owo.drop

// The "Sky Drop" look: soft blue sky fading to a sunset orange, drifting clouds, navy ink, parachute orange.
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.widget.FrameLayout

/** DROP's perk for the Gold Crown (20 friends): First Class, gold wings on OWO's plane and a boarding-pass drop screen */
object Perk { var on = false }

object Pal {
    // Fixed colours: OWO himself, QR codes, the party sky and anything drawn on a fixed colour
    const val NAVY = 0xFF14324A.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val INK2 = 0xFF4A6275.toInt()
    const val RUST = 0xFFC2410C.toInt()
    const val SKYMID = 0xFFBFE3F7.toInt()
    const val orange = 0xFFFF8A4C.toInt()
    const val peach = 0xFFFFB27D.toInt()
    const val green = 0xFF1F7A50.toInt()
    const val greenBar = 0xFF2F9E6A.toInt()
    const val crate = 0xFFD9A15B.toInt()
    const val crateLine = 0xFFB97E3C.toInt()

    /** Day flight or night flight: follows the phone's dark theme */
    var dark = false; private set
    // Theme colours. "navy" = ink and strong fills, "white" = cards and sheets (they swap at night)
    var sky = 0; var skyMid = 0; var sunset = 0
    var navy = 0; var ink2 = 0; var white = 0; var rust = 0; var brown = 0
    var track = 0; var paleBlue = 0; var palePeach = 0; var glass = 0
    var dropCard = 0; var edge = 0
    init { set(false) }

    /** the person's pick: "auto" follows the phone, "day" or "night" stays put */
    fun look(c: Context): String = c.getSharedPreferences("look", Context.MODE_PRIVATE).getString("sky", "auto") ?: "auto"
    fun setLook(c: Context, v: String) { c.getSharedPreferences("look", Context.MODE_PRIVATE).edit().putString("sky", v).apply() }
    fun phoneNight(c: Context) = (c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
    fun sync(c: Context): Boolean { Perk.on = Love.friends(c) >= 20; return set(when (look(c)) { "day" -> false; "night" -> true; else -> phoneNight(c) }) }

    /** true when the theme changed */
    fun set(night: Boolean): Boolean {
        val changed = night != dark || navy == 0
        dark = night
        if (!night) {
            sky = 0xFF7FC4F0.toInt(); skyMid = SKYMID; sunset = 0xFFFFE3C7.toInt()
            navy = NAVY; ink2 = INK2; white = WHITE; rust = RUST; brown = 0xFF7A3E12.toInt()
            track = 0xFFE3EDF5.toInt(); paleBlue = 0xFFEEF6FC.toInt(); palePeach = 0xFFFFF1E6.toInt(); glass = 0xD9FFFFFF.toInt()
            dropCard = NAVY; edge = 0x00FFFFFF
        } else {
            sky = 0xFF0A1330.toInt(); skyMid = 0xFF1A2456.toInt(); sunset = 0xFF4A2E58.toInt()
            navy = 0xFFEAF1FF.toInt(); ink2 = 0xFFA9B8DA.toInt(); white = 0xFF17224A.toInt(); rust = 0xFFFF8F5A.toInt(); brown = 0xFFFFB27D.toInt()
            track = 0xFF2A3A6C.toInt(); paleBlue = 0xFF22315F.toInt(); palePeach = 0xFF3A2A4E.toInt(); glass = 0xCC17224A.toInt()
            dropCard = 0xFF2B4C9B.toInt(); edge = 0x1FFFFFFF
        }
        return changed
    }
}

/** a full screen of ours: the phone's button bar wears the sky too, day or night */
@Suppress("DEPRECATION") fun android.view.Window.wearSky() { navigationBarColor = Pal.sky; isNavigationBarContrastEnforced = false
    decorView.systemUiVisibility = decorView.systemUiVisibility.let { f -> val l = android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR; if (Pal.dark) f and l.inv() else f or l } }

fun Context.dp(v: Float) = v * resources.displayMetrics.density
fun Context.dpi(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
val HEAD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
/** Display face for the wordmark and big titles (a bundled rounded font when present, else the system black weight) */
var DISPLAY: Typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
val MED: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

fun Context.round(color: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Float = 0f, dashed: Boolean = false) =
    GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp)
        if (strokeDp > 0) { if (dashed) setStroke(dp(strokeDp).toInt(), strokeColor, dp(7f), dp(5f)) else setStroke(dp(strokeDp).toInt(), strokeColor) }
    }

fun mb(n: Long): String = when {
    n < 0 -> "?"
    n >= 1L shl 30 -> "%.1f GB".format(n / 1073741824.0)
    n >= 1L shl 20 -> "%.0f MB".format(n / 1048576.0)
    else -> "%.0f KB".format((n / 1024.0).coerceAtLeast(1.0))
}

/** Full-screen sky with slow clouds. Day flight: blue to sunset. Night flight: stars, a moon and town lights.
 *  party = the party sky (always night). Everything stops moving when the phone has animations off. */
class SkyView(c: Context, private var night: Boolean = false) : FrameLayout(c) {
    fun night(n: Boolean) { if (n != night) { night = n; retheme() } }
    fun retheme() { onSizeChanged(width, height, width, height); invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloud = Paint(Paint.ANTI_ALIAS_FLAG)
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.WHITE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val moving = ValueAnimator.areAnimatorsEnabled()
    private val t0 = SystemClock.uptimeMillis()
    private val rnd = java.util.Random(7)
    private val stars = Array(70) { floatArrayOf(rnd.nextFloat(), rnd.nextFloat() * 0.72f, 0.6f + rnd.nextFloat() * 1.3f, rnd.nextFloat() * 6.28f) }
    private val lights = Array(46) { floatArrayOf(rnd.nextFloat(), rnd.nextFloat(), rnd.nextFloat()) }
    init { setWillNotDraw(false) }
    private val starry get() = night || Pal.dark
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val hh = h.toFloat().coerceAtLeast(1f)
        p.shader = when {
            night -> LinearGradient(0f, 0f, 0f, hh, intArrayOf(0xFF1B2C55.toInt(), 0xFF4A3A78.toInt(), Pal.RUST), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            Pal.dark -> LinearGradient(0f, 0f, 0f, hh, intArrayOf(Pal.sky, Pal.skyMid, 0xFF2E2A5E.toInt(), Pal.sunset), floatArrayOf(0f, 0.45f, 0.8f, 1f), Shader.TileMode.CLAMP)
            else -> LinearGradient(0f, 0f, 0f, hh, intArrayOf(Pal.sky, Pal.skyMid, Pal.sunset), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        // a warm glow on the horizon: the sunset by day, town lights by night
        glow.shader = android.graphics.RadialGradient(w * 0.5f, hh * 1.04f, (w.coerceAtLeast(1)) * 0.85f,
            intArrayOf(if (starry) 0x55FF8A4C else 0x40FFB27D, 0x00FF8A4C), null, Shader.TileMode.CLAMP)
        cloud.color = if (starry) 0x22C9D6FF else 0xDDFFFFFF.toInt()
    }
    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val d = context.dp(1f)
        cv.drawRect(0f, 0f, w, h, p)
        cv.drawRect(0f, h * 0.55f, w, h, glow)
        val s = (SystemClock.uptimeMillis() - t0) / 1000f
        if (starry) {
            for (st in stars) {   // twinkle: each star breathes at its own pace
                val tw = if (moving) 0.55f + 0.45f * kotlin.math.sin(s * (0.6f + st[2] * 0.5f) + st[3]) else 0.8f
                star.alpha = (tw * 220).toInt(); cv.drawCircle(st[0] * w, st[1] * h, st[2] * d * 0.9f, star)
            }
            if (!night) {   // the moon, with a soft halo
                val mx = w * 0.84f; val my = h * 0.2f; val r = 15 * d
                star.alpha = 30; cv.drawCircle(mx, my, r * 2.4f, star); star.alpha = 50; cv.drawCircle(mx, my, r * 1.5f, star)
                star.alpha = 255; star.color = 0xFFFFF4D6.toInt(); cv.drawCircle(mx, my, r, star); star.color = 0x22000000; cv.drawCircle(mx - r * 0.3f, my - r * 0.2f, r * 0.22f, star); cv.drawCircle(mx + r * 0.35f, my + r * 0.3f, r * 0.15f, star)
                // town lights twinkling on the horizon
                for (l in lights) {
                    val y = h - (4 + l[1] * 26) * d
                    star.color = if (l[2] > 0.7f) 0xFFFFD27A.toInt() else 0xFFFFB27D.toInt()
                    star.alpha = ((if (moving) 0.5f + 0.5f * kotlin.math.sin(s * 1.3f + l[2] * 9) else 0.8f) * 150).toInt()
                    cv.drawCircle(l[0] * w, y, (0.9f + l[2]) * d, star)
                }
                star.color = Pal.WHITE
            }
        }
        if (!night) {
            fun puff(x0: Float, y: Float, r: Float, speed: Float) {
                val span = w + r * 6
                val x = ((x0 * w + s * speed * d) % span) - r * 3
                cv.drawOval(x - r * 2.2f, y - r * 0.7f, x + r * 2.2f, y + r * 0.4f + r * 0.3f, cloud)
                cv.drawOval(x - r * 0.6f, y - r * 1.2f, x + r * 1.2f, y + r * 0.4f, cloud)
            }
            puff(0.1f, h * 0.13f, 20 * d, 4f); puff(0.7f, h * 0.22f, 24 * d, 2.6f); puff(0.35f, h * 0.36f, 16 * d, 3.4f)
        }
        if (moving) postInvalidateDelayed(60)
    }
}

/** The OWO DROP wordmark: chunky skywriting with a 2.5D drop shadow and a dotted contrail swooping off the end. */
class Wordmark(c: Context, private val word: String = "OWO DROP", private val sizeSp: Float = 30f) : android.view.View(c) {
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = DISPLAY; textSize = sizeSp * c.resources.displayMetrics.scaledDensity; letterSpacing = 0.02f }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = c.dp(1f)
    private val full = tp.textSize
    private val pad = 8 * d
    init { contentDescription = word }
    private fun need() = tp.measureText(word) + 44 * d + pad
    override fun onMeasure(ws: Int, hs: Int) {
        tp.textSize = full
        val avail = MeasureSpec.getSize(ws)
        if (MeasureSpec.getMode(ws) != MeasureSpec.UNSPECIFIED && need() > avail) tp.textSize = (full * avail / need()).coerceAtLeast(full * 0.6f)
        val fm = tp.fontMetrics
        setMeasuredDimension(resolveSize(need().toInt(), ws), (fm.descent - fm.ascent + pad * 2).toInt())
    }
    override fun onDraw(cv: Canvas) {
        cv.translate(pad * 0.5f, 0f)
        val base = -tp.fontMetrics.ascent + pad
        val tw = tp.measureText(word)
        // contrail: dots that grow and brighten toward the last letter, curling up like a loop-the-loop
        for (i in 0 until 9) {
            val f = i / 8f
            val x = tw + 6 * d + f * 34 * d; val y = base - 4 * d - kotlin.math.sin(f * 3.4f) * 10 * d
            dot.color = if (Pal.dark) 0xFFFFD9B8.toInt() else Pal.WHITE; dot.alpha = (90 + 165 * (1 - f)).toInt()
            cv.drawCircle(x, y, (2.6f - 1.6f * f) * d, dot)
        }
        // 2.5D: a deep shadow layer, then the letters
        tp.clearShadowLayer(); tp.color = if (Pal.dark) 0xFF060B1E.toInt() else 0xFF2A5F8A.toInt(); cv.drawText(word, 2.2f * d, base + 3 * d, tp)
        if (Pal.dark) tp.setShadowLayer(7 * d, 0f, 0f, 0xAAFF8A4C.toInt()) else tp.setShadowLayer(8 * d, 0f, 2 * d, 0x33000000)
        tp.shader = LinearGradient(0f, base - tp.textSize, 0f, base, intArrayOf(Pal.WHITE, if (Pal.dark) 0xFFFFE3C7.toInt() else 0xFFFFF4EA.toInt()), null, Shader.TileMode.CLAMP)
        tp.color = Pal.WHITE; cv.drawText(word, 0f, base, tp); tp.shader = null
    }
}
