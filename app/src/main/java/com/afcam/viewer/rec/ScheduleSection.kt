package com.afcam.viewer.rec

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.afcam.viewer.R
import com.afcam.viewer.ui.HomeDialog
import com.afcam.viewer.ui.WrapRow
import com.afcam.viewer.ui.button
import com.afcam.viewer.ui.dialogBody
import com.afcam.viewer.ui.dp
import com.afcam.viewer.ui.field
import com.afcam.viewer.ui.iconButton
import com.afcam.viewer.ui.note
import com.afcam.viewer.ui.ripple
import com.afcam.viewer.ui.row
import com.afcam.viewer.ui.skeleton
import com.afcam.viewer.ui.startIcon
import com.afcam.viewer.ui.text
import com.afcam.viewer.ui.toast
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

    /** The type's colour; [mark] is drawn on it, so the types can also be told apart without colour. */
    fun color(type: String): Int = when (type) {
        "MOTION", "ALARMANDMOTION" -> R.color.timeline_motion
        "ALARM", "ALARMORMOTION", "MOTIONORALARM" -> R.color.timeline_alarm
        "EDR" -> R.color.success
        else -> R.color.timeline_continuous
    }

    fun mark(type: String): String = when (type) {
        "MOTION" -> "M"; "ALARM" -> "A"; "ALARMORMOTION", "MOTIONORALARM" -> "M/A"; "ALARMANDMOTION" -> "M+A"; "EDR" -> "E"; "CMR" -> "C"; else -> ""
    }

    fun clock(m: Int) = time(m).dropLast(3)
}

private val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday", "Holiday")

/** One day as a 24-hour bar, or (with [hours]) the hour numbers above the bars. */
@SuppressLint("ViewConstructor")
class DayBar(ctx: Context, private val hours: Boolean = false) : View(ctx) {
    var blocks: List<Block> = emptyList(); set(v) { field = v; invalidate() }
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        p.textSize = 12 * d * resources.configuration.fontScale.coerceAtMost(1.3f)
        val base = height / 2f - (p.ascent() + p.descent()) / 2
        if (hours) {
            p.color = context.getColor(R.color.ink_muted)
            for (h in 0..24 step 6) {
                val t = "$h"; val w = p.measureText(t)
                c.drawText(t, (width * h / 24f - w / 2).coerceIn(0f, width - w), base, p)
            }
            return
        }
        p.color = context.getColor(R.color.surface_sunken)
        rect.set(0f, 8 * d, width.toFloat(), height - 8 * d)
        c.drawRoundRect(rect, 4 * d, 4 * d, p)
        for (b in blocks) {
            val x1 = width * b.start / 1440f; val x2 = width * b.end / 1440f
            p.color = context.getColor(Schedules.color(b.type))
            c.drawRect(x1, 8 * d, x2, height - 8 * d, p)
            // A gap in the page's colour keeps neighbours of the same colour apart.
            p.color = context.getColor(R.color.surface)
            c.drawRect(x2 - d, 8 * d, x2, height - 8 * d, p)
            val m = Schedules.mark(b.type); val w = p.measureText(m)
            if (m.isNotEmpty() && x2 - x1 > w + 6 * d) {
                p.color = context.getColor(if (Schedules.color(b.type) == R.color.timeline_alarm) R.color.video_letterbox else R.color.video_on)
                c.drawText(m, (x1 + x2 - w) / 2, base, p)
            }
        }
    }
}

/** The week: one row for each day. Tapping a day opens its times. */
@SuppressLint("ViewConstructor")
class WeekView(ctx: Context, blocks: List<Block>, rows: Int, private val record: Boolean, onDay: (Int) -> Unit) : LinearLayout(ctx) {
    private val bars = ArrayList<Pair<LinearLayout, DayBar>>()

    init {
        orientation = VERTICAL
        val labels = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun", "Holiday")
        fun line(label: String, bar: DayBar, h: Int) = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ctx.text(label, R.style.Type_Label), LayoutParams(ctx.dp(64), -2))
            addView(bar, LayoutParams(0, ctx.dp(h), 1f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        addView(line("", DayBar(ctx, true), 24).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS })
        for (i in 0 until rows) {
            val bar = DayBar(ctx)
            val l = line(labels[i], bar, 48)
            l.ripple(); l.setOnClickListener { onDay(i) }
            bars += l to bar
            addView(l)
        }
        update(blocks)
    }

