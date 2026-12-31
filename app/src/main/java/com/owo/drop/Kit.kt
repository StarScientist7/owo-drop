package com.owo.drop

// The OWO kit, DROP edition: sky-styled sheets for updates, What's new, share, invite, support & feedback,
// tips, crash notes, STAR's replies, back up & restore, and About. Logic lives in the shared kit files
// (Updater, Love, Crash, ShareApp, TipJar, Support, WhatsNew, Backup, Tour); this file is only the look.

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.SystemClock
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.*
import kotlin.math.roundToInt
import kotlin.math.sin

const val MATCH = -1
const val WRAP = -2
fun lin(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
fun alpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a * 255).roundToInt() shl 24)
fun shape(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    setColor(color); cornerRadius = radius; if (stroke > 0) setStroke(stroke, strokeColor)
}
fun ripple(content: Drawable?, radius: Float) = RippleDrawable(ColorStateList.valueOf(alpha(Pal.rust, 0.18f)), content, shape(Color.WHITE, radius))
fun Context.label(text: CharSequence, sp: Float, color: Int = Pal.navy, tf: Typeface = MED) = TextView(this).apply {
    this.text = text; textSize = sp; setTextColor(color); typeface = tf
}
/** small heading in a sheet */
fun Context.caps(text: String, color: Int = Pal.ink2) = label(text, 13f, color, HEAD)

/** the sheet that is up, unless it is a question somebody is waiting on */
var lastSheet: java.lang.ref.WeakReference<Dialog>? = null
/** bottom sheet: white card rising from the bottom, a little grab handle */
fun Activity.openSheet(): Pair<Dialog, LinearLayout> {
    val dlg = Dialog(this)
    val r = dp(26f)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dpi(24), dpi(10), dpi(24), dpi(26))
        background = GradientDrawable().apply { setColor(Pal.white); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
    }
    box.addView(View(this).apply { background = shape(Pal.track, dp(2f)) }, lin(dpi(38), dpi(4)).apply { bottomMargin = dpi(16) })
    dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dlg.setContentView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(box) })
    dlg.window!!.apply {
        setBackgroundDrawable(ColorDrawable(0)); setLayout(MATCH, WRAP); setGravity(Gravity.BOTTOM)
        if (android.os.Build.VERSION.SDK_INT >= 35) { val t0 = box; val pb0 = t0.paddingBottom   // Android 15+ (edge to edge): keep the sheet clear of the nav bar and keyboard
            decorView.setOnApplyWindowInsetsListener { v, ins -> t0.setPadding(t0.paddingLeft, t0.paddingTop, t0.paddingRight, pb0 + ins.getInsets(android.view.WindowInsets.Type.navigationBars() or android.view.WindowInsets.Type.ime()).bottom); v.onApplyWindowInsets(ins) } }
        setWindowAnimations(android.R.style.Animation_InputMethod); setDimAmount(0.5f)
    }
    lastSheet = java.lang.ref.WeakReference(dlg)
    return dlg to box
}
/** full-screen lists on Android 15+ (edge to edge): keep the last row and the Drop button clear of the nav bar */
fun View.clearNav() { if (android.os.Build.VERSION.SDK_INT < 35) return
    val pb0 = paddingBottom
    setOnApplyWindowInsetsListener { v, ins -> v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, pb0 + ins.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom); ins }
}
/** the big round buttons of the sheets */
fun Context.sheetBtn(t: String, main: Boolean = false, go: () -> Unit) = label(t, 16f, if (main) Pal.white else Pal.navy, HEAD).apply {
    gravity = Gravity.CENTER; setPadding(dpi(18), dpi(15), dpi(18), dpi(15))
    background = ripple(if (main) shape(Pal.navy, dp(99f)) else shape(Pal.paleBlue, dp(99f)), dp(99f)); isClickable = true
    setOnClickListener { go() }
}
/** the Windows copy this phone can hand to a laptop: ready, on its way, or tap to get it. Keeps itself up to date while shown. */
fun Context.pcLine(size: Float) = label("", size, Pal.rust, HEAD).apply {
    fun show() { val (t, tap) = PcKit.line(context); if (text.toString() != t) { text = t; isClickable = tap; setTextColor(if (tap) Pal.rust else Pal.navy) } }
    val tick = object : Runnable { override fun run() { show(); postDelayed(this, 500) } }
    setOnClickListener { if (PcKit.line(context).second) { PcKit.refresh(context, asked = true); show() } }
    show()
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { post(tick) }
        override fun onViewDetachedFromWindow(v: View) { removeCallbacks(tick) } })
}
fun Context.quiet(t: String, go: () -> Unit) = label(t, 15f, Pal.ink2).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { go() } }

