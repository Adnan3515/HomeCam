package com.afcam.viewer.rec

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.lifecycle.lifecycleScope
import com.afcam.viewer.LocalApi
import com.afcam.viewer.R
import com.afcam.viewer.ui.HomeDialog
import com.afcam.viewer.ui.button
import com.afcam.viewer.ui.dialogBody
import com.afcam.viewer.ui.dp
import com.afcam.viewer.ui.note
import com.afcam.viewer.ui.row
import com.afcam.viewer.ui.startIcon
import com.afcam.viewer.ui.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

/** Draw motion-detection grids, privacy masks and tamper areas over a picture from the camera. */
object AreaEditor {
    fun open(act: RecPageActivity, doc: Doc, snapshotChannel: Int?) {
        val xml = doc as? XmlDoc ?: return
        val view = AreaView(act)
        val root = xml.root
        val grid = root.find("gridMap")
        val list = if (grid == null) findRegionList(root) else null
        if (grid == null && list == null) return

        if (grid != null) {
            val rows = root.find("rowGranularity")?.textContent?.trim()?.toIntOrNull() ?: 18
            val cols = root.find("columnGranularity")?.textContent?.trim()?.toIntOrNull() ?: 22
            view.setGrid(rows, cols, decodeGrid(grid.textContent.trim(), rows, cols))
        } else {
            val (w, h) = normSize(root)
            val maxN = if (list!!.tagName.contains("Tamper", true)) 1 else 4
            val rects = list.childElements().filter { it.find("RegionCoordinatesList") != null }.mapNotNull { r ->
                val pts = r.findAll("RegionCoordinates").mapNotNull {
                    val x = it.text("positionX")?.toFloatOrNull(); val y = it.text("positionY")?.toFloatOrNull()
                    if (x == null || y == null) null else x / w to 1f - y / h
                }
                if (pts.size < 2 || pts.all { it.first == 0f && it.second == 1f }) null
                else RectF(pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second })
            }
            view.setRegions(rects.toMutableList(), maxN)
        }

        val what = act.note(if (grid != null) "Drag over the picture to mark where motion is detected. Drag over marked squares to clear them."
            else "Drag on the picture to draw an area. ${if (view.maxRegions == 1) "One area is" else "Up to ${view.maxRegions} areas are"} possible.")
        val legend = act.text(if (grid != null) "Motion Area: striped squares" else "Area: outlined and striped", R.style.Type_Caption, R.color.ink_muted).apply {
            startIcon(R.drawable.ic_dot, act.getColor(R.color.video_selection_line), 12); setPadding(0, act.dp(8), 0, act.dp(8))
        }
        // Drawing isn't possible with a screen reader or a keyboard, so the buttons cover the common cases.
        val tools = act.row(
            if (grid != null) act.button("Select All") { view.fillAll(true) } else act.button("Undo") { view.undo() },
            act.button("Clear") { view.fillAll(false) },
            act.button("Reset") { view.reset() },
        )
        HomeDialog(act).setTitle(if (grid != null) "Motion Area" else "Areas").setView(act.dialogBody(what, view, legend, tools))
            .setPositiveButton("Update") { _, _ ->
                if (grid != null) {
                    grid.textContent = encodeGrid(view.cells, grid.textContent.any { it in 'A'..'F' })
                } else writeRegions(list!!, view.regions, normSize(root))
                doc.dirty = true
            }
            .setNegativeButton("Cancel", null).show()

