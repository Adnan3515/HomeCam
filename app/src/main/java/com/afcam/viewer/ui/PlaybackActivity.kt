package com.afcam.viewer.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import com.afcam.viewer.CamPlayer
import com.afcam.viewer.Camera
import com.afcam.viewer.CloudApi
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.RecordSegment
import com.afcam.viewer.Route
import com.videogo.openapi.EZConstants.EZPlaybackRate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Recorder-style playback: 1/4/8/9/16 layout, cameras ticked in a list play in sync, month calendar
 * with recording marks, zoomable 24-hour time bar, Normal / Event tabs.
 *
 * Workers get the same screen with only the cameras whose recordings the recorder lets them play, and without
 * saving clips or snapshots. The list is checked again before every search and while playing.
 */
class PlaybackActivity : SecureActivity() {
    override val allowedForWorkers = true
    companion object {
        fun intent(ctx: Context, cam: Camera, at: Long = 0L, more: List<Int> = emptyList()) =
            Intent(ctx, PlaybackActivity::class.java).putExtra("cam", cam).putExtra("at", at)
                .putExtra("more", more.toIntArray())
    }

    /** One video window. */
    private inner class Tile(val index: Int) {
        val root = VideoPane(this@PlaybackActivity)
        val osd = label(Gravity.TOP or Gravity.START)
        val name = label(Gravity.BOTTOM or Gravity.START)
        val border = View(this@PlaybackActivity)
        var cam: Camera? = null
        var player: CamPlayer? = null
        var segments: List<RecordSegment> = emptyList()
        /** The day was searched successfully, so "no segments" really means nothing was recorded. */
        var searched = false
        var recording = false
        var started = false

        init {
            root.addView(osd); root.addView(name); root.addView(border, FrameLayout.LayoutParams(-1, -1))
            root.onTap = { select(index) }
            root.onDoubleTap = { if (cam != null) { select(index); doubleTap() } }
            root.onControls = { on ->
                if (on) tiles.forEach { if (it !== this) it.root.hideControls() }     // one window at a time
                showBar()
            }
        }

        private fun label(g: Int) = TextView(this@PlaybackActivity).apply {
            type(R.style.Type_Caption, R.color.video_on); fontFeatureSettings = "tnum"
            setBackgroundColor(getColor(R.color.video_overlay))
            setPadding(dp(4), dp(1), dp(4), dp(1)); visibility = View.GONE
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = FrameLayout.LayoutParams(-2, -2, g)
        }
        fun label(v: TextView, s: String) { v.text = s; v.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }

        val listener = object : CamPlayer.Listener {
            override fun onState(state: CamPlayer.State, message: String) {
                root.show(state, message)
                if (state == CamPlayer.State.FAILED || state == CamPlayer.State.RETRYING) onTrouble(this@Tile)
            }
            override fun onProgress(stage: com.afcam.viewer.LoadStage) {
                root.loading(stage)
                // A reload while the others run at another speed, or are paused: follow them.
                if (stage == com.afcam.viewer.LoadStage.READY) {
                    started = true
                    if (speedIdx != NORMAL) player?.setSpeed(speeds[speedIdx].second)
                    if (paused) player?.pause()
                }
            }
            override fun onBuffering(on: Boolean) = root.buffering(on)
            override fun onRecording(active: Boolean, file: File?) {
                recording = active
                if (this@Tile.index == selected) showClip(active)
                name.text = cam?.let { camLabel(it) } ?: ""
                if (active) { name.text = "Saving Clip · ${name.text}"; name.startIcon(R.drawable.ic_dot, getColor(R.color.danger), 12) } else name.noIcon()
                if (!active && file != null) toast("Recording Saved")
            }
        }

        /** Returns true when the window got a different camera. */
        fun setCamera(c: Camera?): Boolean {
            if (c?.index == cam?.index && (c == null || player != null)) return false
            root.player = null
            player?.release(); player = null; segments = emptyList(); searched = false
            root.resetZoom()
            cam = c
            label(name, c?.let { camLabel(it) } ?: ""); label(osd, "")
            root.contentDescription = c?.name
            if (c == null) root.hideStatus() else root.note("Searching Recordings")
            started = false
            if (c != null) player = CamPlayer(this@PlaybackActivity, c, Connection.route.value, listener, small = layoutCount > 1).also { root.player = it }
            return true
        }

        fun highlight(on: Boolean) {
            border.background = GradientDrawable().apply {
                setStroke(dp(if (on) 2 else 1), getColor(if (on) R.color.primary else R.color.video_letterbox))
            }
        }
    }