/** OWO the pilot's portrait: leather cap, goggles up, O eyes, little w, red scarf. Bobs gently. */
class OwoFace(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t0 = SystemClock.uptimeMillis()
    override fun onDraw(cv: Canvas) {
        val s = minOf(width, height) / 100f; val t = (SystemClock.uptimeMillis() - t0) / 1000f
        cv.save(); cv.translate((width - 100 * s) / 2, (height - 100 * s) / 2 + sin(t * 2.2f) * 2 * s); cv.scale(s, s)
        p.style = Paint.Style.FILL
        p.color = Pal.paleBlue; cv.drawCircle(50f, 50f, 48f, p)
        p.color = Pal.RUST; cv.drawRoundRect(30f, 72f, 70f, 84f, 6f, 6f, p); cv.drawRoundRect(58f, 76f, 74f, 94f, 4f, 4f, p)   // scarf
        p.color = Pal.WHITE; cv.drawCircle(50f, 52f, 26f, p)                                       // face
        p.color = 0xFF7A3E12.toInt(); cv.drawArc(23f, 24f, 77f, 78f, 185f, 170f, true, p)                    // cap
        p.color = Pal.NAVY; p.style = Paint.Style.STROKE; p.strokeWidth = 3f
        cv.drawLine(26f, 40f, 74f, 40f, p)
        p.style = Paint.Style.FILL; p.color = 0xD9FFFFFF.toInt()
        cv.drawCircle(40f, 36f, 7f, p); cv.drawCircle(60f, 36f, 7f, p)                              // goggles up
        p.style = Paint.Style.STROKE; p.color = Pal.NAVY; p.strokeWidth = 2.6f
        cv.drawCircle(40f, 36f, 7f, p); cv.drawCircle(60f, 36f, 7f, p)
        val blink = (t % 4f) > 3.85f
        if (blink) { cv.drawLine(37f, 55f, 45f, 55f, p); cv.drawLine(55f, 55f, 63f, 55f, p) }
        else { cv.drawCircle(41f, 55f, 4.2f, p); cv.drawCircle(59f, 55f, 4.2f, p) }                  // O eyes
        val w = Path().apply { moveTo(43f, 64f); lineTo(46.5f, 68f); lineTo(50f, 64.5f); lineTo(53.5f, 68f); lineTo(57f, 64f) }
        p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; cv.drawPath(w, p)            // w
        cv.restore()
        postInvalidateOnAnimation()
    }
}

