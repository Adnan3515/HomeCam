package com.homecam.viewer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.homecam.viewer.RecordSegment
import java.util.Calendar
import java.util.Locale

/** Colour for a recording type, like the recorder's timeline (blue = continuous, red = event). */
fun segColor(label: String): Int = when {
    label.startsWith("Continuous", true) -> 0xFF3D8BFF.toInt()
    label.contains("Motion", true) -> 0xFFFF5252.toInt()
    label.contains("Alarm", true) -> 0xFFFF9800.toInt()
    label.contains("Manual", true) || label.contains("Command", true) -> 0xFF8BC34A.toInt()
    else -> 0xFFE040FB.toInt()
}

/**
 * The recorder-style time bar: hours along the bottom, recordings as coloured blocks, a red line at
 * the playing time. Zoom with [windowMin] (30 min … 24 h); drag to move, tap to jump.
 */
@SuppressLint("ViewConstructor")
class TimeRulerView(ctx: Context, private val onSeek: (Long) -> Unit) : View(ctx) {
    var dayStart = 0L
        set(v) { field = v; invalidate() }
    var segments: List<RecordSegment> = emptyList()
        set(v) { field = v; invalidate() }
    /** Currently playing time (ms), or 0. */
    var cursor = 0L
        set(v) { field = v; if (!dragging) follow(); invalidate() }
    var windowMin = 24 * 60
        set(v) { field = v; follow(); invalidate() }
    private var winStart = 0L
    private var dragging = false
    private val dayMs = 24 * 3600_000L
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun winMs() = windowMin * 60_000L
    private fun follow() {
        if (windowMin >= 24 * 60) { winStart = dayStart; return }
        val c = if (cursor > 0) cursor else dayStart
        if (c < winStart || c > winStart + winMs() || winStart == 0L) winStart = c - winMs() / 4
        clampWin()
    }
    private fun clampWin() { winStart = winStart.coerceIn(dayStart, dayStart + dayMs - winMs()) }
    private fun x(t: Long) = (t - winStart).toFloat() / winMs() * width
    private fun t(x: Float) = winStart + (x / width * winMs()).toLong()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (56 * d).toInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.color = 0xFF1B2433.toInt(); c.drawRect(0f, 0f, w, h, p)
        val barTop = h * 0.42f; val barBot = h * 0.72f
        p.color = 0xFF2E3A4F.toInt(); c.drawRect(0f, barTop, w, barBot, p)
        for (s in segments) {
            val x1 = x(s.start.timeInMillis).coerceIn(0f, w); val x2 = x(s.end.timeInMillis).coerceIn(0f, w)
            if (x2 <= 0f || x1 >= w) continue
            p.color = segColor(s.label); c.drawRect(x1, barTop, maxOf(x2, x1 + 1.5f), barBot, p)
        }
        // Ticks: pick a step that gives ~6-12 labels.
        val stepMin = when (windowMin) { 30 -> 5; 60 -> 10; 120 -> 15; 360 -> 60; else -> 60 }
        val labelEvery = when (windowMin) { 30 -> 5; 60 -> 10; 120 -> 30; 360 -> 60; else -> 120 }
        p.textSize = 10 * d; p.color = 0xFFBFC8D6.toInt()
        val firstMin = ((winStart - dayStart) / 60_000L / stepMin) * stepMin
        var m = firstMin
        while (dayStart + m * 60_000L <= winStart + winMs()) {
            val xx = x(dayStart + m * 60_000L)
            p.strokeWidth = 1f
            c.drawLine(xx, barBot, xx, barBot + (if (m % labelEvery == 0L) 8 else 4) * d, p)
            if (m % labelEvery == 0L) {
                val label = if (windowMin >= 360) "${m / 60}" else String.format(Locale.US, "%02d:%02d", m / 60, m % 60)
                c.drawText(label, (xx - p.measureText(label) / 2).coerceIn(0f, w - p.measureText(label)), h - 3 * d, p)
            }
            m += stepMin
        }
        if (cursor > 0) {
            val cx = x(cursor)
            if (cx in 0f..w) {
                p.color = 0xFFFF1744.toInt(); p.strokeWidth = 2 * d
                c.drawLine(cx, 2 * d, cx, barBot, p)
                val cal = Calendar.getInstance().apply { timeInMillis = cursor }
                val tx = String.format(Locale.US, "%02d:%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND))
                p.textSize = 11 * d
                c.drawText(tx, (cx + 3 * d).coerceAtMost(w - p.measureText(tx)), barTop - 4 * d, p)
            }
        }
    }

    private var downX = 0f
    private var downWin = 0L
    private var moved = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downWin = winStart; moved = false; dragging = true }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(e.x - downX) > 8 * d) moved = true
                if (moved && windowMin < 24 * 60) {
                    winStart = downWin - ((e.x - downX) / width * winMs()).toLong(); clampWin(); invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                dragging = false
                if (!moved) onSeek(t(e.x).coerceIn(dayStart, dayStart + dayMs - 1000))
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}