    private lateinit var tiles: List<Tile>
    private lateinit var grid: TileGrid
    private lateinit var ruler: TimeRulerView
    private lateinit var month: MonthView
    private lateinit var monthTitle: TextView
    private lateinit var pauseBtn: MaterialButton
    private lateinit var fullBtn: MaterialButton
    private lateinit var speedBtn: MaterialButton
    private lateinit var camsBtn: MaterialButton
    private lateinit var layoutBtn: MaterialButton
    private lateinit var filterBtn: MaterialButton
    private lateinit var zoomRow: View
    private lateinit var legend: View
    private lateinit var clipBtn: MaterialButton
    private lateinit var panel: ScrollView
    /** Time Bar and playback buttons: below the video, or over it in full screen. */
    private lateinit var bar: OverlayBar
    private lateinit var stage: FrameLayout
    private lateinit var page: LinearLayout
    private val turner by lazy { ScreenTurner(this) }
    /** Full screen was opened by double-tapping one of several cameras: leaving it shows all of them again. */
    private var soloByTap = false
    private lateinit var camList: LinearLayout
    private lateinit var eventBox: LinearLayout
    private lateinit var eventList: LinearLayout
    private lateinit var info: TextView
    private val zoomBtns = mutableMapOf<Int, MaterialButton>()
    private val camChecks = mutableMapOf<Int, CheckBox>()

    private lateinit var cameras: List<Camera>
    private val checked = mutableListOf<Camera>()
    private var layoutCount = 1
    private var selected = 0
    private val day: Calendar = Calendar.getInstance()
    private var paused = false
    private val NORMAL = 2
    private var speedIdx = NORMAL
    private var lastStart = 0L
    private var eventFilter = "All"
    private var tickJob: Job? = null
    private var searchJob: Job? = null
    private var monthJob: Job? = null
    private val osdFmt = SimpleDateFormat("dd-MM-yyyy HH:mm:ss", Locale.getDefault())
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val speeds = listOf(
        "×1/4" to EZPlaybackRate.EZ_PLAYBACK_RATE_4_1, "×1/2" to EZPlaybackRate.EZ_PLAYBACK_RATE_2_1,
        "×1" to EZPlaybackRate.EZ_PLAYBACK_RATE_1, "×2" to EZPlaybackRate.EZ_PLAYBACK_RATE_2,
        "×4" to EZPlaybackRate.EZ_PLAYBACK_RATE_4, "×8" to EZPlaybackRate.EZ_PLAYBACK_RATE_8,
        "×16" to EZPlaybackRate.EZ_PLAYBACK_RATE_16,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        title = "Playback"
        tiles = (0 until 16).map { Tile(it) }
        val tab = intent.getBooleanExtra("tab", false)
        supportActionBar?.setDisplayHomeAsUpEnabled(!tab)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Workers: only the recorder's permitted cameras; whatever else the intent contains is ignored.
        val known = if (Prefs.workerMode) permitted() else Connection.visible()
        @Suppress("DEPRECATION")
        val asked = intent.getSerializableExtra("cam") as? Camera
        // Opened from the navigation bar: the cameras of the last time, or the first one.
        val start = if (asked == null) known.firstOrNull { it.index == Prefs.playbackCameras.firstOrNull() } ?: known.firstOrNull()
            else if (Prefs.workerMode) known.firstOrNull { it.index == asked.index } else asked
        if (start == null) { nothingToPlay(asked != null); return }
        cameras = (if (known.none { it.index == start.index }) known + start else known).sortedBy { it.index }
        checked += cameras.first { it.index == start.index }
        (intent.getIntArrayExtra("more")?.toList() ?: if (asked == null) Prefs.playbackCameras else emptyList()).forEach { i ->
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
        if (Prefs.workerMode) watchPermission()
        // The phone left the network these recordings came through: continue on the new one, from the same moment.
        lifecycleScope.launch {
            Connection.route.collect { r ->
                val from = tiles[selected].player?.route ?: return@collect
                if (r == Route.NONE || r == from || Connection.networkUp(from)) return@collect
                currentTime().takeIf { it > 0 }?.let { intent.putExtra("at", it) }
                recreate()
            }
        }
    }

    /** No camera to play: say why, and continue as soon as there is one. */
    private fun nothingToPlay(asked: Boolean) {
        if (asked) { toast("Playback Is Not Allowed For This Camera"); finish(); return }
        val home = Connection.route.value != Route.NONE
        setContentView(withNav(FrameLayout(this).apply {
            addView(emptyState(R.drawable.ic_playback, if (Prefs.workerMode && home) "Playback Unavailable" else "No Cameras Found",
                if (Prefs.workerMode && home) "The owner has not turned on Playback for you." else Connection.status.value, "Refresh") { Connection.refresh() },
                FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }, NAV_PLAYBACK))
        lifecycleScope.launch { Connection.cameras.collect { if ((if (Prefs.workerMode) permitted() else Connection.visible()).isNotEmpty()) recreate() } }
    }

    // ---------- worker permission ----------

    private fun permitted() = Connection.visible().filter { it.index in Prefs.workerPlayChannels }.sortedBy { it.index }

    /** Every 20 s and after any trouble: asks the recorder again and drops cameras the owner took away. */
    private fun watchPermission() {
        lifecycleScope.launch { while (isActive) { delay(20_000); recheck() } }
        lifecycleScope.launch { Connection.cameras.collect { dropForbidden() } }
    }

    private var lastRecheck = 0L
    private fun onTrouble(t: Tile) { if (Prefs.workerMode && t.cam != null) lifecycleScope.launch { recheck() } }

    private suspend fun recheck() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRecheck < 5_000) return
        lastRecheck = now
        withContext(Dispatchers.IO) { runCatching { Connection.recheckWorker() } }
        dropForbidden()
    }