    fun update(all: List<Block>) = bars.forEachIndexed { i, (line, bar) ->
        val day = all.filter { it.day == i }.sortedBy { it.start }
        bar.blocks = day
        line.contentDescription = DAYS[i] + ", " + if (day.isEmpty()) "Nothing Scheduled" else
            day.joinToString { (if (record) optLabel(it.type) + " " else "") + "${Schedules.clock(it.start)} to ${Schedules.clock(it.end)}" }
    }
}

/** Loads settings that contain a weekly plan: shows the plan plus the other settings, saved together. */
fun RecPageActivity.scheduleSection(box: LinearLayout, spec: FormSpec) {
    Schedules // make sure the "copy to" helper is registered
    val card = card(box, spec.title)
    val waiting = skeleton(5)
    card.addView(waiting)
    val token = pageToken
    lifecycleScope.launch {
        val (doc, err) = withContext(Dispatchers.IO) { loadSpec(spec) }
        val caps = if (doc == null) emptyMap() else withContext(Dispatchers.IO) { Doc.caps(doc.path, spec.capPath) }
        if (token != pageToken) return@launch
        card.removeView(waiting)
        if (doc !is XmlDoc) { card.addView(unavailable(err)); return@launch }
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
            week.update(nb)
        }
        week = WeekView(this@scheduleSection, blocks, rows, record) { day -> editDay(day, blocks, types, record) { commit(it) } }
        card.addView(note("Select a day to change its times."))
        if (record) card.addView(WrapRow(this@scheduleSection, 2).apply {
            for (t in types) addView(text("${Schedules.mark(t)} · ${optLabel(t)}", R.style.Type_BodySm).apply {
                startIcon(R.drawable.ic_dot, getColor(Schedules.color(t)), 12); compoundDrawablePadding = dp(8)
            })
        })
        card.addView(week)
        card.addView(row(
            button("Fill Week") { commit((0 until rows).map { Block(it, 0, 1440, if (record) types.first() else "") }) },
            button("Clear") { commit(emptyList()) },
        ))
        renderForm(card, doc, caps, spec)
    }
}

private fun RecPageActivity.editDay(day: Int, all: List<Block>, types: List<String>, record: Boolean, done: (List<Block>) -> Unit) {
    var mine = all.filter { it.day == day }.sortedBy { it.start }.toMutableList()
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun refresh() {
        list.removeAllViews()
        if (mine.isEmpty()) list.addView(note("Nothing is scheduled on this day."))
        mine.forEachIndexed { i, b ->
            val span = "${Schedules.clock(b.start)} – ${Schedules.clock(b.end)}"
            list.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(span, R.style.Type_BodyLg))
                    if (record) addView(text("${Schedules.mark(b.type)} · ${optLabel(b.type)}", R.style.Type_BodySm, R.color.ink_muted)
                        .apply { startIcon(R.drawable.ic_dot, getColor(Schedules.color(b.type)), 12) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(iconButton(R.drawable.ic_delete, "Delete $span") { mine.removeAt(i); refresh() })
            })
        }
    }
    refresh()

    val start = field("Start Time", "00:00", InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME)
    val end = field("End Time", "24:00", InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME)
    val type = picker("Recording Type", types.map { optLabel(it) })
    val valid = Regex("([01]?\\d|2[0-3]):[0-5]\\d|24:00")
    val add = button("Add Time", icon = R.drawable.ic_add) {
        if (!valid.matches(start.text.trim())) { start.error = "Use hours and minutes, for example 08:30."; return@button }
        if (!valid.matches(end.text.trim())) { end.error = "Use hours and minutes, for example 18:00."; return@button }
        val s = Schedules.mins(start.text.toString()); val e = Schedules.mins(end.text.toString())
        if (e <= s) { end.error = "The end must be after the start."; return@button }
        val t = if (record) types[type.index] else ""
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
        if (cut.size > 8) { toast("8 Times Per Day At Most"); return@button }
        mine = cut.sortedBy { it.start }.toMutableList(); refresh()
    }
    val views = listOfNotNull(list, heading2("New Time"), row(start, end), type.takeIf { record }, add)

    HomeDialog(this).setTitle(DAYS[day]).setView(dialogBody(*views.toTypedArray()))
        .setPositiveButton("Update") { _, _ -> done(all.filter { it.day != day } + mine) }
        .apply {
            if (day < 7) setNeutralButton("Copy To Week") { _, _ ->
                done(all.filter { it.day == 7 } + (0..6).flatMap { d -> mine.map { it.copy(day = d) } })
            }
        }
        .setNegativeButton("Cancel", null).show()
}
