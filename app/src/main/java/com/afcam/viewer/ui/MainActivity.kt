package com.afcam.viewer.ui

import android.Manifest
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.afcam.viewer.CamPlayer
import com.afcam.viewer.Camera
import com.afcam.viewer.CloudApi
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.ModePref
import com.afcam.viewer.NetPerf
import com.afcam.viewer.PcLink
import com.afcam.viewer.Prefs
import com.afcam.viewer.Presence
import com.afcam.viewer.Profile
import com.afcam.viewer.R
import com.afcam.viewer.Route
import com.afcam.viewer.Updater
import com.afcam.viewer.databinding.ActivityMainBinding
import com.afcam.viewer.databinding.ItemTileBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/** Home: all cameras in a grid of 1, 4 or 9 with live previews. */
class MainActivity : SecureActivity() {
    override val allowedForWorkers = true
    private var askedFirstRun = false
    private lateinit var b: ActivityMainBinding
    private val adapter = TileAdapter()
    private var resumed = false

    private val layouts = mutableMapOf<Int, MaterialButton>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        title = "Home"
        // A worker without playback has only this screen, so no navigation at all.
        setContentView(if (Prefs.workerMode && Prefs.workerPlayChannels.isEmpty()) b.root else withNav(b.root, NAV_HOME))
        if (Prefs.workerMode) supportActionBar?.subtitle = Prefs.workerName
        else if (Prefs.localConfigured || Prefs.cloudConfigured) suggestLock()