    private fun dropForbidden() {
        val ok = permitted().map { it.index }.toSet()
        if (ok.isEmpty()) { toast("Playback Access Revoked"); finish(); return }
        val gone = cameras.filter { it.index !in ok }
        if (gone.isEmpty()) return
        cameras = cameras.filter { it.index in ok }
        gone.forEach { g -> camChecks.remove(g.index)?.let { camList.removeView(it) }; checked.removeAll { it.index == g.index } }
        toast("Playback Cameras Changed By Owner")
        if (checked.isEmpty()) { checked += cameras[0]; camChecks[cameras[0].index]?.isChecked = true }
        assignTiles()
        if (tiles[selected].cam == null) select(0)
    }

    // ---------- UI ----------

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page = root
        grid = TileGrid(this).apply { setBackgroundColor(getColor(R.color.video_letterbox)) }
        tiles.forEach { grid.addView(it.root); it.highlight(false) }
        stage = FrameLayout(this).apply { addView(grid, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(stage, LinearLayout.LayoutParams(-1, -2))
        bar = OverlayBar(this) { if (landscape()) tiles[selected].root.showControls() }.apply { setBackgroundColor(getColor(R.color.canvas_soft)) }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))

        // Time Bar, with the names of its colours
        ruler = TimeRulerView(this) { t -> playAll(t) }
        ruler.contentDescription = "Time Bar. Use Select Time, Back 30 s or Forward 30 s to move."
        bar.addView(ruler, LinearLayout.LayoutParams(-1, -2))
        val sides = LinearLayout.LayoutParams(-1, -2).apply { marginStart = dp(16); marginEnd = dp(16) }
        legend = WrapRow(this, 4).apply {
            listOf("Continuous", "Motion", "Alarm", "Other").forEach { n ->
                addView(text(n, R.style.Type_Caption, R.color.ink_muted).apply { startIcon(R.drawable.ic_dot, getColor(segColor(n)), 12); setPadding(0, dp(4), 0, 0) })
            }
        }
        bar.addView(legend, sides)

        zoomRow = WrapRow(this, 5).apply {
            listOf(30 to "30 min", 60 to "1 h", 120 to "2 h", 360 to "6 h", 1440 to "24 h").forEach { (m, t) ->
                val b = button(t) { setZoom(m) }.apply { setTextAppearance(R.style.Type_Label); setPadding(0, 0, 0, 0); contentDescription = "Time Bar $t" }
                zoomBtns[m] = b; addView(b)
            }
        }
        bar.addView(zoomRow, LinearLayout.LayoutParams(sides))

