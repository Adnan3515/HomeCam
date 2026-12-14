package com.homecam.viewer.rec

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.homecam.viewer.ui.ctrlButton
import com.homecam.viewer.ui.dp
import com.homecam.viewer.ui.note
import com.homecam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

/** One coloured piece of a weekly plan. day: 0 = Monday … 6 = Sunday, 7 = holiday. Minutes 0..1440. */
data class Block(val day: Int, val start: Int, val end: Int, val type: String = "")

/** Reads / writes the two weekly-plan formats the recorder uses. */
object Schedules {
    private val dayNames = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    fun isRecord(root: Element) = root.find("TrackSchedule") != null
    fun hasHoliday(root: Element) = root.find("HolidaySchedule") != null || root.find("HolidayBlockList") != null

    fun mins(t: String?): Int {
        if (t.isNullOrBlank()) return 0
        val p = t.trim().split(":")
        return ((p.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (p.getOrNull(1)?.toIntOrNull() ?: 0)).coerceIn(0, 1440)
    }

    fun time(m: Int) = "%02d:%02d:00".format(m / 60, m % 60)

    fun read(root: Element): List<Block> {
        val out = ArrayList<Block>()
        if (isRecord(root)) {
            root.find("TrackSchedule")?.findAll("ScheduleAction")?.forEach { a ->
                val s = a.child("ScheduleActionStartTime"); val e = a.child("ScheduleActionEndTime")
                val d1 = dayNames.indexOf(s?.text("DayOfWeek")); val d2 = dayNames.indexOf(e?.text("DayOfWeek"))
                if (d1 < 0) return@forEach
                val end = if (d1 != d2) 1440 else mins(e?.text("TimeOfDay"))
                out += Block(d1, mins(s?.text("TimeOfDay")), end, a.find("ActionRecordingMode")?.textContent?.trim() ?: "CMR")
            }
            root.find("HolidaySchedule")?.findAll("ScheduleAction")?.forEach { a ->
                out += Block(7, mins(a.child("ScheduleActionStartTime")?.text("TimeOfDay")),
                    mins(a.child("ScheduleActionEndTime")?.text("TimeOfDay")).let { if (it == 0) 1440 else it },
                    a.find("ActionRecordingMode")?.textContent?.trim() ?: "CMR")
            }
        } else {
            root.find("TimeBlockList")?.childElements()?.forEach { b ->
                val d = (b.text("dayOfWeek")?.toIntOrNull() ?: return@forEach) - 1
                val r = b.child("TimeRange")
                out += Block(d, mins(r?.text("beginTime")), mins(r?.text("endTime")))
            }
            root.find("HolidayBlockList")?.childElements()?.forEach { b ->
                val r = b.child("TimeRange")
                out += Block(7, mins(r?.text("beginTime")), mins(r?.text("endTime")))
            }
        }
        return out
    }

    fun write(root: Element, blocks: List<Block>) {
        val sorted = blocks.filter { it.end > it.start }.sortedWith(compareBy({ it.day }, { it.start }))
        if (isRecord(root)) {
            val ts = root.find("TrackSchedule")!!
            val sb = ts.find("ScheduleBlock") ?: ts.let {
                val list = it.child("ScheduleBlockList") ?: it.add("ScheduleBlockList")
                list.add("ScheduleBlock").also { b ->
                    b.add("ScheduleBlockGUID", "{00000000-0000-0000-0000-000000000000}")
                    b.add("ScheduleBlockType", "www.std-cgi.com/racm/schedule/ver10")
                }
            }
            sb.childElements().filter { it.tagName == "ScheduleAction" }.forEach { sb.removeChild(it) }
            var id = 1
            for (b in sorted.filter { it.day < 7 }) sb.appendChild(action(sb, id++, b, dayNames[b.day]))
            root.find("HolidaySchedule")?.find("ScheduleBlock")?.let { hb ->
                hb.childElements().filter { it.tagName == "ScheduleAction" }.forEach { hb.removeChild(it) }
                var hid = 1
                for (b in sorted.filter { it.day == 7 }) hb.appendChild(action(hb, hid++, b, null))
            }
        } else {
            val list = root.find("TimeBlockList") ?: root.add("TimeBlockList")
            list.clear()
            for (b in sorted.filter { it.day < 7 }) {
                val tb = list.add("TimeBlock")
                tb.add("dayOfWeek", (b.day + 1).toString())
                val r = tb.add("TimeRange"); r.add("beginTime", time(b.start)); r.add("endTime", time(b.end))
            }
            root.find("HolidayBlockList")?.let { hl ->
                hl.clear()
                for (b in sorted.filter { it.day == 7 }) {
                    val tb = hl.add("TimeBlock")
                    val r = tb.add("TimeRange"); r.add("beginTime", time(b.start)); r.add("endTime", time(b.end))
                }
            }
        }
    }

    private fun action(parent: Element, id: Int, b: Block, day: String?): Element {
        val d = parent.ownerDocument
        val a = d.createElement("ScheduleAction")
        a.add("id", id.toString())
        val s = a.add("ScheduleActionStartTime"); if (day != null) s.add("DayOfWeek", day); s.add("TimeOfDay", time(b.start))
        val e = a.add("ScheduleActionEndTime"); if (day != null) e.add("DayOfWeek", day); e.add("TimeOfDay", time(b.end))
        a.add("ScheduleDSTEnable", "false"); a.add("Description", "nothing")
        val act = a.add("Actions")
        act.add("Record", "true"); act.add("Log", "false"); act.add("SaveImg", "false")
        act.add("ActionRecordingMode", b.type.ifEmpty { "CMR" })
        return a
    }

    fun encode(blocks: List<Block>) = blocks.joinToString(";") { "${it.day},${it.start},${it.end},${it.type}" }
    fun decode(s: String) = s.split(";").filter { it.isNotBlank() }.mapNotNull {
        val p = it.split(","); runCatching { Block(p[0].toInt(), p[1].toInt(), p[2].toInt(), p.getOrElse(3) { "" }) }.getOrNull()
    }

    init {
        Doc.specialAppliers["__schedule__"] = { doc, v -> (doc as? XmlDoc)?.let { write(it.root, decode(v)) } }
    }

    fun color(type: String): Int = when (type) {
        "MOTION" -> 0xFF4CAF50.toInt()
        "ALARM" -> 0xFFE53935.toInt()
        "ALARMORMOTION", "MOTIONORALARM" -> 0xFFFF9800.toInt()
        "ALARMANDMOTION" -> 0xFF81D4FA.toInt()
        "EDR" -> 0xFFAB47BC.toInt()
        else -> 0xFF5B7BE8.toInt()
    }
}

/** Draws the week as rows of 24-hour bars; tapping a row calls [onDay]. */
@SuppressLint("ViewConstructor")
class WeekView(ctx: Context, var blocks: List<Block>, private val rows: Int, private val onDay: (Int) -> Unit) : View(ctx) {
    private val labels = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun", "Holiday")
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rowH = 34 * ctx.resources.displayMetrics.density
    private val labelW = 62 * ctx.resources.displayMetrics.density

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), (rowH * rows + rowH * 0.7f).toInt())

    override fun onDraw(c: Canvas) {
        val barW = width - labelW - 8
        p.textSize = rowH * 0.36f
        p.color = 0xFF888888.toInt()
        for (h in 0..24 step 4) c.drawText("$h", labelW + barW * h / 24f - 6, rowH * 0.5f, p)
        for (r in 0 until rows) {
            val top = rowH * 0.7f + r * rowH
            p.color = 0xFFEEEEEE.toInt()
            c.drawText(labels[r], 4f, top + rowH * 0.62f, p)
            p.color = 0xFF33373D.toInt()
            c.drawRect(labelW, top + 4, labelW + barW, top + rowH - 4, p)
            for (b in blocks.filter { it.day == r }) {
                p.color = Schedules.color(b.type)
                c.drawRect(labelW + barW * b.start / 1440f, top + 4, labelW + barW * b.end / 1440f, top + rowH - 4, p)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            val r = ((e.y - rowH * 0.7f) / rowH).toInt()
            if (r in 0 until rows) onDay(r)
        }
        return true
    }
}