        b.routeButton.setOnClickListener { connectionSheet() }
        for (n in listOf(1, 4, 9)) {
            val btn = button("$n") { Prefs.gridSize = n; applyGrid() }
            btn.contentDescription = if (n == 1) "1 Camera" else "$n Cameras"
            btn.setPadding(0, 0, 0, 0)
            layouts[n] = btn
            b.layouts.addView(btn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
        }

        adapter.setHasStableIds(true)             // a list update doesn't restart cameras that are already playing
        b.grid.adapter = adapter
        touchHelper.attachToRecyclerView(b.grid)
        applyGrid()
        // The size of the grid is known only after it was laid out (and again after turning the phone).
        b.grid.addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or, ob -> if (r - l != or - ol || bt - t != ob - ot) b.grid.post { adapter.notifyDataSetChanged() } }
        b.swipe.setColorSchemeColors(getColor(R.color.primary_text))
        b.swipe.setProgressBackgroundColorSchemeColor(getColor(R.color.surface_raised))
        b.swipe.setOnRefreshListener { Connection.refresh(); adapter.retryFailed() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Connection.cameras.collect { adapter.submit(Connection.visible()) } }
                launch { PcLink.changed.collect { adapter.submit(Connection.visible()) } }
                launch { Updater.state.collect { if (resumed) offerUpdate() } }
                launch { Connection.status.collect { showConnection() } }
                launch { Connection.busy.collect { if (!it) b.swipe.isRefreshing = false; showConnection() } }
                launch { Connection.route.collect { r -> adapter.route = r; announce(r); showConnection() } }
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && !Prefs.workerMode && Prefs.alarmNotify) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    // ---- Connection ----

    private var lastRoute = Route.NONE
    /** Only a real change between two working routes is worth a message. */
    private fun announce(r: Route) {
        if (r == Route.NONE) return
        if (lastRoute != Route.NONE && lastRoute != r) toast("Connection Switched: ${r.label}")
        lastRoute = r
    }

    private fun showConnection() {
        val r = Connection.route.value
        val busy = Connection.busy.value
        when {
            r == Route.LOCAL -> b.routeChip.chip(r.label, Tone.SUCCESS, R.drawable.ic_wifi)
            r == Route.CLOUD -> b.routeChip.chip(r.label, Tone.SUCCESS, R.drawable.ic_cloud)
            busy -> b.routeChip.chip("Connecting", Tone.INFO, R.drawable.ic_reload)
            Prefs.workerMode && com.afcam.viewer.WorkerCloud.grant == null -> b.routeChip.chip("Home Network Required", Tone.DANGER, R.drawable.ic_offline)
            else -> b.routeChip.chip("Disconnected", Tone.DANGER, R.drawable.ic_offline)
        }
        b.routeButton.contentDescription = "Connection: ${b.routeChip.text}"
        b.busy.visibility = if (busy) View.VISIBLE else View.GONE
        // A lasting problem stays visible above the cameras, with a way to try again.
        val down = r == Route.NONE && !busy && adapter.itemCount > 0
        b.alert.visibility = if (down) View.VISIBLE else View.GONE
        b.alert.removeAllViews()
        if (down) b.alert.addView(alertBox(Connection.status.value, Tone.DANGER, "Retry") { Connection.refresh() })
        updateEmpty()
    }

    /** The route in use, why it failed, and (owner) which route to use. */
    private fun connectionSheet() {
        val r = Connection.route.value
        if (Prefs.workerMode) {
            sheet(Prefs.workerName, listOf(
                Choice("Refresh", R.drawable.ic_reload) { Connection.refresh() },
                Choice("Remove Worker Access", R.drawable.ic_delete, "This phone can no longer view the cameras.", danger = true) { removeWorker() },
            ), (if (Prefs.workerPlayChannels.isEmpty()) "Live View Only" else "Live View And Playback") +
                (if (com.afcam.viewer.WorkerCloud.grant == null) " · Home Network Only" else " · Mobile Access On") + "\n${Connection.status.value}\nWhile AF Cam is open, the owner can see that this phone is online and which camera is open.")
            return
        }
        fun mode(m: ModePref, name: String, icon: Int, sub: String) =
            Choice(name, icon, sub, on = Prefs.mode == m) { Prefs.mode = m; Connection.refresh() }
        sheet("Connection", listOf(
            mode(ModePref.AUTO, "Automatic Connection", R.drawable.ic_network, "Home Network first, otherwise Cloud Connection."),
            mode(ModePref.LOCAL, "Home Network", R.drawable.ic_wifi, "Directly to the recorder only."),
            mode(ModePref.CLOUD, "Cloud Connection", R.drawable.ic_cloud, "Through EZVIZ only."),
            Choice(if (r == Route.NONE) "Retry" else "Refresh", R.drawable.ic_reload) { Connection.refresh() },
        ), listOf(when (r) { Route.LOCAL -> "Connected Directly"; Route.CLOUD -> "Connected Through EZVIZ"; Route.NONE -> "Disconnected" }, Connection.status.value,
            Prefs.lastConnected.takeIf { it > 0 && r == Route.NONE }?.let { "Last connected ${android.text.format.DateUtils.getRelativeTimeSpanString(it)}" } ?: "")
            .filter { it.isNotEmpty() }.joinToString("\n"))
    }

    private fun removeWorker() = confirm("Remove Worker Access?", "This phone can no longer view the cameras until a new worker code is scanned or typed.", "Remove", danger = true) {
        Presence.signOut()
        Prefs.clearAll(); LocalApi.logout(); Connection.refresh(); Presence.restart(); recreate()
    }

    /** New version: tell the owner once per opening, unless "Later" was chosen. */
    private var updateShown = false
    private fun offerUpdate() {
        Updater.confirmInstalled()?.let { v -> updateShown = true; inform("AF Cam Updated", "Version $v is installed."); return }
        val r = Updater.toAnnounce() ?: return
        if (updateShown || !resumed) return
        updateShown = true
        confirm("Update Available", "AF Cam ${r.version} is available. This phone has version ${Updater.installed}.", "View", cancel = "Later",
            onCancel = { Updater.remindLater(this) }) { startActivity(Intent(this, PreferencesActivity::class.java).putExtra("updates", true)) }
    }

    /** A phone held sideways: the cameras get the whole screen. Tablets have room for both. */
    private fun wide() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && resources.configuration.smallestScreenWidthDp < 600
    private val filled get() = wide() && adapter.itemCount > 0 && !arranging

    private val paging = androidx.recyclerview.widget.PagerSnapHelper()

    private fun applyGrid() {
        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        val cols = when (Prefs.gridSize) { 1 -> 1; 9 -> 3; else -> if (tablet) 3 else 2 }
        layouts.forEach { (n, btn) -> btn.chosen(n == Prefs.gridSize) }
        // The same layout manager keeps the running videos when the phone is turned.
        (b.grid.layoutManager as? GridLayoutManager)?.let { it.spanCount = cols } ?: run { b.grid.layoutManager = GridLayoutManager(this, cols) }
        adapter.notifyDataSetChanged()
        applyWide()
    }

    private var isFilled = false
    private fun applyWide() {
        val on = filled
        paging.attachToRecyclerView(if (on && Prefs.gridSize == 1) b.grid else null)     // one camera per swipe
        b.grid.setPadding(0, 0, 0, if (on) 0 else dp(16))
        b.grid.setBackgroundColor(if (on) getColor(R.color.video_letterbox) else 0)
        if (on == isFilled) return
        isFilled = on
        b.header.visibility = if (on) View.GONE else View.VISIBLE
        immersive(on)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyGrid()
    }

    private fun updateEmpty() {
        val empty = adapter.itemCount == 0
        applyWide()
        b.empty.visibility = if (empty) View.VISIBLE else View.GONE
        b.empty.removeAllViews()
        if (!empty) return
        b.empty.addView(when {
            Connection.busy.value -> emptyState(R.drawable.ic_network, "Connecting", "Checking the available connection.")
            Prefs.workerMode && Connection.route.value == Route.LOCAL -> emptyState(R.drawable.ic_live, "No Cameras Assigned", "Ask the owner to assign cameras to your Worker Type.", "Refresh") { Connection.refresh() }
            Prefs.workerMode -> emptyState(R.drawable.ic_offline, if (com.afcam.viewer.WorkerCloud.grant == null) "Home Network Required" else "Disconnected", Connection.status.value, "Retry") { Connection.refresh() }
            Connection.cameras.value.isNotEmpty() -> emptyState(R.drawable.ic_hide, "All Cameras Hidden", "Show a camera again in Cameras.", "Cameras") { startActivity(Intent(this, ManageCamerasActivity::class.java)) }
            !Prefs.localConfigured && !Prefs.cloudConfigured -> emptyState(R.drawable.ic_recorder, "No Recorder Set Up", "Add your recorder to see its cameras here.", "Set Up Recorder") { startActivity(Intent(this, SetupActivity::class.java)) }
            else -> emptyState(R.drawable.ic_live, "No Cameras Found", Connection.status.value, "Refresh") { Connection.refresh() }
        })
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!Prefs.activated) return            // the install-code screen is on top
        if (!askedFirstRun && !Prefs.workerMode && !Prefs.localConfigured && !Prefs.cloudConfigured) {
            askedFirstRun = true; startActivity(Intent(this, RoleActivity::class.java))
        }
        Presence.activity = "Home"
        lifecycleScope.launch {           // not while the cameras are starting
            kotlinx.coroutines.delay(15_000)
            val overdue = System.currentTimeMillis() - Prefs.lastUpdateCheck > 3 * 86_400_000L
            if (resumed && (overdue || !NetPerf.holdBackground || NetPerf.profile != Profile.LOW)) Updater.autoCheck(this@MainActivity)
        }
        offerUpdate()
        adapter.submit(Connection.visible())   // picks up show / hide changes
        adapter.setActive(true)
        showConnection()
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
        confirm("Turn On Fingerprint Lock?", "AF Cam then asks for your fingerprint or phone PIN when it is opened.", "Turn On", cancel = "Not Now") {
            AppLock.prompt(this, "Turn On Fingerprint Lock", onSuccess = { Prefs.appLock = true; AppLock.markUnlocked(); toast("Fingerprint Lock On") })
        }
    }

    // ---- Arrange cameras (drag tiles to new places) ----
    private var arranging = false
    private val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN or
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0) {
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
        adapter.arrange(on)
        applyWide()
        title = if (on) "Arrange Cameras" else "Home"
        supportActionBar?.subtitle = if (on) "Hold a camera, then drag it" else null
        invalidateOptionsMenu()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (Prefs.workerMode) return false
        if (arranging) {
            menu.add(0, 10, 0, "Reset")
            menu.add(0, 9, 0, "Save").setIcon(barIcon(R.drawable.ic_check)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            return true
        }
        menu.add(0, 2, 0, "Events").setIcon(barIcon(R.drawable.ic_alarm)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 8, 0, "Arrange Cameras")
        menu.add(0, 6, 0, "Cameras")
        menu.add(0, 3, 0, "Gallery")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            2 -> startActivity(Intent(this, AlarmsActivity::class.java))
            3 -> startActivity(Intent(this, GalleryActivity::class.java))
            6 -> startActivity(Intent(this, ManageCamerasActivity::class.java))
            8 -> setArranging(true)
            9 -> setArranging(false)
            10 -> { Prefs.cameraOrder = emptyList(); adapter.submit(Connection.visible()); setArranging(false); toast("Camera Order Reset") }
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (arranging) setArranging(false) else finishAffinity() }

    private fun tileMenu(cam: Camera) = sheet(cam.name, listOfNotNull(
        Choice("Open Live View", R.drawable.ic_live) { startActivity(LiveActivity.intent(this, cam)) },
        Choice("Reload Camera", R.drawable.ic_reload) { adapter.reload(cam) }.takeIf { Prefs.gridLive },
        Choice("Open Playback", R.drawable.ic_playback) { startActivity(PlaybackActivity.intent(this, cam)) }.takeIf { !Prefs.workerMode || cam.index in Prefs.workerPlayChannels },
        Choice("Rename Camera", R.drawable.ic_edit) { rename(cam) }.takeIf { !Prefs.workerMode },
        Choice("Hide Camera", R.drawable.ic_hide, "The recorder keeps recording it.") {
            Prefs.setHidden(cam.index, true); adapter.submit(Connection.visible()); toast("Camera Hidden")
        }.takeIf { !Prefs.workerMode },
        Choice("Arrange Cameras", R.drawable.ic_arrange) { setArranging(true) }.takeIf { !Prefs.workerMode },
        Choice("Recorder Recording", R.drawable.ic_storage, "Turn recording on or off, or block the camera.") { startActivity(Intent(this, ManageCamerasActivity::class.java)) }.takeIf { !Prefs.workerMode },
    ), "Channel ${cam.index}")

    private fun rename(cam: Camera) {
        val input = field("Camera Name", cam.name)
        HomeDialog(this).setTitle("Rename Camera").setView(dialogBody(input, note("The name is changed in AF Cam only.")))
            .setPositiveButton("Save") { _, _ -> Prefs.setCameraName(cam.index, input.text.toString()); Connection.refresh(); toast("Changes Saved") }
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
            set(v) { if (field != v) { field = v; notifyDataSetChanged() } }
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
        override fun getItemId(position: Int) = items[position].index.toLong()
        fun reload(c: Camera) = holders.forEach { it.reload(c) }
        /** Buttons are shown on one camera at a time. */
        fun onlyControls(of: TileHolder) = holders.forEach { if (it !== of) it.vb.pane.hideControls() }
        fun retryFailed() = holders.forEach { it.retryFailed() }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TileHolder {
            val vb = ItemTileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return TileHolder(vb)
        }

        override fun onBindViewHolder(h: TileHolder, position: Int) {
            val cols = (b.grid.layoutManager as GridLayoutManager).spanCount
            val width = (b.grid.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / cols
            // Sideways 1, 2 or 3 rows fill the height exactly; otherwise every camera has the shape of its video.
            val rows = when (Prefs.gridSize) { 1 -> 1; 9 -> 3; else -> 2 }
            h.vb.root.layoutParams = h.vb.root.layoutParams.apply { height = if (filled && b.grid.height > 0) b.grid.height / rows else width * 9 / 16 }
            h.vb.name.maxWidth = width - dp(8)
            h.bind(items[position], route)
        }

        fun isActive() = active
        fun arrange(on: Boolean) = holders.forEach { it.arrangeMode(on) }

        override fun onViewAttachedToWindow(h: TileHolder) { holders += h; h.onAttached() }
        override fun onViewDetachedFromWindow(h: TileHolder) { holders -= h; h.onDetached() }
        override fun onViewRecycled(h: TileHolder) { h.stopPlayer() }
    }

    inner class TileHolder(val vb: ItemTileBinding) : RecyclerView.ViewHolder(vb.root) {
        private var cam: Camera? = null
        private var route = Route.NONE
        private var player: CamPlayer? = null
        private var attached = false

        init {
            // A tap shows the camera's buttons, a double tap opens it in full screen.
            vb.pane.onTap = {
                if (arranging) toast("Hold The Camera, Then Drag It")
                else if (!Prefs.gridLive || vb.pane.alwaysShown) open(false)
            }
            vb.pane.onDoubleTap = { if (!arranging) open(true) }
            vb.pane.onControls = { if (it) adapter.onlyControls(this) }
            vb.pane.addControl(R.drawable.ic_live, "Open Live View") { open(false) }
            vb.pane.addControl(R.drawable.ic_more, "Camera Actions") { cam?.let { tileMenu(it) } }
            vb.pane.onHold = { if (!arranging) cam?.let { tileMenu(it) } }
        }

        private fun open(full: Boolean) { cam?.let { startActivity(LiveActivity.intent(this@MainActivity, it, full)) } }
        fun reload(c: Camera) { if (cam?.index == c.index) vb.pane.reload() }

        fun onAttached() { attached = true; if (adapter.isActive()) startIfReady() }
        fun onDetached() { attached = false; stopPlayer() }
        /** A camera that had given up gets a new chance (pull down to refresh). */
        fun retryFailed() { if (player?.state == CamPlayer.State.FAILED) player?.reload() }
        fun arrangeMode(on: Boolean) { vb.pane.gestures = !on; if (on) vb.pane.resetZoom() }

        /** What the video depends on; other changes (name, cover) don't restart a running tile. */
        private fun Camera.videoKey() = if (route == Route.LOCAL) listOf(index, localChannel, blocked, cloudOnline) else listOf(index, cloudSerial, cloudCameraNo, cloudOnline)

        fun bind(c: Camera, r: Route) {
            val old = cam
            val same = old != null && route == r && old.videoKey() == c.videoKey()
            cam = c; route = r
            vb.name.text = c.name
            state(if (c.blocked) "Blocked" else if (!c.cloudOnline) "Camera Offline" else "Not Playing")
            if (c.blocked) vb.name.startIcon(R.drawable.ic_lock, size = 14) else vb.name.noIcon()
            vb.pane.gestures = !arranging
            if (same && player != null && Prefs.gridLive) {
                return          // keep the running video
            }
            stopPlayer()
            if (!same) vb.pane.resetZoom()
            if (Prefs.gridLive) vb.pane.hideStatus() else vb.pane.note("Tap To View")
            if (!same) vb.pane.cover.setImageDrawable(null)
            loadCover(c)
            if (resumed) startIfReady()
        }

        private fun loadCover(c: Camera) {
            val url = c.coverUrl ?: return
            coverCache.get(c.index)?.let { vb.pane.cover.setImageBitmap(it); return }
            lifecycleScope.launch {
                // Where live video starts anyway, the still picture would only compete with it for the network.
                if (Prefs.gridLive && (c.cloudOnline || route == Route.LOCAL)) {
                    if (route == Route.LOCAL) return@launch
                    kotlinx.coroutines.delay(4_000)
                    if (cam != c || player?.state == CamPlayer.State.PLAYING || NetPerf.profile == Profile.LOW) return@launch
                }
                val bmp = withContext(Dispatchers.IO) {
                    runCatching {
                        CloudApi.http.newCall(Request.Builder().url(url).build()).execute()
                            .use { it.body()?.bytes() }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    }.getOrNull()
                }
                if (bmp != null) coverCache.put(c.index, bmp)
                if (cam == c && player?.state != CamPlayer.State.PLAYING && bmp != null) vb.pane.cover.setImageBitmap(bmp)
            }
        }

        fun startIfReady() {
            val c = cam ?: return
            if (!Prefs.gridLive || !attached || player != null || route == Route.NONE) return
            if (!c.cloudOnline) { vb.pane.note("Camera Offline"); state("Camera Offline"); return }
            player = CamPlayer(this@MainActivity, c, route, object : CamPlayer.Listener {
                override fun onState(state: CamPlayer.State, message: String) {
                    vb.pane.show(state, message)
                    state(when (state) {
                        CamPlayer.State.PLAYING -> "Live"
                        CamPlayer.State.CONNECTING, CamPlayer.State.RETRYING -> "Connecting"
                        CamPlayer.State.NEED_CODE -> "Verification Code Required"
                        CamPlayer.State.FAILED -> "Video Unavailable"
                        else -> "Not Playing"
                    })
                }
                override fun onProgress(stage: com.afcam.viewer.LoadStage) = vb.pane.loading(stage)
                override fun onBuffering(on: Boolean) = vb.pane.buffering(on)
            }, small = Prefs.gridSize > 1).also {
                vb.pane.player = it
                it.playLive()
            }
        }

        /** The camera's state in words, for screen readers. On the screen the video itself shows it, or the message over it. */
        private fun state(s: String) {
            vb.tile.contentDescription = "${cam?.name}, ${if (s == "Live") "Connected, Live Video" else s}"
        }

        fun stopPlayer() {
            vb.pane.player = null
            player?.release()
            player = null
        }
    }
}
