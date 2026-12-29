package com.owo.drop

// THE SILVER PIN BAR (STAR, 2026-12-28): OWO flies along the runway towards the next keepsake, one friend at a time.
// Under 5 friends the pin waits at the end; from 5 the pin is where he took off and the Gold Crown waits; at 20 he has landed.
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.sin

class PinBar(c: Context, private val friends: Int) : View(c) {
    private val goal = if (friends < 5) 5 else 20
    private val frac = (friends / goal.toFloat()).coerceIn(0f, 1f)
    private val u = c.dp(1f); private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val r = RectF()
    private val pilot = Pilot(c); private val moving = ValueAnimator.areAnimatorsEnabled()
    private var at = if (moving) 0f else 1f; private val t0 = System.nanoTime()
    private fun art(id: Int, got: Boolean) = c(id).apply { if (!got) { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }); alpha = 120 } }
    private fun c(id: Int) = context.getDrawable(id)!!.mutate()
    private val next = if (friends < 5) art(R.drawable.keepsake_pin, false) else art(R.drawable.keepsake_crown, friends >= 20)
    private val won = if (friends >= 5) art(R.drawable.keepsake_pin, true) else null
    private val fly = ValueAnimator.ofFloat(0f, 1f).apply { duration = 1500; startDelay = 250; interpolator = android.view.animation.DecelerateInterpolator(1.6f); addUpdateListener { at = it.animatedValue as Float } }
    init { contentDescription = "$friends of $goal friends to your ${if (friends < 5) "Silver Pin" else "Gold Crown"}" }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (moving) fly.start() }
    override fun onDetachedFromWindow() { fly.cancel(); super.onDetachedFromWindow() }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (74 * u).toInt())
    override fun onDraw(cv: Canvas) {
        val t = (System.nanoTime() - t0) / 1e9f; val y = 46 * u; val art = 42 * u
        val x0 = if (won != null) art + 8 * u else 6 * u; val x1 = width - art - 8 * u; val h = 5 * u
        val room = x1 - x0; val head = x0 + room * frac * at
        // the runway, and what he has flown so far
        p.shader = null; p.style = Paint.Style.FILL; p.color = Pal.track; r.set(x0, y - h, x1, y + h); cv.drawRoundRect(r, h, h, p)
        if (head > x0 + 1) { p.shader = LinearGradient(x0, 0f, x1, 0f, intArrayOf(Pal.peach, Pal.orange, Pal.RUST), null, Shader.TileMode.CLAMP); r.set(x0, y - h, maxOf(head, x0 + 2 * h), y + h); cv.drawRoundRect(r, h, h, p); p.shader = null }
        // one light per friend (every fifth on the long way to the crown)
        val steps = if (goal == 5) 5 else 4
        for (i in 1 until steps) { val x = x0 + room * i / steps; p.color = if (x <= head) Pal.WHITE else Pal.ink2; p.alpha = if (x <= head) 230 else 90; cv.drawCircle(x, y, 1.8f * u, p) }
        p.alpha = 255
        // the keepsakes
        fun put(d: android.graphics.drawable.Drawable, x: Float) { d.setBounds(x.toInt(), (y - art / 2).toInt(), (x + art).toInt(), (y + art / 2).toInt()); d.draw(cv) }
        won?.let { put(it, 0f) }; put(next, width - art)
        // OWO, a little above the runway, nose up while he climbs
        val k = 0.92f * u; val px = (x0 + room * frac * at).coerceIn(x0 + 26 * k, x1 - 20 * k)
        cv.save(); cv.translate(px, y - 19 * u + (if (moving) sin(t * 2.6f) * 1.6f * u else 0f)); cv.rotate(if (at < 1f && frac > 0f) -7f * (1f - at) else 0f); cv.scale(k, k); pilot.sketch(cv, if (moving) t else 1f); cv.restore()
        if (moving && isShown) postInvalidateOnAnimation()
    }
}
