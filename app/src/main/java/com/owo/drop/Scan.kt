package com.owo.drop

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/** the QR scanner, locked to portrait like the rest of the app. Catch opens straight into it (STAR, 2026-12-23);
 *  the button at the bottom is for when the other person has no DROP: this phone shows its own code instead. */
class Scan : com.journeyapps.barcodescanner.CaptureActivity() {
    override fun initializeContent(): DecoratedBarcodeView {
        val v = super.initializeContent()
        if (intent.getBooleanExtra("sending", false)) return v      // scanning from the radar: this phone has files to give, not a code to show
        val d = resources.displayMetrics.density
        addContentView(TextView(this).apply {
            text = "They don't have OWO DROP? Show my code instead ›"; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
            setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (14 * d).toInt())
            background = GradientDrawable().apply { setColor(0xCC151A28.toInt()); cornerRadius = 99 * d }
            setOnClickListener { setResult(SHOW_MINE); finish() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (56 * d).toInt() })
        return v
    }
    companion object { const val SHOW_MINE = 7 }
}
