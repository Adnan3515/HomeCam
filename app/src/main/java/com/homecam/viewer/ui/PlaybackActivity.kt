package com.homecam.viewer.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import com.homecam.viewer.CamPlayer
import com.homecam.viewer.Camera
import com.homecam.viewer.CloudApi
import com.homecam.viewer.Connection
import com.homecam.viewer.LocalApi
import com.homecam.viewer.Prefs
import com.homecam.viewer.R
import com.homecam.viewer.RecordSegment
import com.homecam.viewer.Route
import com.videogo.openapi.EZConstants.EZPlaybackRate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Recorder-style playback: 1/4/8/9/16 layout, cameras ticked in a list play in sync, month calendar
 * with recording marks, zoomable 24-hour time bar, Normal / Event tabs.
 */
class PlaybackActivity : SecureActivity() {
    companion object {
        fun intent(ctx: Context, cam: Camera, at: Long = 0L, more: List<Int> = emptyList()) =
            Intent(ctx, PlaybackActivity::class.java).putExtra("cam", cam).putExtra("at", at)
                .putExtra("more", more.toIntArray())
    }

    /** One video window. */
    private inner class Tile(val index: Int) {
        val root = FrameLayout(this@PlaybackActivity)
        val surface = SurfaceView(this@PlaybackActivity)
        val osd = label(11f, Gravity.TOP or Gravity.START)
        val name = label(11f, Gravity.BOTTOM or Gravity.END)
        val state = label(12f, Gravity.CENTER)
        val border = View(this@PlaybackActivity)
        var cam: Camera? = null
        var player: CamPlayer? = null
        var segments: List<RecordSegment> = emptyList()
        var holder: SurfaceHolder? = null
        var recording = false

        init {
            root.setBackgroundColor(Color.BLACK)
            root.addView(surface, FrameLayout.LayoutParams(-1, -1))
            root.addView(osd); root.addView(name); root.addView(state); root.addView(border, FrameLayout.LayoutParams(-1, -1))
            surface.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) { holder = h; player?.attach(h) }
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
                override fun surfaceDestroyed(h: SurfaceHolder) { holder = null; player?.attach(null) }
            })
            root.onTaps({ select(index) }, { select(index); toggleSolo() })
        }

        private fun label(size: Float, g: Int) = TextView(this@PlaybackActivity).apply {
            textSize = size; setTextColor(Color.WHITE); setShadowLayer(3f, 1f, 1f, Color.BLACK)
            setPadding(dp(4), dp(2), dp(4), dp(2))
            layoutParams = FrameLayout.LayoutParams(-2, -2, g)
        }

        val listener = object : CamPlayer.Listener {
            override fun onState(state: CamPlayer.State, message: String) {
                this@Tile.state.text = when (state) {
                    CamPlayer.State.CONNECTING -> "Loading…"
                    CamPlayer.State.PLAYING, CamPlayer.State.STOPPED -> ""
                    CamPlayer.State.FINISHED -> "End of recording"
                    CamPlayer.State.FAILED, CamPlayer.State.NEED_CODE -> message.ifEmpty { "No recording" }
                }
            }
            override fun onRecording(active: Boolean, file: File?) {
                recording = active
                if (this@Tile.index == selected) clipBtn.text = if (active) "■ Stop clip" else "Save clip"
                name.text = (if (active) "● REC  " else "") + (cam?.let { camLabel(it) } ?: "")
                if (!active && file != null) toast("Clip saved to Movies/HomeCam")
            }
        }

        /** Returns true when the window got a different camera. */
        fun setCamera(c: Camera?): Boolean {
            if (c?.index == cam?.index && (c == null || player != null)) return false
            player?.release(); player = null; segments = emptyList()
            cam = c
            name.text = c?.let { camLabel(it) } ?: ""
            osd.text = ""
            state.text = if (c == null) "" else "Loading…"
            if (c != null) player = CamPlayer(this@PlaybackActivity, c, Connection.route.value, listener).also { p -> holder?.let { p.attach(it) } }
            return true
        }

        fun highlight(on: Boolean) {
            border.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); setStroke(if (on) dp(2) else 1, if (on) 0xFF29B6F6.toInt() else 0xFF333A45.toInt())
            }
        }
    }

    private lateinit var tiles: List<Tile>
    private lateinit var grid: TileGrid
    private lateinit var ruler: TimeRulerView
    private lateinit var month: MonthView
    private lateinit var monthTitle: TextView
    private lateinit var dateLabel: TextView
    private lateinit var pauseBtn: MaterialButton
    private lateinit var speedLabel: TextView
    private lateinit var clipBtn: MaterialButton
    private lateinit var panel: ScrollView
    private lateinit var camList: LinearLayout
    private lateinit var eventBox: LinearLayout
    private lateinit var eventList: LinearLayout
    private lateinit var info: TextView
    private val layoutBtns = mutableMapOf<Int, MaterialButton>()
    private val zoomBtns = mutableMapOf<Int, MaterialButton>()
    private val camChecks = mutableMapOf<Int, CheckBox>()

    private lateinit var cameras: List<Camera>
    private val checked = mutableListOf<Camera>()
    private var layoutCount = 1
    private var selected = 0
    private val day: Calendar = Calendar.getInstance()
    private var paused = false
    private var speedIdx = 2
    private var lastStart = 0L
    private var eventFilter = "All"
    private var tickJob: Job? = null
    private var searchJob: Job? = null
    private var monthJob: Job? = null
    private val osdFmt = SimpleDateFormat("dd-MM-yyyy EEE hh:mm:ss a", Locale.getDefault())
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val speeds = listOf(
        "X1/4" to EZPlaybackRate.EZ_PLAYBACK_RATE_4_1, "X1/2" to EZPlaybackRate.EZ_PLAYBACK_RATE_2_1,
        "X1" to EZPlaybackRate.EZ_PLAYBACK_RATE_1, "X2" to EZPlaybackRate.EZ_PLAYBACK_RATE_2,
        "X4" to EZPlaybackRate.EZ_PLAYBACK_RATE_4, "X8" to EZPlaybackRate.EZ_PLAYBACK_RATE_8,
        "X16" to EZPlaybackRate.EZ_PLAYBACK_RATE_16,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        val start = intent.getSerializableExtra("cam") as Camera
        title = "Playback"
        tiles = (0 until 16).map { Tile(it) }
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cameras = Connection.visible().ifEmpty { listOf(start) }.let { l -> if (l.none { it.index == start.index }) l + start else l }
            .sortedBy { it.index }
        checked += cameras.first { it.index == start.index }
        intent.getIntArrayExtra("more")?.forEach { i ->
            cameras.firstOrNull { it.index == i }?.let { c -> if (checked.none { it.index == i }) checked += c }
        }
        layoutCount = listOf(1, 4, 9, 16).first { it >= checked.size.coerceAtMost(16) }

        val at = intent.getLongExtra("at", 0L)
        if (at > 0) day.timeInMillis = at
        buildUi()
        applyOrientation()
        assignTiles(play = false)
        select(0)
        loadDay(if (at > 0) at else -1L)
        loadMonth()
        startTicker()
    }

    // ---------- UI ----------

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.bg)) }
        grid = TileGrid(this)
        tiles.forEach { grid.addView(it.root); it.highlight(false) }
        root.addView(grid, LinearLayout.LayoutParams(-1, -2))

        // Transport bar, like the recorder: back, forward, pause, slower, speed, faster, full screen
        pauseBtn = ctrlButton("❚❚") { togglePause() }
        speedLabel = TextView(this).apply { text = "X1"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 14f }
        root.addView(row(
            ctrlButton("↺ 30s") { jump(-30) },
            ctrlButton("30s ↻") { jump(30) },
            pauseBtn,
            ctrlButton("«") { changeSpeed(-1) },
            speedLabel,
            ctrlButton("»") { changeSpeed(1) },
            ctrlButton("⛶") { toggleFullscreen() },
        ).apply { setPadding(dp(2), 0, dp(2), 0) })

        // Zoom + current date
        dateLabel = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.CENTER }
        val zoomRow = row(dateLabel)
        listOf(30 to "30m", 60 to "1h", 120 to "2h", 360 to "6h", 1440 to "24h").forEach { (m, t) ->
            val b = ctrlButton(t) { setZoom(m) }; zoomBtns[m] = b; zoomRow.addView(b, LinearLayout.LayoutParams(0, -2, 0.7f))
        }
        (dateLabel.layoutParams as LinearLayout.LayoutParams).weight = 1.6f
        root.addView(zoomRow)

        ruler = TimeRulerView(this) { t -> playAll(t) }
        root.addView(ruler, LinearLayout.LayoutParams(-1, -2))

        // Side panel (below the video in portrait, hidden in full screen)
        panel = ScrollView(this)
        val p = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(24)) }
        panel.addView(p)
        root.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))

        val tabs = TabLayout(this).apply {
            setBackgroundColor(getColor(R.color.surface))
            setTabTextColors(getColor(R.color.text_dim), Color.WHITE)
            addTab(newTab().setText("Normal")); addTab(newTab().setText("Event"))
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(t: TabLayout.Tab) { eventBox.visibility = if (t.position == 1) View.VISIBLE else View.GONE; refreshRuler(); showEvents() }
                override fun onTabUnselected(t: TabLayout.Tab) {}
                override fun onTabReselected(t: TabLayout.Tab) {}
            })
        }
        p.addView(tabs)

        val layoutRow = row()
        listOf(1, 4, 8, 9, 16).forEach { n ->
            val b = ctrlButton(if (n == 1) "▣ 1" else "⊞ $n") { setLayout(n) }
            layoutBtns[n] = b; layoutRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        p.addView(layoutRow)

        // Camera list (tick several cameras to play them together)
        p.addView(heading("Cameras – tick several to play together"))
        camList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (c in cameras) {
            val cb = CheckBox(this).apply {
                text = camLabel(c); setTextColor(Color.WHITE); textSize = 15f
                isChecked = checked.any { it.index == c.index }
                setOnCheckedChangeListener { _, on -> toggleCamera(c, on) }
            }
            camChecks[c.index] = cb
            camList.addView(cb)
        }
        p.addView(camList)

        clipBtn = ctrlButton("Save clip") { toggleClip() }
        p.addView(row(
            ctrlButton("Snapshot") { snapshot() },
            clipBtn,
            ctrlButton("Sound off") { b -> val on = tiles[selected].player?.toggleSound() == true; b.text = if (on) "Sound on" else "Sound off" },
        ))
        info = note("")
        p.addView(info)

        // Event tab content
        eventBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val filterRow = row()
        listOf("All", "Motion", "Alarm", "Other").forEach { f ->
            filterRow.addView(ctrlButton(f) { eventFilter = f; refreshRuler(); showEvents() }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        eventBox.addView(filterRow)
        eventList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        eventBox.addView(eventList)
        p.addView(eventBox)

        // Calendar
        monthTitle = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER }
        p.addView(heading("Date"))
        p.addView(row(
            ctrlButton("«") { shiftMonth(-12) }, ctrlButton("‹") { shiftMonth(-1) },
            monthTitle,
            ctrlButton("›") { shiftMonth(1) }, ctrlButton("»") { shiftMonth(12) },
        ).also { (monthTitle.layoutParams as LinearLayout.LayoutParams).weight = 2.5f })
        month = MonthView(this) { d ->
            day.timeInMillis = d.timeInMillis
            month.selected = d.clone() as Calendar
            loadDay(-1L)
        }
        month.month = day.clone() as Calendar
        month.selected = day.clone() as Calendar
        p.addView(month)
        updateMonthTitle()


        setContentView(root)
        setZoom(1440)
        grid.layoutCount = layoutCount
        markLayoutButtons()
    }

    private fun camLabel(c: Camera) = "D${c.index}  ${c.name}"

    private fun markButtons(map: Map<Int, MaterialButton>, on: Int) = map.forEach { (k, b) ->
        b.backgroundTintList = android.content.res.ColorStateList.valueOf(if (k == on) 0xFF1E88E5.toInt() else 0xFF2A3140.toInt())
    }

    private fun markLayoutButtons() = markButtons(layoutBtns, layoutCount)

    private fun setZoom(min: Int) { ruler.windowMin = min; markButtons(zoomBtns, min) }

    private fun applyOrientation() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val w = resources.displayMetrics.widthPixels
        grid.layoutParams = (grid.layoutParams as LinearLayout.LayoutParams).apply {
            height = if (land) 0 else w * 9 / 16; weight = if (land) 1f else 0f
        }
        panel.visibility = if (land) View.GONE else View.VISIBLE
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        if (land) {
            supportActionBar?.hide()
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            supportActionBar?.show(); ctl.show(WindowInsetsCompat.Type.systemBars())
        }
        grid.requestLayout()
    }

    // ---------- cameras / layout ----------

    private fun toggleCamera(c: Camera, on: Boolean) {
        if (on) {
            if (checked.none { it.index == c.index }) checked += c
            if (checked.size > layoutCount) {
                val n = listOf(1, 4, 9, 16).firstOrNull { it >= checked.size }
                if (n == null) { checked.remove(c); camChecks[c.index]?.isChecked = false; toast("At most 16 cameras"); return }
                layoutCount = n; grid.layoutCount = n; markLayoutButtons()
            }
        } else checked.removeAll { it.index == c.index }
        assignTiles()
        val t = tiles.firstOrNull { it.cam?.index == c.index }
        if (on && t != null) select(t.index)
        else if (tiles[selected].cam == null) select(tiles.indexOfFirst { it.cam != null }.coerceAtLeast(0))
        showEvents()
    }

    private fun setLayout(n: Int) {
        layoutCount = n; grid.layoutCount = n; grid.solo = -1
        while (checked.size > n) { val c = checked.removeAt(checked.size - 1); camChecks[c.index]?.isChecked = false }
        markLayoutButtons()
        assignTiles()
        if (selected >= n) select(0)
    }

    /** Puts the ticked cameras into the tiles, in order; keeps players that stay in place. */
    private fun assignTiles(play: Boolean = true) {
        tiles.forEachIndexed { i, t ->
            if (t.setCamera(checked.getOrNull(i)) && play && t.cam != null)
                searchTile(t) { if (lastStart > 0) { playTile(t, lastStart); if (paused) t.player?.pause() } }
        }
    }

    private fun select(i: Int) {
        selected = i
        tiles.forEachIndexed { k, t -> t.highlight(k == i && layoutCount > 1) }
        clipBtn.text = if (tiles[i].recording) "■ Stop clip" else "Save clip"
        refreshRuler()
        loadMonth()
    }

    private fun toggleSolo() {
        if (layoutCount == 1) return
        grid.solo = if (grid.solo >= 0) -1 else selected
        tiles.forEachIndexed { k, t -> t.highlight(k == selected && grid.solo < 0) }
    }

    // ---------- search ----------

    private fun dayStart() = (day.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }

    /** Searches the day on every ticked camera, then plays from [at] (or the first recording). */
    private fun loadDay(at: Long) {
        val ds = dayStart().timeInMillis
        ruler.dayStart = ds
        ruler.cursor = 0
        dateLabel.text = SimpleDateFormat("EEE dd MMM yyyy", Locale.getDefault()).format(day.time)
        info.text = "Searching recordings…"
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            val active = tiles.filter { it.cam != null }
            active.forEach { it.segments = emptyList() }
            refreshRuler()
            for (t in active) searchTileNow(t)
            refreshRuler(); showEvents()
            val all = active.flatMap { it.segments }
            info.text = if (all.isEmpty()) "No recordings on this day." else "Tap the time bar or a date to play. Double-tap a window to enlarge it."
            val first = all.minOfOrNull { it.start.timeInMillis }
            val startAt = when {
                at > 0 -> at
                first != null -> first
                else -> ds
            }
            playAll(startAt)
        }
    }

    private suspend fun searchTileNow(t: Tile) {
        val c = t.cam ?: return
        val s = dayStart(); val e = (s.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }
        val route = t.player?.route ?: Connection.route.value
        val r = withContext(Dispatchers.IO) {
            runCatching {
                when {
                    route == Route.LOCAL && c.hasLocal -> LocalApi.searchRecords(c.localChannel, s, e)
                    c.cloudSerial != null -> CloudApi.searchRecords(c.cloudSerial, c.cloudCameraNo, s, e)
                    else -> emptyList()
                }
            }
        }
        if (t.cam?.index == c.index) t.segments = Prefs.withoutDeleted(c.localChannel, r.getOrDefault(emptyList()))
        r.exceptionOrNull()?.let { info.text = "Search failed: ${CloudApi.errText(it)}" }
    }

    private fun searchTile(t: Tile, then: () -> Unit) {
        lifecycleScope.launch { searchTileNow(t); refreshRuler(); showEvents(); then() }
    }

    private fun isEventTab() = eventBox.visibility == View.VISIBLE

    private fun matchesFilter(s: RecordSegment): Boolean {
        val l = s.label
        if (l.startsWith("Continuous", true)) return false
        return when (eventFilter) {
            "Motion" -> l.contains("Motion", true)
            "Alarm" -> l.contains("Alarm", true)
            "Other" -> !l.contains("Motion", true) && !l.contains("Alarm", true)
            else -> true
        }
    }

    private fun refreshRuler() {
        if (!::ruler.isInitialized) return
        val segs = tiles[selected].segments
        ruler.segments = if (isEventTab()) segs.filter { matchesFilter(it) } else segs
    }

    private fun showEvents() {
        if (!::eventList.isInitialized) return
        eventList.removeAllViews()
        if (!isEventTab()) return
        val items = tiles.filter { it.cam != null }.flatMap { t -> t.segments.filter { matchesFilter(it) }.map { t to it } }
            .sortedBy { it.second.start.timeInMillis }
        if (items.isEmpty()) { eventList.addView(note("No $eventFilter events on this day for the ticked cameras.")); return }
        for ((t, s) in items) {
            eventList.addView(TextView(this).apply {
                text = "${timeFmt.format(s.start.time)} – ${timeFmt.format(s.end.time)}   D${t.cam!!.index} ${t.cam!!.name}   ${s.label}"
                textSize = 14f; setTextColor(segColor(s.label))
                setPadding(dp(6), dp(10), dp(6), dp(10))
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener { select(t.index); playAll(s.start.timeInMillis) }
            })
        }
    }

    // ---------- calendar ----------

    private fun updateMonthTitle() {
        monthTitle.text = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(month.month.time)
    }

    private fun shiftMonth(n: Int) {
        month.month = (month.month.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, n) }
        updateMonthTitle(); loadMonth()
    }

    /** Marks the days of the shown month that have recordings for the selected camera. */
    private fun loadMonth() {
        if (!::month.isInitialized) return
        val c = tiles[selected].cam ?: return
        val m = month.month.clone() as Calendar
        month.recordDays = emptySet()
        monthJob?.cancel()
        if (Connection.route.value != Route.LOCAL || !c.hasLocal) return
        monthJob = lifecycleScope.launch {
            val days = withContext(Dispatchers.IO) { runCatching { recordDays(c, m) }.getOrDefault(emptySet()) }
            if (tiles[selected].cam?.index == c.index && month.month.get(Calendar.MONTH) == m.get(Calendar.MONTH)) month.recordDays = days
        }
    }

    private fun recordDays(c: Camera, m: Calendar): Set<Int> {
        val cut = Prefs.deletedBefore(c.localChannel)
        val days = recordDaysRaw(c, m)
        if (cut <= 0L) return days
        // Hide days whose recordings were deleted (keep the day of deleting only if it recorded afterwards).
        return days.filter { d ->
            val end = (m.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, d); set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }
            val start = (end.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }
            when {
                end.timeInMillis <= cut -> false
                start.timeInMillis >= cut -> true
                else -> Prefs.withoutDeleted(c.localChannel, LocalApi.searchRecords(c.localChannel, start, end)).isNotEmpty()
            }
        }.toSet()
    }

    private fun recordDaysRaw(c: Camera, m: Calendar): Set<Int> {
        val y = m.get(Calendar.YEAR); val mo = m.get(Calendar.MONTH) + 1
        val track = "${LocalApi.isapiId(c.localChannel)}01"
        val body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><trackDailyParam><year>$y</year><monthOfYear>$mo</monthOfYear></trackDailyParam>"
        val r = LocalApi.isapiRaw("POST", "/ISAPI/ContentMgmt/record/tracks/$track/dailyDistribution", body.toByteArray())
        if (r.ok && r.text.contains("<day")) {
            return Regex("<day>(.*?)</day>", RegexOption.DOT_MATCHES_ALL).findAll(r.text).mapNotNull { d ->
                val x = d.groupValues[1]
                val rec = Regex("<record>\\s*(\\w+)").find(x)?.groupValues?.get(1)
                val n = Regex("<dayOfMonth>\\s*(\\d+)").find(x)?.groupValues?.get(1)?.toIntOrNull()
                if (rec.equals("true", true)) n else null
            }.toSet()
        }
        // Fallback: one search over the whole month
        val s = (m.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }
        val e = (s.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH)); set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }
        val out = mutableSetOf<Int>()
        for (seg in LocalApi.searchRecords(c.localChannel, s, e)) {
            val d = seg.start.clone() as Calendar
            while (!d.after(seg.end) && d.get(Calendar.MONTH) == s.get(Calendar.MONTH)) {
                out += d.get(Calendar.DAY_OF_MONTH)
                d.add(Calendar.DAY_OF_MONTH, 1); d.set(Calendar.HOUR_OF_DAY, 0); d.set(Calendar.MINUTE, 0)
            }
            if (seg.end.get(Calendar.MONTH) == s.get(Calendar.MONTH)) out += seg.end.get(Calendar.DAY_OF_MONTH)
        }
        return out
    }

    // ---------- playback ----------

    private fun playTile(t: Tile, at0: Long) {
        val p = t.player ?: return
        // Never play recordings the user deleted (the recorder may still be erasing them).
        val cut = t.cam?.let { Prefs.deletedBefore(it.localChannel) } ?: 0L
        var at = at0
        if (cut > 0 && at < cut) {
            val next = t.segments.firstOrNull { it.end.timeInMillis > cut }
            if (next == null) { p.stop(); t.state.text = "No recordings (deleted)"; t.osd.text = ""; return }
            at = maxOf(cut, next.start.timeInMillis)
        }
        val cal = Calendar.getInstance().apply { timeInMillis = at }
        t.holder?.let { p.attach(it) }
        val seg = t.segments.firstOrNull { at in it.start.timeInMillis..it.end.timeInMillis }
        if (seg != null) p.playRecord(seg, cal) else p.playAt(cal)
    }

    /** Plays every window from the same moment. */
    private fun playAll(at: Long) {
        val ds = dayStart().timeInMillis
        val t0 = at.coerceIn(ds, ds + 24 * 3600_000L - 1000)
        lastStart = t0
        ruler.cursor = t0
        paused = false; pauseBtn.text = "❚❚"
        speedIdx = 2; speedLabel.text = "X1"
        tiles.filter { it.cam != null }.forEach { playTile(it, t0) }
    }

    private fun currentTime(): Long = tiles[selected].player?.osdTime()?.timeInMillis?.takeIf { it > 0 } ?: lastStart

    private fun jump(sec: Int) {
        val now = currentTime()
        if (now <= 0) return
        playAll(now + sec * 1000L)
    }

    private fun togglePause() {
        paused = !paused
        tiles.forEach { t -> t.player?.let { if (paused) it.pause() else it.resume() } }
        pauseBtn.text = if (paused) "▶" else "❚❚"
    }

    private fun changeSpeed(d: Int) {
        val n = (speedIdx + d).coerceIn(0, speeds.lastIndex)
        if (n == speedIdx) return
        val ok = tiles.mapNotNull { t -> t.player?.let { runCatching { it.setSpeed(speeds[n].second) }.getOrNull() } }.any { it == true }
        if (ok) { speedIdx = n; speedLabel.text = speeds[n].first } else toast("This speed isn't supported")
    }

    private fun startTicker() {
        tickJob = lifecycleScope.launch {
            while (isActive) {
                delay(1000)
                tiles.forEachIndexed { i, t ->
                    if (t.cam == null) return@forEachIndexed
                    val c = t.player?.osdTime()
                    if (c != null && c.timeInMillis > 0) {
                        t.osd.text = osdFmt.format(c.time)
                        if (i == selected) ruler.cursor = c.timeInMillis
                    }
                }
            }
        }
    }

    private fun snapshot() {
        val p = tiles[selected].player ?: return
        lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) { p.snapshot() }
            toast(if (f != null) "Snapshot saved to Pictures/HomeCam" else "Snapshot failed – is video playing?")
        }
    }

    private fun toggleClip() {
        val p = tiles[selected].player ?: return
        if (p.recordFile != null) p.stopRecording()
        else if (!p.startRecording()) toast("Couldn't save – is video playing?")
    }

    private fun toggleFullscreen() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (land) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            grid.solo >= 0 -> toggleSolo()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    override fun onDestroy() {
        super.onDestroy()
        tickJob?.cancel()
        tiles.forEach { it.player?.release(); it.player = null }
    }
}