        if (snapshotChannel != null) act.lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { LocalApi.snapshot(snapshotChannel) }
            val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            if (bmp != null) view.setPicture(bmp) else view.noPicture()
        } else view.noPicture()
    }

    private fun normSize(root: Element): Pair<Float, Float> {
        val w = root.find("normalizedScreenWidth")?.textContent?.trim()?.toFloatOrNull()
        val h = root.find("normalizedScreenHeight")?.textContent?.trim()?.toFloatOrNull()
        if (w != null && h != null && w > 0 && h > 0) return w to h
        val maxX = root.findAll("positionX").mapNotNull { it.textContent.trim().toFloatOrNull() }.maxOrNull() ?: 0f
        return if (maxX > 704) 1000f to 1000f else 704f to 576f
    }

    private fun decodeGrid(hex: String, rows: Int, cols: Int): Array<BooleanArray> {
        val bpr = (cols + 7) / 8
        return Array(rows) { r ->
            BooleanArray(cols) { c ->
                val byteIdx = r * bpr + c / 8
                val b = hex.substring((byteIdx * 2).coerceAtMost(hex.length), (byteIdx * 2 + 2).coerceAtMost(hex.length))
                    .toIntOrNull(16) ?: 0
                (b shr (7 - c % 8)) and 1 == 1
            }
        }
    }

    private fun encodeGrid(cells: Array<BooleanArray>, upper: Boolean): String {
        val sb = StringBuilder()
        for (row in cells) {
            val bpr = (row.size + 7) / 8
            for (i in 0 until bpr) {
                var b = 0
                for (bit in 0 until 8) { val c = i * 8 + bit; if (c < row.size && row[c]) b = b or (1 shl (7 - bit)) }
                sb.append("%02x".format(b))
            }
        }
        return if (upper) sb.toString().uppercase() else sb.toString()
    }

    private fun writeRegions(list: Element, rects: List<RectF>, size: Pair<Float, Float>) {
        val (w, h) = size
        val old = list.childElements()
        val template = old.firstOrNull()
        old.forEach { list.removeChild(it) }
        val tag = template?.tagName ?: list.tagName.removeSuffix("List")
        rects.forEachIndexed { i, r ->
            val reg = (template?.cloneNode(true) as? Element) ?: list.ownerDocument.createElement(tag)
            list.appendChild(reg)
            reg.setText("id", (i + 1).toString())
            reg.child("enabled")?.textContent = "true"
            if (template == null) reg.setText("enabled", "true")
            val coords = reg.find("RegionCoordinatesList") ?: reg.add("RegionCoordinatesList")
            coords.clear()
            val x1 = (r.left * w).toInt(); val x2 = (r.right * w).toInt()
            val yTop = ((1f - r.top) * h).toInt(); val yBot = ((1f - r.bottom) * h).toInt()
            for ((x, y) in listOf(x1 to yBot, x1 to yTop, x2 to yTop, x2 to yBot)) {
                val p = coords.add("RegionCoordinates"); p.add("positionX", x.toString()); p.add("positionY", y.toString())
            }
        }
    }
}

/** The picture with the grid / rectangles on top. */
@SuppressLint("ViewConstructor")
class AreaView(ctx: Context) : View(ctx) {
    private var bmp: Bitmap? = null
    private var message = "Loading Picture"
    var cells: Array<BooleanArray> = emptyArray(); private set
    var regions: MutableList<RectF> = ArrayList(); private set
    var maxRegions = 4; private set
    private var isGrid = false
    private var first: () -> Unit = {}
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var drawValue = true
    private var dragStart: Pair<Float, Float>? = null
    private var dragNow: Pair<Float, Float>? = null

    fun setGrid(rows: Int, cols: Int, c: Array<BooleanArray>) { isGrid = true; cells = c; val old = c.map { it.clone() }; first = { old.forEachIndexed { i, r -> r.copyInto(cells[i]) } }; invalidate() }
    fun setRegions(r: MutableList<RectF>, max: Int) { isGrid = false; regions = r; maxRegions = max; val old = r.map { RectF(it) }; first = { regions.clear(); regions += old.map { RectF(it) } }; invalidate() }
    /** Back to the area the recorder has now. */
    fun reset() { first(); invalidate() }
    fun setPicture(b: Bitmap) { bmp = b; requestLayout(); invalidate() }
    fun noPicture() { message = "Picture Not Available"; invalidate() }
    fun undo() { if (regions.isNotEmpty()) regions.removeAt(regions.size - 1); invalidate() }
    fun fillAll(on: Boolean) {
        if (isGrid) cells.forEach { it.fill(on) } else if (!on) regions.clear()
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val b = bmp
        val ratio = if (b != null && b.width > 0) b.height.toFloat() / b.width else 9f / 16f
        setMeasuredDimension(width, (width * ratio).toInt())
    }