        // Playback controls
        pauseBtn = control(R.drawable.ic_pause, "Pause") { togglePause() }
        speedBtn = control(R.drawable.ic_faster, "×1") { speedSheet() }
        bar.addView(WrapRow(this, 5).apply {
            setPadding(0, 0, 0, 0)
            addView(control(R.drawable.ic_back, "Back 30 s") { jump(-30) })
            addView(pauseBtn)
            addView(control(R.drawable.ic_forward, "Forward 30 s") { jump(30) })
            addView(speedBtn)
            fullBtn = control(R.drawable.ic_fullscreen, "Full Screen") { turner.landscape(!landscape()) }
            addView(fullBtn)
        }, LinearLayout.LayoutParams(sides))

        // Below (portrait only): cameras, layout, saving, events, calendar
        panel = ScrollView(this)
        val p = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(24)) }
        panel.addView(p)
        root.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))

        camList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
        for (c in cameras) {
            val cb = CheckBox(this).apply {
                text = camLabel(c); type(R.style.Type_BodyLg); minHeight = dp(48)
                isChecked = checked.any { it.index == c.index }
                setOnCheckedChangeListener { _, on -> toggleCamera(c, on) }
            }
            camChecks[c.index] = cb
            camList.addView(cb, LinearLayout.LayoutParams(-1, -2))
        }
        camsBtn = button("Cameras", icon = R.drawable.ic_live) {
            (camList.parent as? ViewGroup)?.removeView(camList)
            sheet("Cameras", emptyList(), "Select up to 16 cameras. They play from the same moment.", camList).setOnDismissListener { (camList.parent as? ViewGroup)?.removeView(camList) }
        }
        layoutBtn = button(layoutName(layoutCount), icon = R.drawable.ic_grid) {
            sheet("Camera Layout", listOf(1, 4, 8, 9, 16).map { n -> Choice(layoutName(n), on = layoutCount == n) { setLayout(n) } })
        }
        p.addView(row(camsBtn, layoutBtn))

        clipBtn = control(R.drawable.ic_update, "Save Clip") { toggleClip() }
        val sound = control(R.drawable.ic_sound_off, "Sound Off") { b ->
            val on = tiles[selected].player?.toggleSound() == true
            b.text = if (on) "Sound On" else "Sound Off"; b.contentDescription = b.text
            b.setIconResource(if (on) R.drawable.ic_sound_on else R.drawable.ic_sound_off); b.chosen(on)
        }
        val time = control(R.drawable.ic_playback, "Select Time") { pickTime() }
        // Workers may watch, not keep copies.
        p.addView(WrapRow(this, 4).apply {
            (if (Prefs.workerMode) listOf(sound, time) else listOf(control(R.drawable.ic_snapshot, "Snapshot") { snapshot() }, clipBtn, sound, time)).forEach { addView(it) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        info = note("")
        p.addView(info)

        val tabs = TabLayout(this).apply {
            setBackgroundColor(getColor(R.color.canvas_soft))
            setTabTextColors(getColor(R.color.ink_muted), getColor(R.color.primary_text))
            setSelectedTabIndicatorColor(getColor(R.color.primary_text))
            addTab(newTab().setText("Normal")); addTab(newTab().setText("Event"))
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(t: TabLayout.Tab) { eventBox.visibility = if (t.position == 1) View.VISIBLE else View.GONE; refreshRuler(); showEvents() }
                override fun onTabUnselected(t: TabLayout.Tab) {}
                override fun onTabReselected(t: TabLayout.Tab) {}
            })
        }
        p.addView(tabs)
        eventBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        filterBtn = button("All Events", icon = R.drawable.ic_filter) {
            sheet("Event Type", listOf("All", "Motion", "Alarm", "Other").map { f ->
                Choice(filterName(f), on = eventFilter == f) { eventFilter = f; filterBtn.text = filterName(f); refreshRuler(); showEvents() }
            })
        }
        eventBox.addView(filterBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(8) })
        eventList = card(0)
        eventBox.addView(eventList)
        p.addView(eventBox)

        // Calendar
        p.addView(heading("Calendar"))
        monthTitle = text("", R.style.Type_Subtitle).apply { gravity = Gravity.CENTER }
        month = MonthView(this) { d ->
            day.timeInMillis = d.timeInMillis
            month.selected = d.clone() as Calendar
            loadDay(-1L)
        }
        month.month = day.clone() as Calendar
        month.selected = day.clone() as Calendar
        p.addView(card(8).apply {
            addView(row(
                iconButton(R.drawable.ic_prev2, "Previous Year") { shiftMonth(-12) }, iconButton(R.drawable.ic_prev, "Previous Month") { shiftMonth(-1) },
                monthTitle,
                iconButton(R.drawable.ic_next, "Next Month") { shiftMonth(1) }, iconButton(R.drawable.ic_next2, "Next Year") { shiftMonth(12) },
            ).also { (monthTitle.layoutParams as LinearLayout.LayoutParams).weight = 2.5f })
            addView(month)
            addView(text("Days With Recordings", R.style.Type_Caption, R.color.ink_muted).apply { startIcon(R.drawable.ic_dot, getColor(R.color.primary_text), 8) })
        })
        updateMonthTitle()

        setContentView(if (intent.getBooleanExtra("tab", false)) withNav(root, NAV_PLAYBACK) else root)
        setZoom(1440)
        grid.layoutCount = layoutCount
        markLayoutButtons()
    }

    private fun layoutName(n: Int) = if (n == 1) "1 Camera" else "$n Cameras"
    private fun filterName(f: String) = if (f == "All") "All Events" else f

    private fun speedSheet() = sheet("Playback Speed", speeds.mapIndexed { i, s -> Choice(s.first, on = i == speedIdx) { changeSpeed(i) } })
    private fun showSpeed() { speedBtn.text = speeds[speedIdx].first; speedBtn.contentDescription = "Playback Speed ${speeds[speedIdx].first}"; speedBtn.chosen(speedIdx != NORMAL) }

    private fun pickTime() {
        val now = Calendar.getInstance().apply { timeInMillis = currentTime().takeIf { it > 0 } ?: dayStart().timeInMillis }
        val d = com.google.android.material.timepicker.MaterialTimePicker.Builder().setTitleText("Select Time")
            .setTimeFormat(com.google.android.material.timepicker.TimeFormat.CLOCK_24H)
            .setHour(now.get(Calendar.HOUR_OF_DAY)).setMinute(now.get(Calendar.MINUTE)).setPositiveButtonText("Play").setNegativeButtonText("Cancel").build()
        d.addOnPositiveButtonClickListener { playAll(dayStart().apply { set(Calendar.HOUR_OF_DAY, d.hour); set(Calendar.MINUTE, d.minute) }.timeInMillis) }
        d.show(supportFragmentManager, "time")
    }

    private fun camLabel(c: Camera) = c.name

    private fun markLayoutButtons() {
        layoutBtn.text = layoutName(layoutCount); layoutBtn.contentDescription = "Camera Layout: ${layoutName(layoutCount)}"
        camsBtn.text = if (checked.size == 1) "Cameras" else "Cameras (${checked.size})"
    }

    private fun setZoom(min: Int) { ruler.windowMin = min; zoomBtns.forEach { (k, b) -> b.chosen(k == min); b.setTextAppearance(R.style.Type_Label); b.setTextColor(getColor(if (k == min) R.color.primary_text else R.color.ink)) } }

    private fun applyOrientation() {
        if (!::grid.isInitialized) return
        val land = landscape()
        stage.layoutParams = (stage.layoutParams as LinearLayout.LayoutParams).apply {
            height = if (land) 0 else resources.displayMetrics.widthPixels * 9 / 16; weight = if (land) 1f else 0f
        }
        // Sideways the cameras get the whole screen, and the Time Bar with its buttons lies over them when tapped.
        (bar.parent as? ViewGroup)?.removeView(bar)
        if (land) stage.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)) else page.addView(bar, 1, LinearLayout.LayoutParams(-1, -2))
        panel.visibility = if (land) View.GONE else View.VISIBLE
        zoomRow.visibility = panel.visibility; legend.visibility = panel.visibility
        fullBtn.setIconResource(if (land) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        fullBtn.text = if (land) "Exit" else "Full Screen"; fullBtn.contentDescription = if (land) "Exit Full Screen" else "Full Screen"
        immersive(land)
        if (!land && soloByTap) { soloByTap = false; if (grid.solo >= 0) toggleSolo() }
        if (land) tiles[selected].root.showControls()       // shows how to get back, then goes away
        showBar()
        grid.requestLayout()
    }

    private fun landscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun showBar() {
        if (!::bar.isInitialized) return
        val land = landscape()
        bar.visibility = if (!land || tiles.any { it.root.controlsShown } || tiles[0].root.alwaysShown) View.VISIBLE else View.GONE
        if (land && bar.visibility == View.VISIBLE && bar.height == 0) bar.post { insetWindows() } else insetWindows()
    }

    /** Keeps the zoom buttons of a camera that fills the screen above the bar. */
    private fun insetWindows() = tiles.forEachIndexed { i, t -> t.root.bottomInset = if (landscape() && (layoutCount == 1 || grid.solo == i)) bar.height else 0 }

    /** Full screen with only this camera, and back. */
    private fun doubleTap() {
        val many = layoutCount > 1
        when {
            !landscape() -> { if (many && grid.solo < 0) { toggleSolo(); soloByTap = true }; turner.landscape(true) }
            many && !soloByTap -> toggleSolo()
            else -> turner.landscape(false)
        }
    }

    // ---------- cameras / layout ----------

    private fun toggleCamera(c: Camera, on: Boolean) {
        if (on) {
            // One window on a worker's phone: choosing another camera switches to it.
            if (Prefs.workerMode && layoutCount == 1) checked.filter { it.index != c.index }.forEach { o -> checked.remove(o); camChecks[o.index]?.isChecked = false }
            if (checked.none { it.index == c.index }) checked += c
            if (checked.size > layoutCount) {
                val n = listOf(1, 4, 9, 16).firstOrNull { it >= checked.size }
                if (n == null) { checked.remove(c); camChecks[c.index]?.isChecked = false; toast("Select Up To 16 Cameras"); return }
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
        sizeWindows(); markLayoutButtons()
        Prefs.playbackCameras = checked.map { it.index }
        tiles.forEachIndexed { i, t ->
            if (t.setCamera(checked.getOrNull(i)) && play && t.cam != null)
                searchTile(t) { if (lastStart > 0) { playTile(t, lastStart); if (paused) t.player?.pause() } }
        }
    }

    private fun sizeWindows() = tiles.forEachIndexed { i, t -> t.root.large = layoutCount == 1 || grid.solo == i }

    private fun select(i: Int) {
        selected = i
        tiles.forEachIndexed { k, t -> t.highlight(k == i && layoutCount > 1) }
        showClip(tiles[i].recording)
        tiles[i].cam?.let { com.afcam.viewer.Presence.activity = "Playback: ${it.name}" }
        refreshRuler()
        loadMonth()
    }

    private fun showClip(active: Boolean) {
        clipBtn.text = if (active) "Stop" else "Save Clip"; clipBtn.contentDescription = if (active) "Stop Saving Clip" else "Save Clip"
        clipBtn.chosen(active, alert = true)
        clipBtn.setIconResource(if (active) R.drawable.ic_stop else R.drawable.ic_update)
    }

    private fun toggleSolo() {
        if (layoutCount == 1) return
        grid.solo = if (grid.solo >= 0) -1 else selected
        sizeWindows()
        tiles.forEachIndexed { k, t -> t.highlight(k == selected && grid.solo < 0) }
        insetWindows()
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
        supportActionBar?.subtitle = java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL).format(day.time)
        info.text = "Searching Recordings"
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            // The selected camera first; the others are searched meanwhile and join as soon as they are ready.
            val active = tiles.filter { it.cam != null }.sortedBy { if (it.index == selected) -1 else it.index }
            active.forEach { it.segments = emptyList(); it.searched = false; it.player?.stop(); it.root.note("Searching Recordings"); it.label(it.osd, "") }
            refreshRuler()
            val few = kotlinx.coroutines.sync.Semaphore(3)
            val searches = active.associateWith { t -> launch { few.withPermit { searchTileNow(t) }; if (t.index == selected) refreshRuler() } }
            var startAt = at
            if (at <= 0) {
                startAt = ds
                for (t in active) {
                    searches.getValue(t).join()
                    startAt = t.segments.minOfOrNull { it.start.timeInMillis } ?: continue
                    break
                }
            }
            setStart(startAt)
            for (t in active) launch { searches.getValue(t).join(); playTile(t, lastStart); if (paused) t.player?.pause() }
            searches.values.joinAll()
            refreshRuler(); showEvents()
            info.text = if (active.all { it.segments.isEmpty() }) "No Recordings Found. Select Another Date." else "Tap the Time Bar to play from a moment. Double-tap a camera for full screen."
        }
    }

    private suspend fun searchTileNow(t: Tile) {
        val c = t.cam ?: return
        val s = dayStart(); val e = (s.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }
        val route = t.player?.route ?: Connection.route.value
        val growing = e.timeInMillis > System.currentTimeMillis()
        var failed = false
        val r = withContext(Dispatchers.IO) {
            runCatching {
                if (!com.afcam.viewer.Access.playback(c)) { failed = true; return@runCatching emptyList() }
                com.afcam.viewer.Records.get("day $route ${c.index} ${s.timeInMillis}", growing) {
                    when {
                        route == Route.LOCAL && c.hasLocal -> LocalApi.findRecords(c.localChannel, s, e)
                        c.cloudSerial != null -> CloudApi.searchRecords(c.cloudSerial, c.cloudCameraNo, s, e).takeIf { it.isNotEmpty() }
                        else -> emptyList()
                    }
                } ?: emptyList<RecordSegment>().also { failed = route == Route.LOCAL }
            }
        }
        if (t.cam?.index == c.index) {
            t.segments = Prefs.withoutDeleted(c.localChannel, r.getOrDefault(emptyList()))
            t.searched = r.isSuccess && !failed
            if (!t.searched && route == Route.LOCAL && LocalApi.lastError.isNotEmpty()) info.text = LocalApi.lastError
        }
        r.exceptionOrNull()?.let { info.text = "Recording Search Failed. ${CloudApi.errText(it)}" }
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
        if (items.isEmpty()) { eventList.addView(note("No Events Found. Select Another Date Or Event Type.").apply { setPadding(dp(16), dp(12), dp(16), dp(12)) }); return }
        for ((t, s) in items) {
            eventList.addRow(listRow(R.drawable.ic_playback, t.cam!!.name, "${timeFmt.format(s.start.time)} – ${timeFmt.format(s.end.time)}",
                trailing = text(s.label, R.style.Type_Label, R.color.ink_secondary).apply { startIcon(R.drawable.ic_dot, getColor(segColor(s.label)), 12) }) {
                select(t.index); playAll(s.start.timeInMillis)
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
        val t = tiles[selected]; val c = t.cam ?: return
        val m = month.month.clone() as Calendar
        month.recordDays = emptySet()
        monthJob?.cancel()
        if (Connection.route.value != Route.LOCAL || !c.hasLocal) return
        monthJob = lifecycleScope.launch {
            // The video first: the calendar's marks can wait until it plays.
            withTimeoutOrNull(4_000) { while (!t.started && t.player != null) delay(100) }
            val days = withContext(Dispatchers.IO) { runCatching {
                val now = Calendar.getInstance()
                val growing = m.get(Calendar.MONTH) == now.get(Calendar.MONTH) && m.get(Calendar.YEAR) == now.get(Calendar.YEAR)
                com.afcam.viewer.Records.get("month ${c.index} ${m.get(Calendar.YEAR)}-${m.get(Calendar.MONTH)} ${Prefs.deletedBefore(c.localChannel)}", growing) { recordDays(c, m) } ?: emptySet() }.getOrDefault(emptySet()) }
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
            if (next == null) { p.stop(); t.root.note("Recordings Deleted"); t.label(t.osd, ""); return }
            at = maxOf(cut, next.start.timeInMillis)
        }
        val cal = Calendar.getInstance().apply { timeInMillis = at }
        // Nothing recorded from here on: don't make the recorder try (and fail) again and again.
        if (t.searched && t.segments.none { it.end.timeInMillis > at }) {
            p.stop(); t.label(t.osd, "")
            t.root.note(if (t.segments.isEmpty()) "No Recordings Found" else "No Later Recordings")
            return
        }
        p.recordingsEnd = t.segments.maxOfOrNull { it.end.timeInMillis } ?: 0L
        val seg = t.segments.firstOrNull { at in it.start.timeInMillis..it.end.timeInMillis }
        if (seg != null) p.playRecord(seg, cal) else p.playAt(cal)
    }

    private fun setStart(at: Long) {
        val ds = dayStart().timeInMillis
        val t0 = at.coerceIn(ds, ds + 24 * 3600_000L - 1000)
        lastStart = t0
        ruler.cursor = t0
        showPaused(false)
        speedIdx = NORMAL; showSpeed()
    }

    /** Plays every window from the same moment. */
    private fun playAll(at: Long) {
        setStart(at)
        tiles.filter { it.cam != null }.sortedBy { if (it.index == selected) -1 else it.index }.forEach { playTile(it, lastStart) }
    }

    private fun currentTime(): Long = tiles[selected].player?.osdTime()?.timeInMillis?.takeIf { it > 0 } ?: lastStart

    private fun jump(sec: Int) {
        val now = currentTime()
        if (now <= 0) return
        playAll(now + sec * 1000L)
    }

    private fun togglePause() {
        showPaused(!paused)
        tiles.forEach { t -> t.player?.let { if (paused) it.pause() else it.resume() } }
    }

    private fun showPaused(on: Boolean) {
        paused = on
        pauseBtn.setIconResource(if (on) R.drawable.ic_play else R.drawable.ic_pause)
        pauseBtn.text = if (on) "Play" else "Pause"
        pauseBtn.contentDescription = if (on) "Play" else "Pause"
    }

    private fun changeSpeed(n: Int) {
        if (n == speedIdx) return
        val before = speedIdx
        speedIdx = n; showSpeed()             // shown at once; the recorder's answer follows
        val ps = tiles.mapNotNull { it.player }; var left = ps.size; var ok = false
        ps.forEach { p -> p.setSpeed(speeds[n].second) { worked ->
            ok = ok || worked
            if (--left == 0 && !ok && speedIdx == n) { speedIdx = before; showSpeed(); toast("Playback Speed Unavailable") }
        } }
    }

    private fun startTicker() {
        tickJob = lifecycleScope.launch {
            while (isActive) {
                delay(1000)
                tiles.forEachIndexed { i, t ->
                    if (t.cam == null) return@forEachIndexed
                    val c = t.player?.osdTime()
                    if (c != null && c.timeInMillis > 0) {
                        t.label(t.osd, osdFmt.format(c.time))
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
            toast(if (f != null) "Snapshot Saved" else "Snapshot Failed. Wait For The Video.")
        }
    }

    private fun toggleClip() {
        val p = tiles[selected].player ?: return
        if (p.recordFile != null) p.stopRecording()
        else if (!p.startRecording()) toast("Unable To Save Clip. Wait For The Video.")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            landscape() && ::grid.isInitialized -> turner.landscape(false)
            ::grid.isInitialized && grid.solo >= 0 -> toggleSolo()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private var leftAt = 0L

    /** In the background nothing is drawn, so free the recorder's streams; continue from the same moment afterwards. */
    override fun onStop() {
        super.onStop()
        if (!::grid.isInitialized || isChangingConfigurations || isFinishing) return
        leftAt = currentTime()
        tiles.forEach { it.player?.stop() }
    }

    override fun onRestart() {
        super.onRestart()
        if (!::grid.isInitialized) return
        // Reached again from the navigation bar after the cameras or the route changed: start fresh with the same cameras.
        val now = (if (Prefs.workerMode) permitted() else Connection.visible()).map { it.index }.sorted()
        if (intent.getBooleanExtra("tab", false) && now.isNotEmpty() && (now != cameras.map { it.index } || tiles[selected].player?.route != Connection.route.value)) { recreate(); return }
        if (::grid.isInitialized && leftAt > 0) { val p = paused; playAll(leftAt); if (p) togglePause() }
    }

    override fun onDestroy() {
        super.onDestroy()
        tickJob?.cancel(); turner.stop()
        if (::tiles.isInitialized) tiles.forEach { it.root.player = null; it.player?.release(); it.player = null }
    }
}