/** Month calendar; days with recordings get a small blue mark, like the recorder. */
@SuppressLint("ViewConstructor")
class MonthView(ctx: Context, private val onDay: (Calendar) -> Unit) : View(ctx) {
    var month: Calendar = Calendar.getInstance()
        set(v) { field = v; invalidate() }
    var selected: Calendar = Calendar.getInstance()
        set(v) { field = v; invalidate() }
    var recordDays: Set<Int> = emptySet()
        set(v) { field = v; invalidate() }
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val names = listOf("S", "M", "T", "W", "T", "F", "S")

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (7 * 34 * d).toInt())

    private fun first(): Calendar = (month.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }

    override fun onDraw(c: Canvas) {
        val cw = width / 7f; val ch = height / 7f
        p.textSize = 13 * d; p.textAlign = Paint.Align.CENTER
        p.color = 0xFFBFC8D6.toInt()
        names.forEachIndexed { i, n -> c.drawText(n, cw * i + cw / 2, ch * 0.65f, p) }
        val f = first()
        val offset = f.get(Calendar.DAY_OF_WEEK) - 1
        val days = f.getActualMaximum(Calendar.DAY_OF_MONTH)
        val today = Calendar.getInstance()
        for (day in 1..days) {
            val idx = offset + day - 1
            val col = idx % 7; val row = idx / 7 + 1
            val cx = cw * col + cw / 2; val cy = ch * row + ch * 0.62f
            val isSel = selected.get(Calendar.YEAR) == month.get(Calendar.YEAR) && selected.get(Calendar.MONTH) == month.get(Calendar.MONTH) &&
                selected.get(Calendar.DAY_OF_MONTH) == day
            if (isSel) { p.color = 0xFF1E88E5.toInt(); c.drawRect(cw * col + 2, ch * row + 2, cw * (col + 1) - 2, ch * (row + 1) - 2, p) }
            val isToday = today.get(Calendar.YEAR) == month.get(Calendar.YEAR) && today.get(Calendar.MONTH) == month.get(Calendar.MONTH) &&
                today.get(Calendar.DAY_OF_MONTH) == day
            p.color = if (isToday && !isSel) 0xFF64B5F6.toInt() else 0xFFFFFFFF.toInt()
            c.drawText("$day", cx, cy, p)
            if (day in recordDays) {
                p.color = 0xFF29B6F6.toInt()
                val r = cw * (col + 1) - 3 * d; val t = ch * row + 3 * d
                val path = android.graphics.Path().apply { moveTo(r - 7 * d, t); lineTo(r, t); lineTo(r, t + 7 * d); close() }
                c.drawPath(path, p)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_UP) return true
        val cw = width / 7f; val ch = height / 7f
        val row = (e.y / ch).toInt(); val col = (e.x / cw).toInt()
        if (row < 1) return true
        val f = first()
        val day = (row - 1) * 7 + col - (f.get(Calendar.DAY_OF_WEEK) - 1) + 1
        if (day in 1..f.getActualMaximum(Calendar.DAY_OF_MONTH)) onDay((f.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, day) })
        return true
    }
}

/**
 * Lays out video tiles like the recorder: 1, 4 (2×2), 9 (3×3), 16 (4×4), and 8
 * (one big tile with seven small ones around it).
 */
class TileGrid(ctx: Context) : ViewGroup(ctx) {
    var layoutCount = 1
        set(v) { field = v; requestLayout() }
    /** When >= 0, only this tile is shown, full size (double-tap zoom). */
    var solo = -1
        set(v) { field = v; requestLayout() }

    private fun rectsFor(w: Int, h: Int): List<RectF?> =
        if (solo in 0 until childCount) List(childCount) { if (it == solo) RectF(0f, 0f, w.toFloat(), h.toFloat()) else null }
        else rects(w, h)

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val height = if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else width * 9 / 16
        setMeasuredDimension(width, height)
        rectsFor(width, height).forEachIndexed { i, r ->
            if (r != null) getChildAt(i)?.measure(MeasureSpec.makeMeasureSpec(r.width().toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(r.height().toInt(), MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rs = rectsFor(r - l, b - t)
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val q = rs.getOrNull(i)
            if (q != null) { if (v.visibility != VISIBLE) v.visibility = VISIBLE; v.layout(q.left.toInt(), q.top.toInt(), q.right.toInt(), q.bottom.toInt()) }
            else if (v.visibility != GONE) v.visibility = GONE
        }
    }

    private fun rects(w: Int, h: Int): List<RectF> {
        fun grid(n: Int) = (0 until n * n).map { i -> val cw = w / n.toFloat(); val chh = h / n.toFloat()
            RectF((i % n) * cw, (i / n) * chh, (i % n + 1) * cw, (i / n + 1) * chh) }
        return when (layoutCount) {
            1 -> listOf(RectF(0f, 0f, w.toFloat(), h.toFloat()))
            4 -> grid(2)
            9 -> grid(3)
            16 -> grid(4)
            8 -> {
                val cw = w / 4f; val chh = h / 4f
                listOf(RectF(0f, 0f, cw * 3, chh * 3)) +
                    (0..2).map { RectF(cw * 3, chh * it, w.toFloat(), chh * (it + 1)) } +
                    (0..3).map { RectF(cw * it, chh * 3, cw * (it + 1), h.toFloat()) }
            }
            else -> grid(2)
        }
    }
}

/** Simple double-tap helper for tiles. */
fun View.onTaps(single: () -> Unit, double: () -> Unit) {
    val g = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { single(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { double(); return true }
    })
    @SuppressLint("ClickableViewAccessibility")
    setOnTouchListener { _, e -> g.onTouchEvent(e) }
}
