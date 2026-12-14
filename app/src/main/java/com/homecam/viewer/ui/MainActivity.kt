package com.homecam.viewer.ui

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.homecam.viewer.CamPlayer
import com.homecam.viewer.Camera
import com.homecam.viewer.CloudApi
import com.homecam.viewer.Connection
import com.homecam.viewer.ModePref
import com.homecam.viewer.Prefs
import com.homecam.viewer.Workers
import com.homecam.viewer.R
import com.homecam.viewer.Route
import com.homecam.viewer.databinding.ActivityMainBinding
import com.homecam.viewer.databinding.ItemTileBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/** Home screen: all cameras in a 1 / 4 / 9 grid with live previews. */
class MainActivity : SecureActivity() {
    override val allowedForWorkers = true
    private var askedFirstRun = false

    /** Scans the worker QR code shown on the owner's phone. */
    private val scanWorker = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { res ->
        val text = res.contents ?: return@registerForActivityResult
        val err = Workers.applyQr(text)
        if (err != null) { toast(err); return@registerForActivityResult }
        toast("This phone is set up for ${Prefs.workerName}")
        Connection.refresh()
        recreate()
    }

    private fun startWorkerScan() {
        scanWorker.launch(com.journeyapps.barcodescanner.ScanOptions()
            .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
            .setPrompt("Scan the worker code shown on the owner's phone")
            .setBeepEnabled(false)
            .setOrientationLocked(false))
    }

    private fun firstRunChoice() {
        AlertDialog.Builder(this).setTitle("Welcome to HomeCam – whose phone is this?")
            .setItems(arrayOf("Owner – set up the recorder", "Worker – scan code", "Worker – type code")) { _, i ->
                when (i) {
                    0 -> startActivity(Intent(this, SettingsActivity::class.java))
                    1 -> startWorkerScan()
                    2 -> typeWorkerCode()
                }
            }
            .setCancelable(false).show()
    }

