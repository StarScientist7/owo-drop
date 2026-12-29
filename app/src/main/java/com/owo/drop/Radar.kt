package com.owo.drop

// THE RADAR (STAR, 2026-12-28: "when I tap Drop I should first see available devices, like that animation Xender uses").
// Rings, a turning beam, this phone in the middle, and everyone with DROP open popping up around it. The devices are real
// buttons (not drawings), so they can be tapped, read aloud and never miss a touch.
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SweepGradient
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** one thing to drop to: a phone (direct and/or on this Wi-Fi) or a computer (on this Wi-Fi) */
class Dev(val id: String, val name: String, val pc: Boolean, val lan: Lan.Peer?, val near: Nearby.Phone?) {
    companion object {
        fun all(): List<Dev> {
            val lan = Lan.nearby(); val near = Nearby.list()
            return near.map { n -> Dev(n.id, n.name, false, lan.firstOrNull { it.id.take(12) == n.id }, n) } +
                lan.filter { p -> near.none { it.id == p.id.take(12) } }.map { Dev(it.id.take(12).ifBlank { it.ip }, it.name, it.kind == "pc", it, null) }
        }
    }
}

class RadarView(c: Context, private val onTap: (Dev) -> Unit) : FrameLayout(c) {
    companion object { const val ROOM = 6; private val SLOTS = floatArrayOf(-60f, 120f, 0f, 180f, -120f, 60f) }   // opposite sides first, so names never touch
    private val d = resources.displayMetrics.density
    private val still = Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d }
    private val beam = Paint(Paint.ANTI_ALIAS_FLAG); private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mx = Matrix(); private var sweep: SweepGradient? = null
    private val t0 = System.currentTimeMillis()
    private val slotOf = LinkedHashMap<String, Int>()          // a device keeps its place while it is here
    private val blips = HashMap<String, View>(); private val names = HashMap<String, String>()
    private var latest = HashMap<String, Dev>()

    init {
        setWillNotDraw(false); clipChildren = false; clipToPadding = false
        addView(FrameLayout(c).apply { background = c.round(Pal.dropCard, 99f, 0x40FFFFFF, 1.5f); elevation = 4 * d
            addView(Icon(c, "plane", Pal.WHITE, 24), LayoutParams(-2, -2, Gravity.CENTER)) }, LayoutParams((54 * d).toInt(), (54 * d).toInt(), Gravity.CENTER))
    }
    override fun onMeasure(w: Int, h: Int) {
        val s = min(MeasureSpec.getSize(w), (330 * d).toInt()); val e = MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY)
        super.onMeasure(e, e)
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val c0 = alpha(Pal.orange, 0f)
        sweep = SweepGradient(w / 2f, h / 2f, intArrayOf(c0, c0, alpha(Pal.orange, 0.42f)), floatArrayOf(0f, 0.72f, 1f))
        blips.forEach { (id, v) -> place(v, slotOf[id] ?: 0) }
    }
    private fun turn() = if (still) 300f else (System.currentTimeMillis() - t0) % 3600 / 3600f * 360f
    override fun onDraw(cv: Canvas) {
        val x = width / 2f; val y = height / 2f; val r = width / 2f - 2 * d
        fill.color = alpha(Pal.dropCard, if (Pal.dark) 0.20f else 0.08f); cv.drawCircle(x, y, r, fill)
        for (i in 1..3) { ring.color = alpha(Pal.navy, if (Pal.dark) 0.22f else 0.20f); cv.drawCircle(x, y, r * i / 3f, ring) }
        val a = turn()
        sweep?.let { mx.setRotate(a, x, y); it.setLocalMatrix(mx); beam.shader = it; cv.drawCircle(x, y, r, beam) }
        // a device glows as the beam passes it
        for ((id, s) in slotOf) { if (id !in blips) continue
            val behind = ((a - SLOTS[s] + 720f) % 360f) / 360f
            val g = if (still) 0.4f else (1f - behind * 2.2f).coerceAtLeast(0.12f)
            val (bx, by) = at(s); fill.color = alpha(Pal.orange, 0.45f * g); cv.drawCircle(bx, by - 12 * d, (27 + 7 * g) * d, fill) }
        if (!still) postInvalidateOnAnimation()
    }
    private fun at(slot: Int): Pair<Float, Float> { val t = SLOTS[slot] * PI.toFloat() / 180f; val r = width / 2f * 0.66f; return width / 2f + r * cos(t) to height / 2f + r * sin(t) }
    private fun place(v: View, slot: Int) { if (width == 0) return
        val (x, y) = at(slot); v.translationX = x - 44 * d; v.translationY = y - 36 * d }

    /** shows [list]; returns the ones there was no room for (they go in a list under the radar) */
    fun show(list: List<Dev>): List<Dev> {
        latest = HashMap(list.associateBy { it.id })
        (slotOf.keys - latest.keys).toList().forEach { id -> slotOf.remove(id); names.remove(id); blips.remove(id)?.let { v -> v.animate().alpha(0f).setDuration(250).withEndAction { removeView(v) }.start() } }
        val over = ArrayList<Dev>()
        for (dv in list) {
            if (dv.id !in slotOf) { val free = SLOTS.indices.firstOrNull { it !in slotOf.values }; if (free == null) { over += dv; continue }; slotOf[dv.id] = free }
            if (names[dv.id] == dv.name) continue
            blips.remove(dv.id)?.let { removeView(it) }; names[dv.id] = dv.name
            val v = blip(dv); blips[dv.id] = v; addView(v, LayoutParams((88 * d).toInt(), (76 * d).toInt())); place(v, slotOf[dv.id]!!)
            if (!still) { v.scaleX = 0.2f; v.scaleY = 0.2f; v.alpha = 0f; v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(420).setInterpolator(OvershootInterpolator()).start() }
        }
        return over
    }
    private fun blip(dv: Dev) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isClickable = true; isFocusable = true; contentDescription = "Drop to ${dv.name}"
        addView(TextView(context).apply { text = if (dv.pc) "💻" else "📱"; textSize = 21f; gravity = Gravity.CENTER; background = context.round(Pal.WHITE, 99f, Pal.orange, 2f) }, LinearLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt()))
        addView(TextView(context).apply { text = dv.name; textSize = 12f; typeface = HEAD; setTextColor(Pal.navy); gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, (3 * d).toInt(), 0, 0) }, LinearLayout.LayoutParams(-1, -2))
        setOnClickListener { latest[dv.id]?.let(onTap) }
    }
}