/** Loads settings that contain a weekly plan: shows the plan plus the other settings, saved together. */
fun RecPageActivity.scheduleSection(box: LinearLayout, spec: FormSpec) {
    Schedules // make sure the "copy to" helper is registered
    val card = card(box, spec.title)
    val status = note("Loading…")
    card.addView(status)
    val token = pageToken
    lifecycleScope.launch {
        val (doc, err) = withContext(Dispatchers.IO) { loadSpec(spec) }
        val caps = if (doc == null) emptyMap() else withContext(Dispatchers.IO) { Doc.caps(doc.path, spec.capPath) }
        if (token != pageToken) return@launch
        if (doc !is XmlDoc) { status.text = "Not available on this recorder or camera ($err)."; return@launch }
        status.visibility = View.GONE
        doc.skip = spec.hide + SPECIAL_TAGS
        val root = doc.root
        val record = Schedules.isRecord(root)
        val types = if (record) (caps.entries.firstOrNull { it.key.endsWith("ActionRecordingMode") }?.value?.opt
            ?: listOf("CMR", "MOTION", "ALARM", "ALARMORMOTION", "ALARMANDMOTION", "EDR")) else listOf("")
        var blocks = Schedules.read(root)
        val rows = if (Schedules.hasHoliday(root)) 8 else 7
        lateinit var week: WeekView
        fun commit(nb: List<Block>) {
            blocks = nb
            Schedules.write(root, nb)
            doc.dirty = true
            doc.changes["__schedule__"] = Schedules.encode(nb)
            week.blocks = nb
            week.invalidate()
        }
        week = WeekView(this@scheduleSection, blocks, rows) { day -> editDay(day, blocks, types, record) { commit(it) } }
        card.addView(note("Tap a day to change its times."))
        if (record) card.addView(note(types.joinToString("   ") { "■ ${optLabel(it)}" }))
        card.addView(week)
        card.addView(LinearLayout(this@scheduleSection).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ctrlButton("All day, every day") {
                val t = if (record) types.first() else ""
                commit((0 until rows).map { Block(it, 0, 1440, t) })
            }, LinearLayout.LayoutParams(0, dp(46), 1f))
            addView(ctrlButton("Clear all") { commit(emptyList()) }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(6) })
        })
        renderForm(card, doc, caps, spec)
    }
}