    /** For phones whose camera can't scan: type the code shown under the worker's QR code. */
    private fun typeWorkerCode() {
        val input = field("e.g. K7Q2-9ZXM-…", "", android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        AlertDialog.Builder(this).setTitle("Type the worker code")
            .setMessage("It is shown on the owner's phone under the worker's QR code. Dashes and spaces don't matter.")
            .setView(android.widget.LinearLayout(this).apply { setPadding(dp(18), dp(4), dp(18), 0); addView(input, android.widget.LinearLayout.LayoutParams(-1, -2)) })
            .setPositiveButton("OK") { _, _ ->
                val err = Workers.applyQr(input.text.toString())
                if (err != null) {
                    AlertDialog.Builder(this).setTitle("Code not accepted").setMessage(err)
                        .setPositiveButton("Try again") { _, _ -> typeWorkerCode() }.setNegativeButton("Cancel", null).show()
                    return@setPositiveButton
                }
                toast("This phone is set up for ${Prefs.workerName}")
                Connection.refresh()
                recreate()
            }
            .setNegativeButton("Cancel") { _, _ -> if (!Prefs.workerMode && !Prefs.localConfigured && !Prefs.cloudConfigured) firstRunChoice() }
            .show()
    }

    private fun workerInfo() {
        AlertDialog.Builder(this).setTitle("Worker phone")
            .setMessage("Name: ${Prefs.workerName}\nCameras: ${Prefs.workerChannels.size}\n\n" +
                "This phone can only watch live video of these cameras, and only on the home Wi-Fi.")
            .setPositiveButton("OK", null)
            .setNeutralButton("Remove from this phone") { _, _ ->
                AlertDialog.Builder(this).setTitle("Remove the worker setup?")
                    .setMessage("This phone won't be able to watch the cameras until a new code is scanned.")
                    .setPositiveButton("Remove") { _, _ ->
                        Prefs.clearAll(); com.homecam.viewer.LocalApi.logout(); Connection.refresh(); recreate()
                    }.setNegativeButton("Cancel", null).show()
            }.show()
    }
    private lateinit var b: ActivityMainBinding
    private val adapter = TileAdapter()
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        if (Prefs.workerMode) {
            b.modeGroup.visibility = View.GONE
            title = "HomeCam · ${Prefs.workerName}"
        } else suggestLock()

        b.modeGroup.check(
            when (Prefs.mode) { ModePref.AUTO -> R.id.modeAuto; ModePref.LOCAL -> R.id.modeLocal; ModePref.CLOUD -> R.id.modeCloud }
        )
        b.modeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            Prefs.mode = when (id) { R.id.modeLocal -> ModePref.LOCAL; R.id.modeCloud -> ModePref.CLOUD; else -> ModePref.AUTO }
            Connection.refresh()
        }
        b.gridGroup.check(when (Prefs.gridSize) { 1 -> R.id.grid1; 9 -> R.id.grid9; else -> R.id.grid4 })
        b.gridGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            Prefs.gridSize = when (id) { R.id.grid1 -> 1; R.id.grid9 -> 9; else -> 4 }
            applyGrid()
        }

        b.grid.adapter = adapter
        touchHelper.attachToRecyclerView(b.grid)
        applyGrid()
        b.swipe.setOnRefreshListener { Connection.refresh() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Connection.cameras.collect { adapter.submit(Connection.visible()) } }
                launch { Connection.status.collect { b.statusText.text = it; updateEmpty() } }
                launch {
                    Connection.busy.collect {
                        b.busy.visibility = if (it) View.VISIBLE else View.GONE
                        if (!it) b.swipe.isRefreshing = false
                    }
                }
                launch {
                    Connection.route.collect { r ->
                        b.routeChip.text = when (r) { Route.LOCAL -> "WI-FI · LOCAL"; Route.CLOUD -> "CLOUD"; Route.NONE -> "OFFLINE" }
                        b.routeChip.setBackgroundColor(getColor(when (r) {
                            Route.LOCAL -> R.color.local; Route.CLOUD -> R.color.cloud; Route.NONE -> R.color.offline
                        }))
                        adapter.route = r
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

    }

    private fun applyGrid() {
        val cols = when (Prefs.gridSize) { 1 -> 1; 9 -> 3; else -> 2 }
        b.grid.layoutManager = GridLayoutManager(this, cols)
        adapter.notifyDataSetChanged()
    }

    private fun updateEmpty() {
        val empty = adapter.itemCount == 0
        b.empty.visibility = if (empty) View.VISIBLE else View.GONE
        b.empty.text = when {
            Connection.busy.value -> "Connecting…"
            Connection.cameras.value.isNotEmpty() -> "All cameras are hidden. Use ⋮ → Manage cameras to show them."
            else -> b.statusText.text
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!Prefs.activated) return            // the install-code screen is on top
        if (!askedFirstRun && !Prefs.workerMode && !Prefs.localConfigured && !Prefs.cloudConfigured) {
            askedFirstRun = true; firstRunChoice()
        }
        adapter.submit(Connection.visible())   // picks up show / hide changes
        adapter.setActive(true)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        adapter.setActive(false)
    }

    /** Once: recommend the fingerprint lock, so someone holding the phone can't open the cameras. */
    private fun suggestLock() {
        if (Prefs.appLock || Prefs.lockSuggested || AppLock.unavailableReason(this) != null) return
        Prefs.lockSuggested = true
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Protect your cameras?")
            .setMessage("Turn on the fingerprint lock so nobody else who picks up your phone can watch your cameras or change the recorder.")
            .setPositiveButton("Turn on") { _, _ ->
                AppLock.prompt(this, "Turn on fingerprint lock", onSuccess = {
                    Prefs.appLock = true; AppLock.markUnlocked(); toast("Fingerprint lock is on")
                })
            }
            .setNegativeButton("Not now", null).show()
    }

    // ---- Arrange cameras (drag tiles to new places) ----
    private var arranging = false
    private val touchHelper = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
        androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN or
            androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT, 0) {
        override fun isLongPressDragEnabled() = arranging
        override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
            adapter.move(from.bindingAdapterPosition, to.bindingAdapterPosition); return true
        }
        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
        override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
            super.onSelectedChanged(vh, state)
            vh?.itemView?.alpha = 0.7f
        }
        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            vh.itemView.alpha = 1f
            adapter.saveOrder()
        }
    })

    private fun setArranging(on: Boolean) {
        arranging = on
        title = if (on) "Hold & drag to move cameras" else getString(R.string.app_name)
        if (on) toast("Hold a camera, then drag it to its new place. Tap ✓ Done when finished.")
        invalidateOptionsMenu()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (Prefs.workerMode) {
            menu.add(0, 20, 0, "Worker phone")
            return true
        }
        if (arranging) {
            menu.add(0, 9, 0, "✓ Done").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(0, 10, 0, "Reset to camera numbers")
            return true
        }
        menu.add(0, 8, 0, "Arrange cameras")
        menu.add(0, 1, 0, "Playback").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, 2, 0, "Alarms").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, 3, 0, "Gallery")
        menu.add(0, 6, 0, "Manage cameras (show / hide, recording)")
        menu.add(0, 5, 0, "Live previews in grid").apply { isCheckable = true; isChecked = Prefs.gridLive }
        menu.add(0, 7, 0, "Recorder settings (all)")
        menu.add(0, 11, 0, "Workers (live-only users)")
        menu.add(0, 12, 0, "Set up this phone as a worker…")
        menu.add(0, 4, 0, "Settings")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> pickPlaybackCameras()
            2 -> startActivity(Intent(this, AlarmsActivity::class.java))
            3 -> startActivity(Intent(this, GalleryActivity::class.java))
            4 -> startActivity(Intent(this, SettingsActivity::class.java))
            6 -> startActivity(Intent(this, ManageCamerasActivity::class.java))
            7 -> startActivity(Intent(this, com.homecam.viewer.rec.RecorderActivity::class.java))
            8 -> setArranging(true)
            11 -> startActivity(Intent(this, WorkersActivity::class.java))
            12 -> AlertDialog.Builder(this).setTitle("Make this a worker phone?")
                .setMessage("All of this phone's HomeCam settings (recorder admin login, EZVIZ account) will be replaced by the worker's live-only login.")
                .setPositiveButton("Scan code") { _, _ -> startWorkerScan() }
                .setNeutralButton("Type code") { _, _ -> typeWorkerCode() }
                .setNegativeButton("Cancel", null).show()
            20 -> workerInfo()
            9 -> setArranging(false)
            10 -> { Prefs.cameraOrder = emptyList(); adapter.submit(Connection.visible()); setArranging(false) }
            5 -> { Prefs.gridLive = !Prefs.gridLive; item.isChecked = Prefs.gridLive; adapter.notifyDataSetChanged() }
        }
        return true
    }

    /** Playback: tick one or more cameras (up to 16), like the recorder's channel list. */
    private fun pickPlaybackCameras() {
        val cams = Connection.visible()
        if (cams.isEmpty()) { toast("No cameras to show"); return }
        if (cams.size == 1) { startActivity(PlaybackActivity.intent(this, cams[0])); return }
        val ticks = BooleanArray(cams.size)
        val dlg = AlertDialog.Builder(this).setTitle("Playback – choose cameras")
            .setMultiChoiceItems(cams.map { "D${it.index}  ${it.name}" }.toTypedArray(), ticks) { _, i, on -> ticks[i] = on }
            .setPositiveButton("Play", null)
            .setNeutralButton("All", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val all = !ticks.all { it }
                for (i in ticks.indices) { ticks[i] = all; dlg.listView.setItemChecked(i, all) }
            }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosen = cams.filterIndexed { i, _ -> ticks[i] }
                when {
                    chosen.isEmpty() -> toast("Tick at least one camera")
                    chosen.size > 16 -> toast("At most 16 cameras")
                    else -> { dlg.dismiss(); startActivity(PlaybackActivity.intent(this, chosen[0], 0L, chosen.map { it.index })) }
                }
            }
        }
        dlg.show()
    }

    private fun pickCamera(then: (Camera) -> Unit) {
        val cams = Connection.visible()
        if (cams.isEmpty()) { toast("No cameras to show"); return }
        if (cams.size == 1) { then(cams[0]); return }
        AlertDialog.Builder(this).setTitle("Choose camera")
            .setItems(cams.map { it.name }.toTypedArray()) { _, i -> then(cams[i]) }.show()
    }

    private fun tileMenu(cam: Camera) {
        AlertDialog.Builder(this).setTitle(cam.name)
            .setItems(arrayOf("Rename", "Hide this camera", "Recording on / off…", "Arrange cameras (move)")) { _, i ->
                when (i) {
                    0 -> rename(cam)
                    1 -> {
                        Prefs.setHidden(cam.index, true)
                        adapter.submit(Connection.visible())
                        toast("${cam.name} hidden – show it again from Manage cameras")
                    }
                    2 -> startActivity(Intent(this, ManageCamerasActivity::class.java))
                    3 -> setArranging(true)
                }
            }.show()
    }

    private fun rename(cam: Camera) {
        val input = EditText(this).apply { setText(cam.name) }
        AlertDialog.Builder(this).setTitle("Camera name").setView(input)
            .setPositiveButton("Save") { _, _ -> Prefs.setCameraName(cam.index, input.text.toString()); Connection.refresh() }
            .setNegativeButton("Cancel", null).show()
    }

    /** Camera preview pictures, so they aren't downloaded again on every refresh. */
    private val coverCache = android.util.LruCache<Int, android.graphics.Bitmap>(24)

    inner class TileAdapter : RecyclerView.Adapter<TileHolder>() {
        private var items: MutableList<Camera> = mutableListOf()

        fun move(from: Int, to: Int) {
            if (from < 0 || to < 0 || from >= items.size || to >= items.size) return
            items.add(to, items.removeAt(from))
            notifyItemMoved(from, to)
        }

        /** Saves the new order; hidden cameras keep their place after the visible ones. */
        fun saveOrder() {
            val shown = items.map { it.index }
            Prefs.cameraOrder = shown + Prefs.cameraOrder.filter { it !in shown }
        }
        var route: Route = Route.NONE
        private val holders = mutableSetOf<TileHolder>()
        private var active = false

        fun submit(list: List<Camera>) {
            items = list.toMutableList()
            notifyDataSetChanged()
            updateEmpty()
        }

        fun setActive(on: Boolean) {
            active = on
            holders.forEach { if (on) it.startIfReady() else it.stopPlayer() }
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TileHolder {
            val vb = ItemTileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return TileHolder(vb)
        }

        override fun onBindViewHolder(h: TileHolder, position: Int) {
            val cols = (b.grid.layoutManager as GridLayoutManager).spanCount
            val width = (b.grid.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / cols
            h.vb.root.layoutParams = h.vb.root.layoutParams.apply { height = width * 9 / 16 }
            h.bind(items[position], route)
        }

        override fun onViewAttachedToWindow(h: TileHolder) { holders += h; if (active) h.startIfReady() }
        override fun onViewDetachedFromWindow(h: TileHolder) { holders -= h; h.stopPlayer() }
        override fun onViewRecycled(h: TileHolder) { h.stopPlayer() }
    }

    inner class TileHolder(val vb: ItemTileBinding) : RecyclerView.ViewHolder(vb.root), SurfaceHolder.Callback {
        private var cam: Camera? = null
        private var route = Route.NONE
        private var player: CamPlayer? = null
        private var surfaceReady = false

        init {
            vb.surface.holder.addCallback(this)
            vb.root.setOnClickListener {
                if (arranging) toast("Hold and drag to move. Tap ✓ Done when finished.")
                else cam?.let { startActivity(LiveActivity.intent(this@MainActivity, it)) }
            }
            vb.root.setOnLongClickListener { if (arranging || Prefs.workerMode) false else { cam?.let { tileMenu(it) }; true } }
        }

        /** What the video depends on; other changes (name, cover) don't restart a running tile. */
        private fun Camera.videoKey() = listOf(index, localChannel, cloudSerial, cloudCameraNo, blocked, cloudOnline)

        fun bind(c: Camera, r: Route) {
            val old = cam
            val same = old != null && old.videoKey() == c.videoKey() && route == r
            cam = c; route = r
            vb.name.text = if (c.blocked) "🔒 ${c.name}" else c.name
            if (same && player != null) return          // keep the running video
            if (!same) stopPlayer()
            vb.state.text = if (Prefs.gridLive) "" else "Tap to view"
            vb.cover.visibility = View.VISIBLE
            if (!same) vb.cover.setImageDrawable(null)
            loadCover(c)
            if (resumed) startIfReady()
        }

        private fun loadCover(c: Camera) {
            val url = c.coverUrl ?: return
            coverCache.get(c.index)?.let { vb.cover.setImageBitmap(it); return }
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    runCatching {
                        CloudApi.http.newCall(Request.Builder().url(url).build()).execute()
                            .use { it.body()?.bytes() }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    }.getOrNull()
                }
                if (bmp != null) coverCache.put(c.index, bmp)
                if (cam == c && player == null && bmp != null) vb.cover.setImageBitmap(bmp)
            }
        }

        fun startIfReady() {
            val c = cam ?: return
            if (!Prefs.gridLive || !surfaceReady || player != null || route == Route.NONE) return
            if (!c.cloudOnline) { vb.state.text = "Camera offline"; return }
            player = CamPlayer(this@MainActivity, c, route, object : CamPlayer.Listener {
                override fun onState(state: CamPlayer.State, message: String) {
                    vb.state.text = when (state) {
                        CamPlayer.State.CONNECTING -> "Connecting…"
                        CamPlayer.State.PLAYING -> { vb.cover.visibility = View.GONE; "" }
                        CamPlayer.State.FAILED, CamPlayer.State.NEED_CODE -> message
                        else -> ""
                    }
                }
            }).also {
                it.attach(vb.surface.holder)
                it.playLive()
            }
        }

        fun stopPlayer() {
            player?.release()
            player = null
            vb.cover.visibility = View.VISIBLE
        }

        override fun surfaceCreated(holder: SurfaceHolder) {
            surfaceReady = true
            player?.attach(holder) ?: startIfReady()
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            surfaceReady = false
            player?.attach(null)
        }
    }
}