object Kit {
    const val REPO = "owo-drop"
    const val REQ_BACKUP = 4401
    const val REQ_RESTORE = 4402
    private fun toast(a: Activity, t: String) = Toast.makeText(a, t, Toast.LENGTH_LONG).show()
    private fun head(a: Activity, box: LinearLayout, title: String, face: Boolean = true) {
        if (face) box.addView(OwoFace(a), lin(a.dpi(84), a.dpi(84)).apply { bottomMargin = a.dpi(6) })
        box.addView(a.label(title, 21f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP))
    }
    private fun body(a: Activity, box: LinearLayout, t: String, size: Float = 15f, color: Int = Pal.ink2, top: Int = 10) =
        box.addView(a.label(t, size, color).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }, lin(MATCH, WRAP).apply { topMargin = a.dpi(top) })
    private fun btn(a: Activity, box: LinearLayout, t: String, main: Boolean, top: Int = 12, go: () -> Unit) =
        a.sheetBtn(t, main, go).also { box.addView(it, lin(MATCH, WRAP).apply { topMargin = a.dpi(top) }) }

    // ---------------------------------------------------------------- About
    fun about(a: Activity, onTour: () -> Unit, onUpdate: () -> Unit, onShare: () -> Unit, onLook: () -> Unit = {}, onPasses: () -> Unit = {}) {
        val (dlg, box) = a.openSheet()
        head(a, box, "OWO DROP")
        box.addView(a.label("Version ${Updater.current(a)}", 13f, Pal.rust, HEAD), lin(WRAP, WRAP).apply { topMargin = a.dpi(2) })
        body(a, box, "Send photos, videos and whole folders phone to phone, or to any iPhone or laptop with a browser. Its own Wi-Fi network does the flying: no internet, no data, no cloud.", 14.5f, Pal.navy, 12)
        for ((k, v) in listOf("Part of" to "The OWO apps, free and with no ads")) {   // Source row removed (STAR, 2026-12-23)
            box.addView(View(a).apply { setBackgroundColor(Pal.track) }, lin(MATCH, a.dpi(1)).apply { topMargin = a.dpi(if (k == "Part of") 16 else 0) })
            val r = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, a.dpi(11), 0, a.dpi(11)) }
            r.addView(a.label(k, 13f, Pal.ink2, HEAD), lin(a.dpi(78), WRAP))
            r.addView(a.label(v, 13.5f, if (k == "Source") Pal.rust else Pal.navy), lin(0, WRAP, 1f))
            if (k == "Source") r.setOnClickListener { try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/StarScientist7/$REPO"))) } catch (_: Exception) {} }
            box.addView(r, lin(MATCH, WRAP))
        }
        // for a laptop with no app and no internet: is the Windows copy on this phone yet?
        box.addView(View(a).apply { setBackgroundColor(Pal.track) }, lin(MATCH, a.dpi(1)))
        box.addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL
            addView(a.label("For PC", 13f, Pal.ink2, HEAD), lin(a.dpi(78), WRAP))
            addView(a.pcLine(13.5f).apply { setPadding(0, a.dpi(11), 0, a.dpi(11)) }, lin(0, WRAP, 1f)) }, lin(MATCH, WRAP))
        // the sky: follow the phone, or always day / always night
        box.addView(View(a).apply { setBackgroundColor(Pal.track) }, lin(MATCH, a.dpi(1)))
        val skyRow = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, a.dpi(10), 0, a.dpi(4)) }
        skyRow.addView(a.label("Sky", 13f, Pal.ink2, HEAD), lin(a.dpi(78), WRAP))
        val seg = LinearLayout(a).apply { background = shape(Pal.paleBlue, a.dp(99f)); setPadding(a.dpi(3), a.dpi(3), a.dpi(3), a.dpi(3)) }
        for ((k, word) in listOf("auto" to "Phone's", "day" to "Day", "night" to "Night")) {
            val on = Pal.look(a) == k
            seg.addView(a.label(word, 13f, if (on) Pal.white else Pal.navy, HEAD).apply {
                gravity = Gravity.CENTER; setPadding(0, a.dpi(7), 0, a.dpi(7)); isClickable = true
                contentDescription = when (k) { "auto" -> "Sky follows the phone's theme"; "day" -> "Always day flight"; else -> "Always night flight" } + if (on) ", selected" else ""
                if (on) background = shape(Pal.navy, a.dp(99f))
                setOnClickListener { if (!on) { Pal.setLook(a, k); dlg.dismiss(); onLook() } }
            }, lin(0, WRAP, 1f))
        }
        skyRow.addView(seg, lin(0, WRAP, 1f))
        box.addView(skyRow, lin(MATCH, WRAP))
        // receiving, like LocalSend: where files land, and whether photos/videos go to the gallery
        val saveRow = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, a.dpi(10), 0, a.dpi(6)); isClickable = true
            contentDescription = "Save to ${Saver.where(a)}. Tap to pick a folder"
            setOnClickListener { dlg.dismiss(); try { a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), 40) }
                catch (_: Exception) { android.widget.Toast.makeText(a, "This phone has no folder picker.", android.widget.Toast.LENGTH_LONG).show() } } }
        saveRow.addView(a.label("Save to", 13f, Pal.ink2, HEAD), lin(a.dpi(78), WRAP))
        saveRow.addView(a.label("📁 ${Saver.where(a)}", 13.5f, Pal.navy).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }, lin(0, WRAP, 1f))
        if (Saver.tree(a) != null) saveRow.addView(a.label("Reset", 13f, Pal.rust, HEAD).apply { setPadding(a.dpi(10), a.dpi(6), 0, a.dpi(6)); isClickable = true
            contentDescription = "Back to Download, OWO DROP"
            setOnClickListener { Saver.setTree(a, null); dlg.dismiss(); about(a, onTour, onUpdate, onShare, onLook, onPasses) } })
        else saveRow.addView(a.label("Change ›", 13f, Pal.rust, HEAD), lin(WRAP, WRAP))
        box.addView(saveRow, lin(MATCH, WRAP))
        val galRow = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, a.dpi(4), 0, a.dpi(6)) }
        galRow.addView(a.label("Photos and videos go to the gallery", 13.5f, Pal.navy), lin(0, WRAP, 1f))
        galRow.addView(android.widget.Switch(a).apply { isChecked = Saver.gallery(a); contentDescription = "Save photos and videos to the gallery"
            thumbTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Pal.rust, Pal.white))
            trackTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Pal.rust and 0x66FFFFFF, Pal.track))
            setOnCheckedChangeListener { _, on -> Saver.setGallery(a, on) } }, lin(WRAP, WRAP))
        box.addView(galRow, lin(MATCH, WRAP))
        box.addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, a.dpi(8), 0, a.dpi(8)); isClickable = true; contentDescription = "Devices you always let in"
            val n = Trust.passes(a).size
            addView(a.label("Let in", 13f, Pal.ink2, HEAD), lin(a.dpi(78), WRAP))
            addView(a.label(if (n == 0) "OWO asks you every time" else "$n ${if (n == 1) "device" else "devices"} without asking", 13.5f, Pal.navy), lin(0, WRAP, 1f))
            addView(a.label("See ›", 13f, Pal.rust, HEAD)); setOnClickListener { dlg.dismiss(); onPasses() } }, lin(MATCH, WRAP))
        btn(a, box, "Support & feedback ♥", true, 16) { dlg.dismiss(); support(a) }
        box.addView(Love.shareRow(a, { t, s, c -> a.label(t, s, c) }, Pal.navy, Pal.ink2, Pal.rust, Pal.track, ask = { off -> countsOff(a, off) }))
        val tools = LinearLayout(a)
        fun tile(word: String, icon: String, go: () -> Unit) {
            val t = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, a.dpi(12), 0, a.dpi(10))
                background = ripple(shape(Pal.paleBlue, a.dp(18f)), a.dp(18f)); isClickable = true; contentDescription = word
                setOnClickListener { dlg.dismiss(); go() }
            }
            t.addView(Icon(a, icon, Pal.navy, 22))
            t.addView(a.label(word, 12f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = a.dpi(6) })
            tools.addView(t, lin(0, WRAP, 1f).apply { if (tools.childCount > 0) leftMargin = a.dpi(8) })
        }
        tile("Update", "refresh", onUpdate); tile("Backup", "save", { backup(a) }); tile("Tour", "compass", onTour); tile("Share", "plane", onShare)
        box.addView(tools, lin(MATCH, WRAP).apply { topMargin = a.dpi(10) })
        dlg.show()
    }

    // ---------------------------------------------------------------- updates
    fun offerUpdate(a: Activity, r: Updater.Release, onClose: () -> Unit) {
        val (dlg, box) = a.openSheet()
        head(a, box, "OWO DROP ${r.version} is here")
        box.addView(a.label("You have ${Updater.current(a)}", 13f, Pal.ink2), lin(WRAP, WRAP).apply { topMargin = a.dpi(4) })
        if (r.notes.isNotBlank()) body(a, box, r.notes.replace("**", "").take(600), 14f, Pal.navy, 14)
        val ready = Updater.ready(a, r)
        val info = a.label(if (ready) "Already downloaded · installs in seconds"
            else "%.1f MB".format(r.size / 1048576.0) + if (Updater.metered(a)) " · on mobile data" else " · on Wi-Fi", 13f, Pal.ink2).apply { gravity = Gravity.CENTER }
        box.addView(info, lin(MATCH, WRAP).apply { topMargin = a.dpi(16) })
        btn(a, box, if (ready) "Install now" else "Update now", true, 10) { Updater.start(a, r) { info.text = it } }
        btn(a, box, "Later", false, 10) { Updater.later(a, r); dlg.dismiss() }
        dlg.setOnDismissListener { onClose() }
        dlg.show()
    }
    /** the strip that stays on Home after "Later" */
    fun updateStrip(a: Activity, r: Updater.Release, go: () -> Unit) = LinearLayout(a).apply {
        val ready = Updater.ready(a, r)
        gravity = Gravity.CENTER_VERTICAL; setPadding(a.dpi(16), a.dpi(12), a.dpi(14), a.dpi(12))
        background = ripple(shape(Pal.white, a.dp(99f)), a.dp(99f))
        addView(a.label("✦ OWO DROP ${r.version} " + (if (ready) "is ready to install" else "is out"), 14f, Pal.navy, HEAD), lin(0, WRAP, 1f))
        addView(a.label(if (ready) "Install →" else "Update →", 14f, Pal.rust, HEAD))
        setOnClickListener { go() }
    }
    fun checkNow(a: Activity, show: (Updater.Release) -> Unit) {
        if (!Updater.online(a)) { toast(a, "No internet right now. OWO DROP itself doesn't need it, the update check does."); return }
        Updater.check(a, REPO, true) { r -> if (r != null) show(r) else toast(a, "You're up to date (${Updater.current(a)})") }
    }

    // ---------------------------------------------------------------- What's new
    fun whatsNew(a: Activity) {
        val (dlg, box) = a.openSheet()
        head(a, box, "What's new ✨")
        body(a, box, "You're on ${Updater.current(a)}. Here's what OWO has been up to:", 13.5f)
        for ((t, l) in WhatsNew.ITEMS) {
            box.addView(a.label(t, 16f, Pal.rust, HEAD), lin(MATCH, WRAP).apply { topMargin = a.dpi(14) })
            box.addView(a.label(l, 14.5f, Pal.navy).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = a.dpi(2) })
        }
        btn(a, box, "Got it, OWO", true, 22) { dlg.dismiss() }
        dlg.show()
    }

    // ---------------------------------------------------------------- share + invites
    fun share(a: Activity) {
        val (dlg, box) = a.openSheet()
        head(a, box, "Share OWO DROP")
        Love.myCode(a)?.let { code ->
            val n = Love.brought(a)
            body(a, box, if (n > 0) "Your invite code: $code · you've brought $n friend${if (n == 1) "" else "s"} 🏆" else "Your invite code: $code. Friends type it once and you get the credit 🏆", 14f, Pal.navy)
        }
        val f = Love.friends(a)
        box.addView(PinBar(a, f), lin(MATCH, WRAP).apply { topMargin = a.dpi(10) })
        box.addView(a.label(Love.ladderLine(a), 14f, Pal.rust, HEAD).apply { gravity = android.view.Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = a.dpi(6) })
        (if (f == 0) "OWO is fuelled up. One friend and he takes off." else if (f == 4 || f == 19) "One friend away. OWO is already practising his bow." else null)?.let { box.addView(a.label(it, 13f, Pal.ink2).apply { gravity = android.view.Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = a.dpi(2) }) }
        if (Love.canThankFriend(a)) box.addView(a.label("Got a friend's code? Type it here ›", 14.5f, Pal.rust).apply { gravity = android.view.Gravity.CENTER; setPadding(0, a.dpi(12), 0, a.dpi(2)); setOnClickListener { dlg.dismiss(); inviteAsk(a) } }, lin(MATCH, WRAP))
        btn(a, box, "Send the app itself", true, 18) { dlg.dismiss(); if (!ShareApp.sendApk(a)) ShareApp.send(a) }
        body(a, box, "Or with no data at all: tap Drop, then \"No DROP? Show code\", and pick any file. Your friend scans it and taps \"Get app\" on the page.", 13.5f)
        box.addView(a.quiet("Send a link instead") { dlg.dismiss(); ShareApp.send(a) }, lin(MATCH, WRAP))
        box.addView(a.quiet("Not now") { dlg.dismiss() }, lin(MATCH, WRAP))
        dlg.show()
    }
    /** the tiny "why" before counts go off, in DROP's own sheet style */
    fun countsOff(a: Activity, off: () -> Unit) {
        val (dlg, box) = a.openSheet()
        head(a, box, "Before you switch off…")
        body(a, box, Love.WHY, 15f, Pal.navy)
        btn(a, box, "Keep sharing ♥", true, 18) { dlg.dismiss() }
        box.addView(a.quiet("Switch off") { dlg.dismiss(); off() }, lin(MATCH, WRAP))
        dlg.show()
    }
    fun inviteAsk(a: Activity) {
        Love.askedInvite(a)
        val (dlg, box) = a.openSheet()
        head(a, box, "Did a friend send you OWO?")
        body(a, box, "Type their invite code. They get a trophy, you get OWO's eternal gratitude.", 15f, Pal.navy)
        val code = EditText(a).apply {
            hint = "Their code, like K7F2X"; setTextColor(Pal.navy); setHintTextColor(Pal.ink2); textSize = 17f; background = shape(Pal.paleBlue, a.dp(16f)); setPadding(a.dpi(16), a.dpi(13), a.dpi(16), a.dpi(13))
            isSingleLine = true; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(8), InputFilter.AllCaps()); letterSpacing = 0.12f
        }
        box.addView(code, lin(MATCH, WRAP).apply { topMargin = a.dpi(14) })
        val why = a.label("", 13.5f, Pal.rust).apply { visibility = View.GONE }
        box.addView(why, lin(MATCH, WRAP).apply { topMargin = a.dpi(8) })
        var busy = false
        btn(a, box, "Thank my friend", true, 14) {
            if (!busy) { busy = true; why.visibility = View.GONE
                Love.redeem(a, code.text.toString()) { r -> busy = false
                    if (r == null) { dlg.dismiss(); toast(a, "Done! Your friend just got a trophy 🏆") } else { why.text = r; why.visibility = View.VISIBLE } } }
        }
        box.addView(a.quiet("No, I found it myself") { dlg.dismiss() }, lin(MATCH, WRAP))
        dlg.show()
    }
    /** a keepsake reached (5 friends = Silver Pin, 20 = Gold Crown): shown once, a proper moment */
    fun keepsake(a: Activity, tier: Int) {
        val (dlg, box) = a.openSheet()
        if (tier >= 20 && !Perk.on) dlg.setOnDismissListener { if (!a.isFinishing) a.recreate() }   // board in First Class
        box.addView(android.widget.ImageView(a).apply { setImageResource(if (tier >= 20) R.drawable.keepsake_crown else R.drawable.keepsake_pin); scaleX = .5f; scaleY = .5f; alpha = 0f; animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(150).setDuration(650).setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start() }, LinearLayout.LayoutParams(a.dpi(150), a.dpi(150)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
        head(a, box, Love.keepsakeTitle(tier), face = false)
        body(a, box, Love.keepsakeLine(tier, Love.friends(a)) + (if (tier >= 20) "\n\nUpgraded to First Class: gold wings on OWO's plane and a boarding pass for every drop. Champagne not included." else ""), 16f, Pal.navy)
        btn(a, box, "Show it off", true, 20) { dlg.dismiss(); if (!Keep.shareKeepsake(a, tier)) share(a) }
        box.addView(a.quiet("Wear it proudly") { dlg.dismiss() }, lin(MATCH, WRAP))
        dlg.show()
    }
    fun cheer(a: Activity) {
        val n = Love.brought(a)
        val (dlg, box) = a.openSheet()
        head(a, box, "You brought a friend! 🏆")
        body(a, box, if (n == 1) "Someone joined OWO with your invite code. OWO did a victory loop in your honour." else "$n friends have joined OWO with your code. OWO is running out of victory loops.", 16f, Pal.navy)
        btn(a, box, "Send it to one more", true, 20) { dlg.dismiss(); share(a) }
        box.addView(a.quiet("Nice") { dlg.dismiss() }, lin(MATCH, WRAP))
        dlg.show()
    }

    // ---------------------------------------------------------------- support, feedback, tips
    fun support(a: Activity) {
        val (dlg, box) = a.openSheet()
        head(a, box, "Tell OWO what you think")
        fun field(h: String, lines: Int) = EditText(a).apply {
            hint = h; setTextColor(Pal.navy); setHintTextColor(Pal.ink2); textSize = 15f; background = shape(Pal.paleBlue, a.dp(16f))
            setPadding(a.dpi(16), a.dpi(13), a.dpi(16), a.dpi(13)); gravity = Gravity.TOP or Gravity.START
            if (lines == 1) isSingleLine = true else minLines = lines
            filters = arrayOf(InputFilter.LengthFilter(if (lines == 1) 120 else 1000))
        }
        val msg = field("An idea, a bug, a kind word…", 3); val reach = field("How can STAR reach you? (optional)", 1)
        box.addView(msg, lin(MATCH, WRAP).apply { topMargin = a.dpi(14) })
        box.addView(reach, lin(MATCH, WRAP).apply { topMargin = a.dpi(8) })
        val note = a.label("Anonymous, unless you add a way to reach you.", 12.5f, Pal.ink2).apply { gravity = Gravity.CENTER }
        var busy = false
        btn(a, box, "Send to OWO", true, 12) {
            val m = msg.text.toString().trim()
            if (m.length < 2) { msg.requestFocus(); note.text = "Write a few words first." }
            else if (!busy) { busy = true; note.text = "Sending…"
                Love.feedback(a, m, reach.text.toString()) { ok -> busy = false; dlg.dismiss()
                    toast(a, if (ok) "Thank you! STAR will read this ♥" else "Got it! It's saved and will reach STAR soon ♥") } }
        }
        box.addView(note, lin(MATCH, WRAP).apply { topMargin = a.dpi(8) })
        box.addView(a.label("Prefer email? starscientist.contact@gmail.com", 12.5f, Pal.ink2).apply {
            gravity = Gravity.CENTER; setPadding(0, a.dpi(6), 0, a.dpi(6)); paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
            setOnClickListener {
                val mail = "starscientist.contact@gmail.com"
                try { a.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$mail?subject=" + Uri.encode("OWO DROP feedback")))) }
                catch (_: Exception) { a.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("email", mail)); note.text = "No email app here, so the address is copied ✓" }
            }
        }, lin(MATCH, WRAP))
        box.addView(View(a).apply { setBackgroundColor(Pal.track) }, lin(MATCH, a.dpi(1)).apply { topMargin = a.dpi(18); bottomMargin = a.dpi(16) })
        box.addView(a.label("Support OWO", 18f, Pal.navy, HEAD).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP))
        body(a, box, Support.NOTE, 14f)
        body(a, box, Support.SOON, 14f)
        btn(a, box, "Tell a friend", true, 14) { dlg.dismiss(); share(a) }
        dlg.show()
    }
    fun tip(a: Activity) {
        val (dlg, box) = a.openSheet()
        val can = TipJar.canTip(a)
        head(a, box, "OWO did good today? ✈")
        body(a, box, TipJar.line(a), 14.5f)
        btn(a, box, if (can) "Tip STAR ☕" else "Tell a friend", true, 18) { TipJar.answered(a, true); dlg.dismiss(); if (can) support(a) else share(a) }
        box.addView(a.quiet("Maybe later") { TipJar.answered(a, false); dlg.dismiss() }, lin(MATCH, WRAP))
        dlg.setOnCancelListener { TipJar.answered(a, false) }
        dlg.show()
    }

    // ---------------------------------------------------------------- crash + replies
    fun crash(a: Activity) {
        val (dlg, box) = a.openSheet()
        head(a, box, "Oops, OWO hit some turbulence 🙈")
        body(a, box, "The app closed on you last time. Sorry! A short note about what broke (nothing personal) is on its way to STAR, so the fix comes in the next update.", 15.5f, Pal.navy)
        body(a, box, "Remember what you tapped just before? Telling STAR gets it fixed twice as fast. (Speed not scientifically measured.)", 13.5f)
        btn(a, box, "Tell STAR what happened", true, 20) { dlg.dismiss(); support(a) }
        box.addView(a.quiet("Not now") { dlg.dismiss() }, lin(MATCH, WRAP))
        dlg.show()
    }
    fun reply(a: Activity, r: Love.Reply) {
        val (dlg, box) = a.openSheet()
        dlg.setOnDismissListener { Love.replyRead(a, r.id) }      // counted as read only once it was on screen
        head(a, box, "STAR replied ♥")
        if (r.quote.isNotBlank()) body(a, box, "You wrote: “${r.quote}”", 13.5f, Pal.ink2, 12)
        box.addView(a.label(r.message, 16.5f, Pal.navy).apply { setLineSpacing(0f, 1.3f); setTextIsSelectable(true) }, lin(MATCH, WRAP).apply { topMargin = a.dpi(14) })
        btn(a, box, "Thanks, OWO", true, 20) { dlg.dismiss() }
        dlg.show()
    }

    // ---------------------------------------------------------------- back up & restore
    fun backup(a: Activity) {
        val (dlg, box) = a.openSheet()
        head(a, box, "Back up & restore")
        body(a, box, "One small file with ${Backup.WHAT}. Your files stay in your gallery and Downloads, and the History list stays on this phone.", 14f)
        btn(a, box, "Back up now", true, 18) { dlg.dismiss()
            try { a.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, Backup.fileName()), REQ_BACKUP) }
            catch (_: Exception) { toast(a, "This phone has no file picker") } }
        btn(a, box, "Restore from a file", false, 10) { dlg.dismiss()
            try { a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RESTORE) }
            catch (_: Exception) { toast(a, "This phone has no file picker") } }
        dlg.show()
    }
    /** true when the result was a backup/restore one */
    fun backupResult(a: Activity, req: Int, ok: Boolean, uri: Uri?, restored: () -> Unit): Boolean {
        if (req != REQ_BACKUP && req != REQ_RESTORE) return false
        if (!ok || uri == null) return true
        if (req == REQ_BACKUP) {
            val done = try { a.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Backup.export(a).toByteArray()) }; true } catch (_: Exception) { false }
            toast(a, if (done) "Backed up ✓ Keep that file safe." else "Couldn't save there. Try another place?"); return true
        }
        val text = try { a.contentResolver.openInputStream(uri)!!.use { s -> s.readBytes().takeIf { it.size < 2_000_000 }?.toString(Charsets.UTF_8) } } catch (_: Exception) { null }
        if (text == null) { toast(a, "Couldn't read that file."); return true }
        val (dlg, box) = a.openSheet()
        head(a, box, "Restore this backup?", face = false)
        body(a, box, "This replaces ${Backup.WHAT} on this phone with what's in the backup.", 14f)
        btn(a, box, "Restore it", true, 18) { dlg.dismiss()
            val err = try { Backup.restore(a, text) } catch (_: Exception) { "Something in that backup didn't fit." }
            if (err != null) toast(a, err) else { toast(a, "Restored ✓ Welcome back!"); restored() } }
        btn(a, box, "Cancel", false, 10) { dlg.dismiss() }
        dlg.show(); return true
    }
}
