package com.owo.drop

// Long lists with Android's fast scroller, minus its trap: the scroller takes every touch along the right edge, seen or not,
// which killed the ticks lying under it (2026-12-29). Here it only gets a touch that lands on its own moving thumb.
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.AbsListView
import android.widget.GridView
import android.widget.ListView
import kotlin.math.abs

private class Edge(private val v: AbsListView) {
    private var last = 0L
    fun scrolled() { last = System.currentTimeMillis() }
    /** before the list sees a touch: is it for the thumb, or for what lies under it? */
    fun touch(e: MotionEvent, offset: Int, extent: Int, range: Int) = when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            val strip = v.context.dp(52f); val side = if (v.layoutDirection == View.LAYOUT_DIRECTION_RTL) e.x < strip else e.x > v.width - strip
            val thumb = v.height * (offset.toFloat() / maxOf(1, range - extent)).coerceIn(0f, 1f)
            val seen = System.currentTimeMillis() - last < 1500
            v.isFastScrollEnabled = !side || seen && abs(e.y - thumb) < v.context.dp(40f)
        }
        else -> {}
    }
    fun done(e: MotionEvent) { if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) v.isFastScrollEnabled = true }
}

class LongList(c: Context) : ListView(c) {
    private var edge: Edge? = null
    init { edge = Edge(this); isFastScrollEnabled = true }
    override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) { super.onScrollChanged(l, t, ol, ot); edge?.scrolled() }
    override fun dispatchTouchEvent(e: MotionEvent): Boolean { edge?.touch(e, computeVerticalScrollOffset(), computeVerticalScrollExtent(), computeVerticalScrollRange()); return super.dispatchTouchEvent(e).also { edge?.done(e) } }
}

class LongGrid(c: Context) : GridView(c) {
    private var edge: Edge? = null
    init { edge = Edge(this); isFastScrollEnabled = true }
    override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) { super.onScrollChanged(l, t, ol, ot); edge?.scrolled() }
    override fun dispatchTouchEvent(e: MotionEvent): Boolean { edge?.touch(e, computeVerticalScrollOffset(), computeVerticalScrollExtent(), computeVerticalScrollRange()); return super.dispatchTouchEvent(e).also { edge?.done(e) } }
}
