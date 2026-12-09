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

object Pal {
    const val sky = 0xFF7FC4F0.toInt()
    const val skyMid = 0xFFBFE3F7.toInt()
    const val sunset = 0xFFFFE3C7.toInt()
    const val navy = 0xFF14324A.toInt()
    const val ink2 = 0xFF4A6275.toInt()
    const val orange = 0xFFFF8A4C.toInt()
    const val peach = 0xFFFFB27D.toInt()
    const val rust = 0xFFC2410C.toInt()
    const val brown = 0xFF7A3E12.toInt()
    const val green = 0xFF1F7A50.toInt()
    const val greenBar = 0xFF2F9E6A.toInt()
    const val track = 0xFFE3EDF5.toInt()
    const val crate = 0xFFD9A15B.toInt()
    const val crateLine = 0xFFB97E3C.toInt()
    const val paleBlue = 0xFFEEF6FC.toInt()
    const val palePeach = 0xFFFFF1E6.toInt()
    const val white = 0xFFFFFFFF.toInt()
    const val glass = 0xD9FFFFFF.toInt()
}

fun Context.dp(v: Float) = v * resources.displayMetrics.density
fun Context.dpi(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
val HEAD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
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

/** Full-screen sky with slow clouds. The clouds stop when the phone has animations off. */
class SkyView(c: Context, private var night: Boolean = false) : FrameLayout(c) {
    fun night(n: Boolean) { if (n != night) { night = n; onSizeChanged(width, height, width, height); invalidate() } }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloud = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xDDFFFFFF.toInt() }
    private val moving = ValueAnimator.areAnimatorsEnabled()
    private val t0 = SystemClock.uptimeMillis()
    init { setWillNotDraw(false) }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        p.shader = if (night) LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0xFF1B2C55.toInt(), 0xFF4A3A78.toInt(), Pal.rust), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            else LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(Pal.sky, Pal.skyMid, Pal.sunset), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    }
    override fun onDraw(cv: Canvas) {
        cv.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        if (night) return
        val s = (SystemClock.uptimeMillis() - t0) / 1000f
        fun puff(x0: Float, y: Float, r: Float, speed: Float) {
            val span = width + r * 6
            val x = ((x0 * width + s * speed * context.dp(1f)) % span) - r * 3
            cv.drawOval(x - r * 2.2f, y - r * 0.7f, x + r * 2.2f, y + r * 0.7f, cloud)
            cv.drawOval(x - r * 0.6f, y - r * 1.2f, x + r * 1.2f, y + r * 0.4f, cloud)
        }
        val d = context.dp(1f)
        puff(0.1f, height * 0.13f, 20 * d, 4f); puff(0.7f, height * 0.22f, 24 * d, 2.6f); puff(0.35f, height * 0.36f, 16 * d, 3.4f)
        if (moving) postInvalidateDelayed(60)
    }
}