    init { contentDescription = "Camera picture. Drag to mark the area, or use the buttons below." }
    private fun col(id: Int) = context.getColor(id)
    private val d = ctx.resources.displayMetrics.density

    override fun onDraw(c: Canvas) {
        val b = bmp
        if (b != null) c.drawBitmap(b, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), null)
        else {
            p.style = Paint.Style.FILL
            p.color = col(R.color.video_viewport); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            p.color = col(R.color.video_on_muted); p.textSize = 14 * d; c.drawText(message, (width - p.measureText(message)) / 2, height / 2f, p)
        }
        if (isGrid && cells.isNotEmpty()) {
            val rows = cells.size; val cols = cells[0].size
            val cw = width / cols.toFloat(); val ch = height / rows.toFloat()
            p.strokeWidth = 1f
            for (r in 0 until rows) for (k in 0 until cols) if (cells[r][k]) {
                p.style = Paint.Style.FILL; p.color = col(R.color.video_selection); c.drawRect(k * cw, r * ch, (k + 1) * cw, (r + 1) * ch, p)
                p.color = col(R.color.video_selection_line); c.drawLine(k * cw, (r + 1) * ch, (k + 1) * cw, r * ch, p)
            }
            p.color = col(R.color.video_grid_line)
            for (k in 0..cols) c.drawLine(k * cw, 0f, k * cw, height.toFloat(), p)
            for (r in 0..rows) c.drawLine(0f, r * ch, width.toFloat(), r * ch, p)
        } else {
            for (r in regions) drawRect(c, r, true)
            val s = dragStart; val n = dragNow
            if (s != null && n != null) drawRect(c, norm(s, n), false)
        }
    }

    private fun drawRect(c: Canvas, r: RectF, done: Boolean) {
        val rr = RectF(r.left * width, r.top * height, r.right * width, r.bottom * height)
        if (done) {
            p.style = Paint.Style.FILL; p.color = col(R.color.video_selection); c.drawRect(rr, p)
            p.color = col(R.color.video_selection_line); p.strokeWidth = d
            c.save(); c.clipRect(rr)
            var x = rr.left - rr.height()
            while (x < rr.right) { c.drawLine(x, rr.bottom, x + rr.height(), rr.top, p); x += 12 * d }
            c.restore()
        }
        p.style = Paint.Style.STROKE; p.color = col(if (done) R.color.video_selection_line else R.color.video_on); p.strokeWidth = 2 * d; c.drawRect(rr, p)
        p.style = Paint.Style.FILL
    }

    private fun norm(a: Pair<Float, Float>, b: Pair<Float, Float>) =
        RectF(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        val x = (e.x / width).coerceIn(0f, 1f); val y = (e.y / height).coerceIn(0f, 1f)
        if (isGrid && cells.isNotEmpty()) {
            val r = (y * cells.size).toInt().coerceAtMost(cells.size - 1)
            val k = (x * cells[0].size).toInt().coerceAtMost(cells[0].size - 1)
            if (e.action == MotionEvent.ACTION_DOWN) drawValue = !cells[r][k]
            cells[r][k] = drawValue
            invalidate()
            return true
        }
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { dragStart = x to y; dragNow = x to y }
            MotionEvent.ACTION_MOVE -> dragNow = x to y
            MotionEvent.ACTION_UP -> {
                val s = dragStart
                if (s != null) {
                    val r = norm(s, x to y)
                    if (r.width() > 0.02f && r.height() > 0.02f) {
                        if (regions.size >= maxRegions) regions.removeAt(0)
                        regions.add(r)
                    }
                }
                dragStart = null; dragNow = null
            }
        }
        invalidate()
        return true
    }
}