private fun RecPageActivity.editDay(day: Int, all: List<Block>, types: List<String>, record: Boolean, done: (List<Block>) -> Unit) {
    val names = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday", "Holiday")
    var mine = all.filter { it.day == day }.sortedBy { it.start }.toMutableList()
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(6), dp(18), 0) }
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun refresh() {
        list.removeAllViews()
        if (mine.isEmpty()) list.addView(note("No times – nothing happens on this day."))
        mine.forEachIndexed { i, b ->
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(TextView(this@editDay).apply {
                    text = "${Schedules.time(b.start).dropLast(3)} – ${Schedules.time(b.end).dropLast(3)}" +
                        if (record) "   ${optLabel(b.type)}" else ""
                    setTextColor(Schedules.color(b.type))
                    textSize = 16f
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ctrlButton("Delete") { mine.removeAt(i); refresh() }, LinearLayout.LayoutParams(dp(96), dp(44)))
            })
        }
    }
    refresh()
    box.addView(list)

    // Add a time range.
    val start = EditText(this).apply { hint = "Start 00:00"; setText("00:00"); inputType = android.text.InputType.TYPE_CLASS_DATETIME }
    val end = EditText(this).apply { hint = "End 24:00"; setText("24:00"); inputType = android.text.InputType.TYPE_CLASS_DATETIME }
    val typeSp = Spinner(this).apply {
        adapter = ArrayAdapter(this@editDay, android.R.layout.simple_spinner_dropdown_item, types.map { optLabel(it) })
    }
    box.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(start, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(end, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    })
    if (record) box.addView(typeSp)
    box.addView(ctrlButton("Add these times") {
        val s = Schedules.mins(start.text.toString()); val e = Schedules.mins(end.text.toString())
        if (e <= s) { toast("End must be after start"); return@ctrlButton }
        val t = if (record) types[typeSp.selectedItemPosition] else ""
        // Cut away any overlap with existing times.
        val cut = ArrayList<Block>()
        for (b in mine) {
            if (b.end <= s || b.start >= e) cut += b
            else {
                if (b.start < s) cut += b.copy(end = s)
                if (b.end > e) cut += b.copy(start = e)
            }
        }
        cut += Block(day, s, e, t)
        if (cut.size > 8) { toast("At most 8 time ranges per day"); return@ctrlButton }
        mine = cut.sortedBy { it.start }.toMutableList(); refresh()
    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)))

    AlertDialog.Builder(this).setTitle(names[day]).setView(android.widget.ScrollView(this).apply { addView(box) })
        .setPositiveButton("OK") { _, _ -> done(all.filter { it.day != day } + mine) }
        .setNeutralButton("Copy to every day") { _, _ ->
            val days = if (day == 7) listOf(7) else (0..6).toList()
            done(all.filter { it.day !in days } + days.flatMap { d -> mine.map { it.copy(day = d) } })
        }
        .setNegativeButton("Cancel", null).show()
}
