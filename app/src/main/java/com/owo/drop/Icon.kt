package com.owo.drop

// Line icons drawn in code (no emoji, no image files).
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

class Icon(c: Context, private val kind: String, private val color: Int, private val sizeDp: Int = 28) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onMeasure(w: Int, h: Int) { val s = context.dpi(sizeDp); setMeasuredDimension(s, s) }
    override fun onDraw(cv: Canvas) {
        val k = width / 24f; cv.save(); cv.scale(k, k)
        p.color = color; p.strokeWidth = 2.1f; path.reset()
        when (kind) {
            "up" -> { path.moveTo(12f, 19f); path.lineTo(12f, 5f); path.moveTo(5f, 12f); path.lineTo(12f, 5f); path.lineTo(19f, 12f) }
            "down" -> { path.moveTo(12f, 5f); path.lineTo(12f, 19f); path.moveTo(5f, 12f); path.lineTo(12f, 19f); path.lineTo(19f, 12f) }
            "back" -> { path.moveTo(15f, 6f); path.lineTo(9f, 12f); path.lineTo(15f, 18f) }
            "next" -> { path.moveTo(9f, 6f); path.lineTo(15f, 12f); path.lineTo(9f, 18f) }
            "camera" -> { path.addRoundRect(3f, 6f, 21f, 20f, 3f, 3f, Path.Direction.CW); path.addCircle(12f, 13f, 3.5f, Path.Direction.CW); path.moveTo(8f, 6f); path.lineTo(9.5f, 4f); path.lineTo(14.5f, 4f); path.lineTo(16f, 6f) }
            "qr" -> { for ((x, y) in listOf(3f to 3f, 14f to 3f, 3f to 14f)) path.addRect(x, y, x + 7f, y + 7f, Path.Direction.CW); path.moveTo(14f, 14f); path.lineTo(14f, 21f); path.moveTo(17.5f, 14f); path.lineTo(21f, 14f); path.moveTo(17.5f, 17.5f); path.lineTo(21f, 21f) }
            "info" -> { path.addCircle(12f, 12f, 9f, Path.Direction.CW); path.moveTo(12f, 11f); path.lineTo(12f, 16.5f); path.moveTo(12f, 7.6f); path.lineTo(12f, 7.7f) }
            "plane" -> { path.moveTo(3f, 11f); path.lineTo(21f, 4f); path.lineTo(14f, 21f); path.lineTo(11f, 13f); path.close(); path.moveTo(11f, 13f); path.lineTo(21f, 4f) }
            "refresh" -> { path.addArc(5f, 5f, 19f, 19f, -60f, 300f); path.moveTo(15.5f, 3.5f); path.lineTo(16f, 6.9f); path.lineTo(12.6f, 7.6f) }
            "save" -> { path.addRoundRect(4f, 4f, 20f, 20f, 3f, 3f, Path.Direction.CW); path.moveTo(12f, 8f); path.lineTo(12f, 15f); path.moveTo(9f, 12f); path.lineTo(12f, 15f); path.lineTo(15f, 12f) }
            "compass" -> { path.addCircle(12f, 12f, 9f, Path.Direction.CW); path.moveTo(15.5f, 8.5f); path.lineTo(13.2f, 13.2f); path.lineTo(8.5f, 15.5f); path.lineTo(10.8f, 10.8f); path.close() }
            "pen" -> { path.moveTo(5f, 19f); path.lineTo(6f, 15f); path.lineTo(15.5f, 5.5f); path.lineTo(18.5f, 8.5f); path.lineTo(9f, 18f); path.close(); path.moveTo(13.5f, 7.5f); path.lineTo(16.5f, 10.5f) }
            "clock" -> { path.addCircle(12f, 12f, 9f, Path.Direction.CW); path.moveTo(12f, 7f); path.lineTo(12f, 12f); path.lineTo(15.5f, 14f) }
            "check" -> { path.moveTo(5f, 12.5f); path.lineTo(10f, 17.5f); path.lineTo(19f, 7f) }
        }
        cv.drawPath(path, p); cv.restore()
    }
}
