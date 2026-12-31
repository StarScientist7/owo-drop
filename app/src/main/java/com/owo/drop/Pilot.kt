package com.owo.drop

// OWO, the pilot edition. Same OWO as in TIK, Buzz, Planner and Volt (two round "O" eyes, a "w" mouth),
// here with goggles on his forehead and a red scarf, flying a little orange biplane. Drawn in code.
// Lives in a "stage" (the sky box on Home, or his own strip on other screens). Every 8-15 s he does an act:
//   skywriting ("OWO" or a heart in smoke), loop-de-loop, barrel roll, supply drop (a crate on a parachute
//   lands on the Drop card; tap it), banner tow, refuelling stop on the Catch card (hops out, wipes his
//   goggles), and at night: nav lights on, then a nap on a cloud.
// Tap him: a loop. Drag him: you fly the plane. While files move he carries a crate; when they land: a victory roll.
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class Pilot(c: Context) : View(c) {
    private val u = c.dp(1f)
    private val k = 1.32f                       // plane scale (in dp units)
    private val moving = ValueAnimator.areAnimatorsEnabled()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = HEAD; textAlign = Paint.Align.CENTER }
    private val path = Path()
    private val PIf = PI.toFloat()

    private var stageOf: (() -> RectF?)? = null
    private var padsOf: (() -> List<RectF>)? = null
    /** stage = where he flies; pads = [Drop card, Catch card] tops he can land on (Home only) */
    fun scene(stage: () -> RectF?, pads: () -> List<RectF>) { stageOf = stage; padsOf = pads }
    private fun stage(): RectF = stageOf?.invoke()?.takeIf { it.width() > 40 * u } ?: RectF(0f, 0f, width.toFloat(), height.toFloat())
    private fun pads() = padsOf?.invoke().orEmpty()

    // ---- the plane ----
    private var x = -1f; private var y = 0f
    private var a = 0f                          // heading (radians, screen coords: +y is down)
    private var face = 1f                       // 1 = drawn facing right
    private var sp = 0f                         // speed px/s
    private var spin = 0f                       // propeller phase
    private var tx = 0f; private var ty = 0f    // cruise waypoint
    private var mode = "cruise"                 // cruise, loop, path, land, out, takeoff, drag, nap, banner
    private var roll = -1f                      // barrel roll progress 0..1
    private var loopLeft = 0f
    private var lockFace = false
    private var t = 0f; private var last = 0L; private var modeT = 0f
    private var nextAct = 7f
    // ---- 2.5D: banking into turns, flying far away (behind his clouds), a shadow, shading ----
    private var bank = 0f; private var prevA = 0f
    private var z = 0f; private var zTo = 0f; private var farIn = 9f
    private var cloudDrift = 0f
    private val bodyShade = LinearGradient(0f, -6f, 0f, 6f, intArrayOf(0xFFFFB27D.toInt(), Pal.orange, 0xFFD9622B.toInt()), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    private val wingShade = LinearGradient(0f, -14f, 0f, -10f, intArrayOf(Pal.WHITE, 0xFFD6E4EE.toInt()), null, Shader.TileMode.CLAMP)
    private val goldWing = LinearGradient(0f, -14f, 0f, -10f, intArrayOf(0xFFFFF1B0.toInt(), 0xFFE8B23A.toInt()), null, Shader.TileMode.CLAMP)   // First Class
    private val propShine = RadialGradient(21.2f, 0f, 10f, intArrayOf(0x66FFFFFF, 0x228AA3B5, 0x00000000), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
    private var throttle = 0.65f; private var throttleTo = 0.65f; private var throttleIn = 3f   // he takes it easy sometimes
    private var night = false

    // ---- props ----
    private class Puff(var x: Float, var y: Float, val r: Float, val life: Float, val color: Int, var age: Float = 0f, val vx: Float = 0f, val vy: Float = 0f, val grow: Float = 0.6f)
    private val puffs = ArrayList<Puff>()
    private var puffEvery = 0f
    private class Bit(val x: Float, var y: Float, val glyph: String, val color: Int, val life: Float, var age: Float = 0f)
    private val bits = ArrayList<Bit>()
    private var writePts: List<Triple<Float, Float, Boolean>> = emptyList(); private var writeI = 0
    private var lastPx = 0f; private var lastPy = 0f
    private var crate: RectF? = null; private var crateLanded = -1f; private var crateVx = 0f
    private var bannerText = ""
    private var landFrom = 0f to 0f; private var landTo = 0f to 0f
    private var speech = ""; private var speechT = -1f
    private var carrying = false; private var carrySpeed = 0f
    private var dragging = false; private var pressed = false; private var downX = 0f; private var downY = 0f; private var lastFx = 0f; private var lastFy = 0f
    private var napCloud = 0f to 0f

    init { contentDescription = "OWO flying his little plane" }
    /** test builds only: run every act in a row */
    var demo = false; private var demoI = 0
    /** Party Drop: confetti trail and a party banner */
    var party = false; var partyName = ""
    private val confetti = intArrayOf(0xFFFFE08A.toInt(), 0xFF8FD3FF.toInt(), 0xFFFF9CB0.toInt(), 0xFFB9F6CA.toInt(), Pal.orange)

    // ------------------------------------------------------------------ API for the screens
    /** files are moving: he carries a crate; speedFrac 0..1 makes his trail longer */
    fun carry(on: Boolean, speedFrac: Float) { carrying = on; carrySpeed = speedFrac.coerceIn(0f, 1f) }
    /** files landed: victory roll and smoke fireworks */
    fun victory() {
        if (!moving) return
        if (mode != "cruise") toCruise()
        roll = 0f; say(OwoLines.landed())
        val cs = intArrayOf(Pal.orange, Pal.sky, 0xFFE5484D.toInt(), 0xFFFFD166.toInt())
        for (b in 0 until 3) postDelayed({ burst(x + (Random.nextFloat() - 0.5f) * 80 * u, y - 30 * u - Random.nextFloat() * 20 * u, cs[Random.nextInt(cs.size)]) }, b * 260L)
    }
    /** the flight itself: from the phone on the left to the one on the right, and he is as far as the files are. part < 0 = no flight */
    fun route(part: Float, from: String = "", to: String = "", pic: android.graphics.Bitmap? = null, stuck: Boolean = false) {
        if (part >= 0 && (way < 0 || part < way - 0.3f)) seen = part; way = part.coerceAtMost(1f); wayFrom = from; wayTo = to; wayPic = pic; wayStuck = stuck }
    private var way = -1f; private var seen = 0f; private var wayFrom = ""; private var wayTo = ""; private var wayPic: android.graphics.Bitmap? = null; private var wayStuck = false
    /** a point of the arc, f = 0..1 */
    private fun wayX(st: RectF, f: Float) = st.left + 24 * u + (st.width() - 48 * u) * f
    private fun wayY(st: RectF, f: Float) = st.top + st.height() * 0.66f - sin(f * PIf) * st.height() * 0.38f
    /** his face, for the file tiles */
    fun face(cv: Canvas, cx: Float, cy: Float, r: Float) { t = 1f; cv.save(); cv.translate(cx, cy); cv.scale(r / 6.6f, r / 6.6f); drawHead(cv, 0f, 0f, 6.6f, false); cv.restore() }
    fun say(s: String) { if (s.isNotBlank()) { speech = s; speechT = 0f } }

    // ------------------------------------------------------------------ the clock
    override fun onDraw(cv: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now; t += dt
        val st = stage()
        if (x < 0) { if (stageOf != null && stageOf?.invoke() == null) { if (moving) postInvalidateOnAnimation(); return }; place(st) }
        if (moving) step(dt, st)
        drawWorld(cv)
        if (moving && isShown) postInvalidateOnAnimation()
    }

    private fun place(st: RectF) {
        x = st.left + st.width() * 0.3f; y = st.top + st.height() * 0.45f; a = 0f; sp = 78 * u
        night = Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it >= 19 || it < 6 }
        pickWaypoint(st)
    }
    private fun pickWaypoint(st: RectF) {
        val m = 34 * u
        // the next point is well to the side, so he cruises across instead of circling on the spot
        var nx = 0f
        for (i in 0 until 6) { nx = st.left + m + Random.nextFloat() * (st.width() - 2 * m).coerceAtLeast(1f); if (abs(nx - x) > st.width() * 0.35f) break }
        tx = nx
        ty = st.top + m * 0.8f + Random.nextFloat() * (st.height() - 1.8f * m).coerceAtLeast(1f)
    }

    private fun step(dt: Float, st: RectF) {
        modeT += dt
        if (way >= 0) seen += (way - seen) * minOf(1f, dt * 1.6f)
        if (mode == "cruise" && carrying && way >= 0) { mode = "route"; modeT = 0f; roll = -1f } else if (mode == "route" && (!carrying || way < 0)) toCruise()
        if (dt > 0) {
            var w = a - prevA; while (w > PIf) w -= 2 * PIf; while (w < -PIf) w += 2 * PIf
            val want = if (mode == "cruise" || mode == "banner" || mode == "path" || mode == "drag") (w / dt / 2.2f).coerceIn(-1f, 1f) * face else 0f
            bank += (want - bank) * minOf(1f, dt * 4f)
        }
        prevA = a
        cloudDrift += dt
        // now and then he flies off into the distance, passing behind his clouds, then comes back
        farIn -= dt
        if (farIn <= 0) { if (zTo > 0) { zTo = 0f; farIn = 10f + Random.nextFloat() * 10f } else if (mode == "cruise" && !carrying) { zTo = 0.6f; farIn = 5f; fgClouds(st).randomOrNull()?.let { ty = it.second; tx = it.first } } else farIn = 3f }
        if (mode != "cruise") zTo = 0f
        z += (zTo - z) * minOf(1f, dt * 1.2f)
        spin += dt * (if (mode == "out" || mode == "nap") 4f else 22f + 30f * (sp / (78 * u)).coerceIn(0f, 1.4f))
        when (mode) {
            "route" -> {      // swaying a little where the files are; going round and round while nothing moves
                val f = 0.07f + seen * 0.86f; val gx = wayX(st, f) + (if (wayStuck) cos(t * 1.7f) * 30 * u else sin(t * 0.8f) * 7 * u); val gy = wayY(st, f) - 12 * u + (if (wayStuck) sin(t * 1.7f) * 15 * u else sin(t * 1.3f) * 4 * u)
                val ox = x; val oy = y; val g = minOf(1f, dt * (if (wayStuck) 4f else 2.2f)); x += (gx - x) * g; y += (gy - y) * g
                if (dt > 0) { val v = hypot(x - ox, y - oy) / dt; sp += (maxOf(v, 60 * u) - sp) * minOf(1f, dt * 3f)
                    val far = hypot(gx - x, gy - y) > 14 * u
                    a = turnTo(a, if (wayStuck || far) atan2(y - oy, x - ox) else -cos(f * PIf) * 0.22f + sin(t * 1.3f) * 0.06f, 3.2f * dt); face = if (cos(a) >= 0) 1f else -1f }
            }
            "cruise", "banner" -> {
                throttleIn -= dt
                if (throttleIn <= 0) { throttleIn = 4f + Random.nextFloat() * 5f; throttleTo = listOf(0.42f, 0.42f, 0.65f, 0.65f, 1f).random() }
                throttle += (throttleTo - throttle) * minOf(1f, dt * 0.8f)
                val base = 78 * u * when { carrying -> 1.2f + carrySpeed * 0.5f; mode == "banner" -> 0.5f; else -> throttle }
                sp += (base - sp) * minOf(1f, dt * 2f)
                if (mode == "banner") {
                    val want = if (face > 0) 0f else PIf
                    a = turnTo(a, want, 2.5f * dt)
                    if ((face > 0 && x > st.right - 30 * u) || (face < 0 && x < st.left + 30 * u)) { mode = "cruise"; pickWaypoint(st) }
                } else {
                    // stay inside the stage: steer back when near the edges
                    if (hypot(tx - x, ty - y) < 22 * u || tx !in st.left..st.right || ty !in st.top..st.bottom) pickWaypoint(st)
                    // fly like a plane: mostly level, gentle climbs and dives (no falling-leaf flips)
                    val lost = y < st.top - 20 * u || y > st.bottom + 20 * u || x < st.left - 40 * u || x > st.right + 40 * u
                    val pitch = atan2(ty - y, abs(tx - x)).let { if (lost) it else it.coerceIn(-0.42f, 0.42f) }
                    a = turnTo(a, if (tx >= x) pitch else PIf - pitch, 2.1f * dt)
                }
                move(dt)
                if (!carrying && !dragging) actClock(dt, st)
            }
            "loop" -> {
                a -= face * (2 * PIf / 1.5f) * dt; loopLeft -= (2 * PIf / 1.5f) * dt
                move(dt)
                if (loopLeft <= 0) toCruise()
            }
            "path" -> {
                val (px, py, smoke) = writePts.getOrNull(writeI) ?: run { toCruise(); return }
                if (writeI == 0) {                       // fly to the start of the writing
                    sp = 92 * u; a = turnTo(a, atan2(py - y, px - x), 4f * dt); move(dt)
                    if (hypot(px - x, py - y) < 10 * u || modeT > 6f) { writeI = 1; x = px; y = py }
                } else {                                 // trace the letters exactly, smoke at an even spacing
                    var go = 95 * u * dt
                    while (go > 0) {
                        val (qx, qy, sm) = writePts.getOrNull(writeI) ?: break
                        val d = hypot(qx - x, qy - y)
                        if (d <= go) { x = qx; y = qy; go -= d; writeI++ } else { x += (qx - x) / d * go; y += (qy - y) / d * go; go = 0f }
                        a = turnTo(a, atan2(qy - y, qx - x).takeIf { d > 0.5f } ?: a, 9f * dt)
                        if (sm) { val dd = hypot(x - lastPx, y - lastPy); if (dd > 2.6f * u) { puffs += Puff(x, y, 2.6f * u, 5.5f, 0xF2FFFFFF.toInt(), grow = 0.12f); lastPx = x; lastPy = y } }
                        else { lastPx = x; lastPy = y }
                    }
                    if (writeI >= writePts.size) toCruise()
                }
                if (modeT > 20f) toCruise()
            }
            "land" -> {
                val f = (modeT / 1.8f).coerceAtMost(1f); val e = 1 - (1 - f) * (1 - f)
                val pad = pads().getOrNull(1)
                if (pad != null) landTo = (pad.left + pad.width() * 0.42f) to (pad.top - 10 * u * k)
                x = landFrom.first + (landTo.first - landFrom.first) * e; y = landFrom.second + (landTo.second - landFrom.second) * e
                face = 1f; a = -0.12f * (1 - f); sp = 60 * u * (1 - f)
                if (f >= 1f) { mode = "out"; modeT = 0f; sp = 0f; a = 0f }
            }
            "out" -> {
                pads().getOrNull(1)?.let { y = it.top - 10 * u * k; x = it.left + it.width() * 0.42f }
                if (modeT in 1.6f..1.7f && bits.none { it.glyph == "✦" }) repeat(3) { bits += Bit(x + 30 * u + Random.nextFloat() * 10 * u, y - 18 * u, "✦", 0xFFFFD166.toInt(), 0.9f) }
                if (modeT > 3.4f) { mode = "takeoff"; modeT = 0f }
            }
            "takeoff" -> {
                sp = (sp + 140 * u * dt).coerceAtMost(95 * u); face = 1f
                a = if (modeT < 0.5f) 0f else turnTo(a, -0.55f, 1.5f * dt)
                move(dt)
                if (modeT > 1.8f) { toCruise(); tx = st.right - 40 * u; ty = st.top + st.height() * 0.4f }
            }
            "nap" -> {
                x = napCloud.first; y = napCloud.second - 9 * u; a = 0f; sp = 0f
                if ((t * 10).toInt() % 14 == 0 && bits.count { it.glyph == "z" } < 3 && Random.nextInt(8) == 0) bits += Bit(x - 10 * u, y - 18 * u, "z", Pal.navy, 1.8f)
                if (modeT > 12f) { mode = "takeoff"; modeT = 0f; sp = 20 * u }
            }
            "drag" -> { spin += dt * 30f }
        }
        if (roll >= 0) { roll += dt / 0.9f; if (roll >= 1f) roll = -1f }
        if (!lockFace && mode != "land" && mode != "out" && mode != "nap") { val cx = cos(a); if (abs(cx) > 0.05f) face = if (cx > 0) 1f else -1f }
        // trail
        if (mode == "cruise" || mode == "banner" || mode == "takeoff" || mode == "loop" || mode == "route") {
            puffEvery -= dt
            if (puffEvery <= 0) {
                puffEvery = if (carrying) 0.03f else if (sp < 45 * u) 0.18f else 0.09f
                val life = if (carrying) 0.7f + carrySpeed * 1.4f else 0.6f
                if (party) { puffEvery = 0.05f; puffs += Puff(x - cos(a) * 24 * u * k, y - sin(a) * 24 * u * k, 2.2f * u, 1.4f, confetti[Random.nextInt(confetti.size)], vy = 14 * u, grow = 0f) }
                else puffs += Puff(x - cos(a) * 24 * u * k, y - sin(a) * 24 * u * k, (if (carrying) 2.6f else 1.8f) * u, life, 0x99FFFFFF.toInt())
            }
        }
        // crate on its parachute
        crate?.let { cr ->
            if (crateLanded < 0) {
                val pad = pads().getOrNull(0) ?: RectF(st.centerX() - 60 * u, st.bottom - 2 * u, st.centerX() + 60 * u, st.bottom)
                val dy = 40 * u * dt; cr.offset(sin(t * 2.4f) * 10 * u * dt, dy)
                if (cr.bottom >= pad.top) { cr.offset(0f, pad.top - cr.bottom); crateLanded = 0f }
            } else {
                pads().getOrNull(0)?.let { pad -> cr.offset(0f, pad.top - cr.bottom) }
                crateLanded += dt; if (crateLanded > 9f) crate = null
            }
        }
        puffs.forEach { it.age += dt; it.x += it.vx * dt; it.y += it.vy * dt }; puffs.removeAll { it.age >= it.life }
        if (puffs.size > 900) puffs.subList(0, puffs.size - 900).clear()
        bits.forEach { it.age += dt; it.y -= 14 * u * dt }; bits.removeAll { it.age >= it.life }
        if (speechT >= 0) { speechT += dt; if (speechT > 2.6f + speech.length * 0.05f) speechT = -1f }
    }

    private fun move(dt: Float) { val f = 1f - 0.35f * z; x += cos(a) * sp * f * dt; y += sin(a) * sp * f * dt }
    /** his own two clouds (centre x, y, half-width), drifting slowly through the stage */
    private fun fgClouds(st: RectF): List<Triple<Float, Float, Float>> = listOf(0.18f to 0.36f, 0.68f to 0.72f).mapIndexed { i, (fx, fy) ->
        val span = st.width() + 120 * u
        val cx = st.left - 60 * u + ((fx * span + cloudDrift * (5f + i * 2f) * u) % span)
        Triple(cx, st.top + st.height() * fy, (if (i == 0) 34f else 42f) * u)
    }
    private fun turnTo(from: Float, to: Float, max: Float): Float {
        var d = to - from
        while (d > PIf) d -= 2 * PIf
        while (d < -PIf) d += 2 * PIf
        return from + d.coerceIn(-max, max)
    }
    private fun toCruise() { mode = "cruise"; modeT = 0f; lockFace = false; pickWaypoint(stage()) }

    // ------------------------------------------------------------------ acts
    private fun actClock(dt: Float, st: RectF) {
        nextAct -= dt
        if (nextAct > 0) return
        nextAct = 8f + Random.nextFloat() * 7f
        val acts = mutableListOf("write", "loop", "roll", "drop", "banner")
        if (pads().size >= 2) acts += "refuel"
        if (night) { acts += "nap"; acts += "nap" }
        val pick = if (demo) { nextAct = 3.5f; listOf("write", "banner", "drop", "loop", "roll", "refuel", "nap")[demoI++ % 7] } else acts.random()
        when (pick) {
            "write" -> startWrite(st)
            "loop" -> startLoop(st)
            "roll" -> roll = 0f
            "drop" -> if (crate == null) startDrop()
            "banner" -> { mode = "banner"; modeT = 0f; bannerText = if (party) (partyName.ifBlank { "PARTY DROP" }.uppercase() + "!").take(28) else OwoLines.banner(context); face = if (x < st.centerX()) 1f else -1f; lockFace = true }
            "refuel" -> { mode = "land"; modeT = 0f; landFrom = x to y; face = 1f }
            "nap" -> { mode = "nap"; modeT = 0f; face = 1f; lockFace = false; napCloud = (st.right - 70 * u) to (st.top + st.height() * 0.42f) }
        }
    }
    private fun startLoop(st: RectF) {
        if (y - 50 * u < st.top) { roll = 0f; return }
        mode = "loop"; modeT = 0f; loopLeft = 2 * PIf; lockFace = true
    }
    private fun startDrop() {
        // he flies over the Drop card (or the middle of his strip) and lets a crate go
        val pad = pads().getOrNull(0)
        val dropX = pad?.centerX() ?: stage().centerX()
        tx = dropX; ty = stage().top + stage().height() * 0.35f
        postDelayed(object : Runnable { override fun run() {
            if (mode != "cruise") return
            if (abs(x - dropX) < 30 * u) { crate = RectF(x - 8 * u, y + 8 * u, x + 8 * u, y + 22 * u); crateLanded = -1f }
            else if (crate == null) { tx = dropX; postDelayed(this, 120) }
        } }, 200)
    }
    private fun startWrite(st: RectF) {
        val w = minOf(st.width() * 0.62f, 190 * u); val h = minOf(st.height() * 0.32f, 44 * u)
        val left = st.centerX() - w / 2; val top = st.top + st.height() * 0.12f
        val pts = ArrayList<Triple<Float, Float, Boolean>>()
        if (Random.nextInt(3) == 0) {           // a heart
            val cx = st.centerX(); val cy = top + h * 0.55f; val s = h / 30f
            pts += Triple(cx, cy - 5 * s, false)
            for (i in 0..44) { val tt = i / 44f * 2 * PIf; val hx = 16 * sin(tt).let { it * it * it }; val hy = -(13 * cos(tt) - 5 * cos(2 * tt) - 2 * cos(3 * tt) - cos(4 * tt)); pts += Triple(cx + hx * s, cy + hy * s, true) }
        } else {                                // O W O
            val lw = w / 3.6f
            fun o(cx: Float) { pts += Triple(cx, top, false); for (i in 0..40) { val tt = i / 40f * 2 * PIf; pts += Triple(cx - sin(tt) * lw * 0.42f, top + h / 2 - cos(tt) * h / 2, true) } }
            o(left + lw * 0.5f)
            val wx = left + lw * 1.3f
            pts += Triple(wx, top, false)
            for ((fx, fy) in listOf(0.25f to 1f, 0.5f to 0.35f, 0.75f to 1f, 1f to 0f)) pts += Triple(wx + fx * lw, top + fy * h, true)
            o(left + w - lw * 0.5f)
        }
        writePts = pts; writeI = 0; mode = "path"; modeT = 0f
    }
    private fun burst(bx: Float, by: Float, color: Int) {
        for (i in 0 until 16) { val an = i / 16f * 2 * PIf; puffs += Puff(bx, by, 3f * u, 1.1f, color, vx = cos(an) * 60 * u, vy = sin(an) * 60 * u) }
    }

    // ------------------------------------------------------------------ touch
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!moving) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                crate?.let { cr -> if (crateLanded >= 0 && RectF(cr).apply { inset(-16 * u, -16 * u) }.contains(e.x, e.y)) {
                    burst(cr.centerX(), cr.centerY(), Pal.crate); bits += Bit(cr.centerX(), cr.top - 10 * u, OwoLines.crate(context), Pal.navy, 2.6f); crate = null; performClick(); return true } }
                if (hypot(e.x - x, e.y - y) > 34 * u) return false
                pressed = true; downX = e.x; downY = e.y; lastFx = e.x; lastFy = e.y; return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pressed) return false
                if (!dragging && hypot(e.x - downX, e.y - downY) > 10 * u) { dragging = true; parent?.requestDisallowInterceptTouchEvent(true); mode = "drag"; lockFace = false; roll = -1f }
                if (dragging) {
                    val vx = e.x - lastFx; val vy = e.y - lastFy
                    if (hypot(vx, vy) > 1.5f * u) a = turnTo(a, atan2(vy, vx), 0.5f)
                    x = e.x; y = e.y; lastFx = e.x; lastFy = e.y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) { dragging = false; mode = "cruise"; modeT = 0f; sp = 90 * u; a = if (face > 0) -0.6f else PIf + 0.6f; say(OwoLines.whoa()); pickWaypoint(stage()) }
                else if (pressed) {
                    when (mode) {
                        "nap" -> { say(OwoLines.wake()); mode = "takeoff"; modeT = 0f; sp = 20 * u }
                        "cruise", "banner" -> { if (Random.nextInt(3) == 0) say(OwoLines.tap(context)); startLoop(stage()) }
                        else -> {}
                    }
                    performClick()
                }
                pressed = false
            }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    // ------------------------------------------------------------------ drawing
    private fun drawWorld(cv: Canvas) {
        for (pf in puffs) { p.style = Paint.Style.FILL; p.color = pf.color; p.alpha = ((1 - pf.age / pf.life) * (pf.color ushr 24)).toInt().coerceIn(0, 255); cv.drawCircle(pf.x, pf.y, pf.r * (1 + pf.age * pf.grow), p) }
        p.alpha = 255
        if (way >= 0) drawWay(cv, stage())
        if (mode == "nap") drawCloud(cv, napCloud.first, napCloud.second)
        crate?.let { drawCrate(cv, it) }
        if (mode == "banner") drawBanner(cv)
        val st = stage()
        val clouds = if (moving && width > 0) fgClouds(st) else emptyList()
        val behind = z > 0.3f
        if (!behind) { clouds.forEach { drawCloud(cv, it.first, it.second, it.third) }; drawShadow(cv, clouds) }
        cv.save(); cv.translate(x, y)
        val sc = 1f - 0.35f * z; cv.scale(sc, sc)
        if (face > 0) cv.rotate(Math.toDegrees(a.toDouble()).toFloat()) else { cv.scale(-1f, 1f); cv.rotate(Math.toDegrees((PIf - a).toDouble()).toFloat()) }
        if (roll >= 0) cv.scale(1f, cos(roll * 2 * PIf))
        cv.scale(u * k, u * k)
        drawPlane(cv, mode != "out")
        cv.restore()
        if (behind) clouds.forEach { drawCloud(cv, it.first, it.second, it.third) }
        if (mode == "out") drawWalker(cv, x + 32 * u * k, y + 10 * u * k)
        if (carrying && (mode == "cruise" || mode == "route")) {
            val sw = sin(t * 3f) * 4 * u
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * u; p.color = Pal.NAVY
            cv.drawLine(x, y + 8 * u, x + sw, y + 20 * u, p)
            val pic = wayPic?.takeIf { mode == "route" }
            if (pic == null) drawCrate(cv, RectF(x + sw - 7 * u, y + 20 * u, x + sw + 7 * u, y + 32 * u), chute = false)
            else { val b = RectF(x + sw - 17 * u, y + 20 * u, x + sw + 17 * u, y + 46 * u); p.style = Paint.Style.FILL; p.color = Pal.WHITE; cv.drawRoundRect(b, 4 * u, 4 * u, p)      // what is flying right now, like a photo on a string
                b.inset(2 * u, 2 * u); val s = minOf(pic.width / b.width(), pic.height / b.height()); val pw = b.width() * s; val ph = b.height() * s
                cv.drawBitmap(pic, android.graphics.Rect(((pic.width - pw) / 2).toInt(), ((pic.height - ph) / 2).toInt(), ((pic.width + pw) / 2).toInt(), ((pic.height + ph) / 2).toInt()), b, photo) }
        }
        for (b in bits) {
            tp.color = b.color; tp.alpha = ((1 - b.age / b.life) * 255).toInt().coerceIn(0, 255)
            tp.textSize = (if (b.glyph.length > 2) 12f else 13f) * u
            if (b.glyph.length > 2) bubble(cv, b.glyph, b.x, b.y, tp.alpha) else cv.drawText(b.glyph, b.x, b.y, tp)
        }
        tp.alpha = 255
        if (speechT >= 0) bubble(cv, speech, if (mode == "out") x + 32 * u else x, y - 26 * u, 255)
    }

    private val photo = Paint(Paint.FILTER_BITMAP_FLAG)
    /** two phones and the dotted way between them. The dots behind him are lit, and the catching phone fills up */
    private fun drawWay(cv: Canvas, st: RectF) {
        val n = 30; p.style = Paint.Style.FILL
        for (i in 1 until n) { val f = i / n.toFloat(); if (f < 0.07f || f > 0.93f) continue
            val on = f <= 0.07f + seen * 0.86f; p.color = if (on) Pal.orange else Pal.navy; p.alpha = if (on) 255 else 70; cv.drawCircle(wayX(st, f), wayY(st, f), (if (on) 2.3f else 1.7f) * u, p) }
        p.alpha = 255; tp.textSize = 11.5f * u
        for (end in 0..1) { val cx = wayX(st, end.toFloat()); val cy = wayY(st, 0f); val b = RectF(cx - 9 * u, cy - 15 * u, cx + 9 * u, cy + 15 * u)
            p.style = Paint.Style.FILL; p.color = Pal.NAVY; cv.drawRoundRect(b, 4.5f * u, 4.5f * u, p); b.inset(2 * u, 2.5f * u); p.color = Pal.WHITE; cv.drawRoundRect(b, 2.5f * u, 2.5f * u, p)
            val full = if (end == 1) seen else 1f - seen; if (full > 0.01f) { p.color = if (end == 1) Pal.orange else Pal.SKYMID; cv.drawRoundRect(RectF(b.left, b.bottom - b.height() * full, b.right, b.bottom), 2.5f * u, 2.5f * u, p) }
            tp.color = Pal.navy; val s = android.text.TextUtils.ellipsize(if (end == 0) wayFrom else wayTo, android.text.TextPaint(tp), 110 * u, android.text.TextUtils.TruncateAt.END).toString(); val w = tp.measureText(s)
            cv.drawText(s, if (end == 0) maxOf(cx, st.left + w / 2) else minOf(cx, st.right - w / 2), cy + 29 * u, tp) }
    }
    private fun bubble(cv: Canvas, s: String, bx0: Float, by: Float, alpha: Int) {
        tp.textSize = 12.5f * u; tp.color = Pal.NAVY; tp.alpha = alpha
        val w = tp.measureText(s) + 18 * u; val h = 24 * u
        val bx = bx0.coerceIn(w / 2 + 4 * u, width - w / 2 - 4 * u)
        p.style = Paint.Style.FILL; p.color = Pal.WHITE; p.alpha = alpha
        cv.drawRoundRect(bx - w / 2, by - h, bx + w / 2, by, 12 * u, 12 * u, p)
        path.reset(); path.moveTo(bx0.coerceIn(bx - w / 2 + 10 * u, bx + w / 2 - 10 * u) - 5 * u, by - 1); path.lineTo(bx0.coerceIn(bx - w / 2 + 10 * u, bx + w / 2 - 10 * u), by + 6 * u); path.lineTo(bx0.coerceIn(bx - w / 2 + 10 * u, bx + w / 2 - 10 * u) + 5 * u, by - 1); path.close(); cv.drawPath(path, p)
        cv.drawText(s, bx, by - h / 2 + tp.textSize * 0.36f, tp)
        p.alpha = 255; tp.alpha = 255
    }

    /** the biplane, facing right, centred on (0,0), in dp-ish units */
    private fun drawPlane(cv: Canvas, withPilot: Boolean) {
        // banking: the plane leans into the turn (squashes a little, wings slide, belly shows)
        val b = bank.coerceIn(-1f, 1f)
        cv.scale(1f, 1f - 0.3f * abs(b))
        p.style = Paint.Style.FILL
        // scarf flutters behind the pilot
        if (withPilot) {
            p.color = 0xFFE5484D.toInt()
            val w1 = sin(t * 14f) * 2.2f; val w2 = sin(t * 14f + 1.6f) * 2.8f
            path.reset(); path.moveTo(-17f, -5.5f); path.quadTo(-24f, -7f + w1, -31f, -6f + w2); path.lineTo(-30.5f, -3.5f + w2); path.quadTo(-24f, -4.2f + w1, -17f, -3f); path.close(); cv.drawPath(path, p)
        }
        p.color = if (Perk.on) 0xFFC9962A.toInt() else 0xFFE09460.toInt(); cv.drawRoundRect(-9f - b * 2f, 3f, 11f - b * 2f, 6.8f + abs(b) * 1.5f, 2f, 2f, p)   // lower wing (in shade)
        p.color = Pal.RUST
        path.reset(); path.moveTo(-25f, -3f); path.lineTo(-29.5f, -13f); path.lineTo(-23.5f, -13f); path.lineTo(-19f, -4f); path.close(); cv.drawPath(path, p)   // tail fin
        cv.drawRoundRect(-31f, -1.2f, -20f, 1.8f, 1.5f, 1.5f, p)                           // tailplane
        p.shader = bodyShade                                                                 // fuselage, lit from above
        cv.drawRoundRect(-20f, -6f, 17f, 6f, 6f, 6f, p)
        path.reset(); path.moveTo(-19f, -5f); path.lineTo(-28f, -2.6f); path.lineTo(-28f, 1.4f); path.lineTo(-19f, 5f); path.close(); cv.drawPath(path, p)
        p.shader = null
        if (abs(b) > 0.25f) { p.color = 0x55A8481A; cv.drawRoundRect(-18f, 2.5f, 14f, 6f, 3f, 3f, p) }      // belly shows in a bank
        p.color = 0x55FFFFFF; cv.drawRoundRect(-14f, -5.2f, 12f, -3.6f, 1f, 1f, p)                         // shine line
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.3f; p.color = Pal.NAVY; cv.drawLine(-17f, 1.5f, 12f, 1.5f, p)
        // the pilot
        if (withPilot) drawHead(cv, -13.5f, -9.5f, 6.6f, mode == "nap")
        else { p.style = Paint.Style.FILL; p.color = 0x5514324A; cv.drawRoundRect(-19f, -8f, -8f, -5f, 2f, 2f, p) }   // empty seat
        // upper wing + struts
        val wx = b * 3f
        p.style = Paint.Style.FILL; p.shader = if (Perk.on) goldWing else wingShade; cv.drawRoundRect(-6f + wx, -14f, 15f + wx, -10f, 2f, 2f, p); p.shader = null
        if (Perk.on) { p.color = 0xCCFFFFFF.toInt(); val tw = 0.5f + 0.5f * sin(t * 4f); cv.drawCircle(13f + wx, -12f, 0.6f + 0.6f * tw, p) }   // a glint on the gold
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.1f; p.color = Pal.NAVY
        cv.drawLine(-2f + wx, -10f, -2f, -5.5f, p); cv.drawLine(11f + wx, -10f, 11f, -5.5f, p)
        // nose + propeller
        p.style = Paint.Style.FILL; p.color = Pal.NAVY; cv.drawCircle(17f, 0f, 4.4f, p)
        if (mode == "out" || mode == "nap" || !moving) { p.color = 0xFF8AA3B5.toInt(); cv.drawRoundRect(20f, -9f, 22.4f, 9f, 1.2f, 1.2f, p) }
        else {
            p.shader = propShine; cv.drawOval(19.2f, -10f, 23.2f, 10f, p); p.shader = null
            val hgt = 9f * abs(cos(spin)) + 1.5f; p.color = 0xFF8AA3B5.toInt(); cv.drawRoundRect(20f, -hgt, 22.4f, hgt, 1.2f, 1.2f, p)
        }
        // wheels
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.1f; p.color = Pal.NAVY; cv.drawLine(4f, 5f, 6f, 9.5f, p)
        p.style = Paint.Style.FILL; cv.drawCircle(6f, 10f, 2.6f, p)
        // night: navigation lights
        if ((night || Pal.dark) && moving) { p.color = if (((t * 2).toInt() % 2) == 0) 0xFFFF4D4D.toInt() else 0x55FF4D4D; cv.drawCircle(15f, -12f, 1.4f, p); p.color = 0xFF4DFF88.toInt(); cv.drawCircle(-5f, -12f, 1.4f, p) }
    }

    /** just OWO in his plane, for others to place (the Silver Pin bar): 0,0 is its middle, in dp */
    fun sketch(cv: Canvas, time: Float) { t = time; spin = time * 40f; drawPlane(cv, true) }

    /** OWO's face: round O eyes, a w mouth, goggles up on the forehead */
    private fun drawHead(cv: Canvas, cx: Float, cy: Float, r: Float, asleep: Boolean, gogglesDown: Boolean = false) {
        p.style = Paint.Style.FILL; p.color = Pal.WHITE; cv.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.6f; p.color = 0x3314324A; cv.drawCircle(cx, cy, r, p)
        val ex = r * 0.34f; val ey = cy - r * 0.08f
        p.color = Pal.NAVY
        if (asleep) { p.strokeWidth = 1f; cv.drawLine(cx - ex * 1.6f, ey, cx - ex * 0.4f, ey, p); cv.drawLine(cx + ex * 0.4f, ey, cx + ex * 1.6f, ey, p) }
        else if (!gogglesDown) {
            val blink = (t % 4.3f) < 0.12f
            if (blink) { p.strokeWidth = 1f; cv.drawLine(cx - ex * 1.5f, ey, cx - ex * 0.5f, ey, p); cv.drawLine(cx + ex * 0.5f, ey, cx + ex * 1.5f, ey, p) }
            else { p.strokeWidth = 1.05f; cv.drawCircle(cx - ex + r * 0.08f, ey, r * 0.2f, p); cv.drawCircle(cx + ex + r * 0.08f, ey, r * 0.2f, p) }
        }
        // w mouth
        p.strokeWidth = 0.9f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        val my = cy + r * 0.36f; val mw = r * 0.22f; val mx = cx + r * 0.08f
        path.reset(); path.moveTo(mx - 2 * mw, my); path.lineTo(mx - mw, my + mw); path.lineTo(mx, my); path.lineTo(mx + mw, my + mw); path.lineTo(mx + 2 * mw, my); cv.drawPath(path, p)
        p.style = Paint.Style.FILL; p.color = 0x88FFB3A1.toInt(); cv.drawCircle(cx - r * 0.62f, cy + r * 0.25f, r * 0.15f, p); cv.drawCircle(cx + r * 0.72f, cy + r * 0.25f, r * 0.15f, p)
        // goggles
        val gy = if (gogglesDown) ey else cy - r * 0.62f
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f; p.color = Pal.NAVY; cv.drawLine(cx - r, gy, cx + r, gy, p)
        for (gx in floatArrayOf(cx - ex + r * 0.08f, cx + ex + r * 0.08f)) {
            p.style = Paint.Style.FILL; p.color = Pal.SKYMID; cv.drawCircle(gx, gy, r * 0.27f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 0.9f; p.color = Pal.NAVY; cv.drawCircle(gx, gy, r * 0.27f, p)
        }
    }

    /** OWO out of the plane on the Catch card, wiping his goggles */
    private fun drawWalker(cv: Canvas, wx: Float, ground: Float) {
        cv.save(); cv.translate(wx, ground); cv.scale(u * k, u * k)
        val hop = if (modeT < 0.4f) -abs(sin(modeT * 8f)) * 4f else if (modeT > 3.0f) -abs(sin((modeT - 3f) * 8f)) * 4f else 0f
        p.style = Paint.Style.FILL; p.color = Pal.NAVY; cv.drawOval(-5f, -2f + hop, -1f, 0.5f + hop, p); cv.drawOval(1f, -2f + hop, 5f, 0.5f + hop, p)
        p.color = 0xFFE5484D.toInt(); cv.drawRoundRect(-5f, -11f + hop, 5f, -8.6f + hop, 1.2f, 1.2f, p)
        val wiping = modeT in 0.6f..1.6f
        drawHead(cv, 0f, -9f + hop, 8f, false, gogglesDown = wiping)
        if (wiping) {   // a little cloth rubbing the goggles
            val wob = sin(modeT * 26f) * 2.5f
            p.style = Paint.Style.FILL; p.color = Pal.WHITE; cv.drawRoundRect(-3f + wob, -12f + hop, 3f + wob, -8f + hop, 1f, 1f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 0.5f; p.color = Pal.INK2; cv.drawRoundRect(-3f + wob, -12f + hop, 3f + wob, -8f + hop, 1f, 1f, p)
        }
        cv.restore()
    }

    private fun drawCrate(cv: Canvas, r: RectF, chute: Boolean = true) {
        if (chute && crateLanded < 0) {
            val cx = r.centerX(); val top = r.top - 22 * u
            p.style = Paint.Style.FILL; p.color = Pal.orange
            path.reset(); path.moveTo(cx - 14 * u, top + 10 * u); path.quadTo(cx, top - 8 * u, cx + 14 * u, top + 10 * u); path.close(); cv.drawPath(path, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 0.9f * u; p.color = 0x9914324A.toInt()
            cv.drawLine(cx - 14 * u, top + 10 * u, r.left + 2 * u, r.top, p); cv.drawLine(cx + 14 * u, top + 10 * u, r.right - 2 * u, r.top, p)
        }
        p.style = Paint.Style.FILL; p.color = Pal.crate; cv.drawRoundRect(r, 2 * u, 2 * u, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.3f * u; p.color = Pal.crateLine
        cv.drawLine(r.left, r.top + r.height() * 0.32f, r.right, r.top + r.height() * 0.32f, p); cv.drawLine(r.centerX(), r.top, r.centerX(), r.bottom, p)
    }

    private fun drawBanner(cv: Canvas) {
        tp.textSize = 15f * u; tp.color = Pal.NAVY
        val tw = tp.measureText(bannerText) + 22 * u; val h = 25 * u
        val tail = x - face * 27 * u * k
        val near = tail - face * 16 * u; val far = near - face * tw
        val wave = sin(t * 9f) * 1.5f * u
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * u; p.color = Pal.NAVY; cv.drawLine(tail, y, near, y + wave, p)
        val l = minOf(near, far); val r = maxOf(near, far)
        p.style = Paint.Style.FILL; p.color = Pal.WHITE
        path.reset(); path.moveTo(l, y - h / 2 + wave); path.lineTo(r, y - h / 2 - wave); path.lineTo(r, y + h / 2 - wave); path.lineTo(l, y + h / 2 + wave); path.close(); cv.drawPath(path, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * u; p.color = Pal.RUST; cv.drawPath(path, p)
        cv.drawText(bannerText, (l + r) / 2, y + tp.textSize * 0.36f, tp)
    }

    /** a soft shadow on whatever is below him: one of his clouds, or the Drop / Catch card */
    private fun drawShadow(cv: Canvas, clouds: List<Triple<Float, Float, Float>>) {
        if (mode == "out" || mode == "nap" || mode == "land") return
        var surf = Float.NaN
        for ((cx, cy, hw) in clouds) if (abs(x - cx) < hw && cy - 8 * u > y + 10 * u && (surf.isNaN() || cy < surf)) surf = cy - 6 * u
        for (pd in pads()) if (x in pd.left..pd.right && pd.top > y + 10 * u && (surf.isNaN() || pd.top < surf)) surf = pd.top + 14 * u
        if (surf.isNaN()) return
        val gap = (surf - y).coerceAtLeast(0f); if (gap > 170 * u) return
        val f = 1f - gap / (170 * u)
        p.style = Paint.Style.FILL; p.shader = null; p.color = 0x14324A; p.alpha = (26 + 46 * f).toInt()
        val w = 20 * u * k * (0.6f + 0.4f * f)
        cv.drawOval(x - w, surf - 3 * u, x + w, surf + 3 * u, p); p.alpha = 255
    }
    private fun drawCloud(cv: Canvas, cx: Float, cy: Float, hw: Float) {
        p.style = Paint.Style.FILL; p.shader = null
        p.color = if (Pal.dark) 0x33060B1E else 0x33A9C7DD; cv.drawOval(cx - hw * 0.9f, cy - 1 * u, cx + hw * 0.9f, cy + hw * 0.26f, p)   // soft underside
        p.color = if (Pal.dark) 0xFF2E3C72.toInt() else 0xF7FFFFFF.toInt()   // moonlit at night
        cv.drawOval(cx - hw, cy - hw * 0.24f, cx + hw, cy + hw * 0.2f, p)
        cv.drawCircle(cx - hw * 0.3f, cy - hw * 0.24f, hw * 0.34f, p); cv.drawCircle(cx + hw * 0.28f, cy - hw * 0.16f, hw * 0.26f, p)
    }
    private fun drawCloud(cv: Canvas, cx: Float, cy: Float) {
        p.style = Paint.Style.FILL; p.color = if (Pal.dark) 0xFF2E3C72.toInt() else 0xF2FFFFFF.toInt()
        cv.drawOval(cx - 40 * u, cy - 9 * u, cx + 40 * u, cy + 9 * u, p); cv.drawCircle(cx - 12 * u, cy - 9 * u, 13 * u, p); cv.drawCircle(cx + 12 * u, cy - 6 * u, 10 * u, p)
    }
}
