package com.afcam.viewer.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import com.google.android.material.button.MaterialButton
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.afcam.viewer.CamPlayer
import com.afcam.viewer.Camera
import com.afcam.viewer.CloudApi
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.Route
import com.afcam.viewer.databinding.ActivityLiveBinding
import com.videogo.openapi.EZConstants.EZPTZCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Full live view of one camera with all controls. */
class LiveActivity : SecureActivity(), CamPlayer.Listener {
    override val allowedForWorkers = true
    companion object {
        /** [full] opens it in full screen straight away; leaving full screen then goes back to where it was opened. */
        fun intent(ctx: Context, cam: Camera, full: Boolean = false) = Intent(ctx, LiveActivity::class.java).putExtra("cam", cam).putExtra("full", full)
    }

    private lateinit var b: ActivityLiveBinding
    private lateinit var cam: Camera
    private var player: CamPlayer? = null
    private val turner by lazy { ScreenTurner(this) }
    private var openedFull = false
    private lateinit var btnSound: MaterialButton
    private lateinit var btnRec: MaterialButton
    private lateinit var btnTalk: MaterialButton
    private lateinit var btnHd: MaterialButton
    private lateinit var btnPtz: MaterialButton
    private lateinit var ptzPanel: LinearLayout
    private var overlaySound: MaterialButton? = null
    private var overlayRec: MaterialButton? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        b = ActivityLiveBinding.inflate(layoutInflater)
        setContentView(b.root)
        @Suppress("DEPRECATION")
        cam = intent.getSerializableExtra("cam") as Camera
        // Workers: take the camera from their permitted list, never from what the intent says.
        if (Prefs.workerMode) cam = Connection.visible().firstOrNull { it.index == cam.index } ?: run { toast("Camera Unavailable"); finish(); return }
        title = cam.name
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        buildControls()
        applyVideoLayout(b.videoBox, b.controlsScroll)
        b.pane.large = true
        b.recBadge.chip("Recording", Tone.DANGER, R.drawable.ic_dot)
        b.talkBadge.chip("Talk On", Tone.DANGER, R.drawable.ic_mic)
        // A tap shows or hides the buttons, a double tap opens or leaves full screen.
        b.pane.onControls = { showOverlay(it) }
        b.pane.onDoubleTap = { toggleFullscreen() }
        if (intent.getBooleanExtra("full", false)) { openedFull = true; if (!landscape()) turner.landscape(true) }
        arrangeBars()
        if (Prefs.workerMode) lifecycleScope.launch {
            // The owner took this camera away, or the phone left the home network: stop at once.
            Connection.cameras.collect { list -> if (list.none { it.index == cam.index }) { toast("Camera No Longer Assigned"); finish() } }
        }
        newPlayer()
        // The phone left the network this video came through (for example the home Wi-Fi): continue on the new one.
        lifecycleScope.launch {
            Connection.route.collect { r ->
                val p = player
                if (r == Route.NONE || p == null || p.route == r || Connection.networkUp(p.route)) return@collect
                Connection.visible().firstOrNull { it.index == cam.index }?.let { cam = it; toast("Connection Switched: ${r.label}"); newPlayer() }
            }
        }
    }

    private fun newPlayer() {
        b.pane.player = null
        player?.release()
        b.pane.resetZoom()
        com.afcam.viewer.Presence.activity = "Live View: ${cam.name}"
        player = CamPlayer(this, cam, Connection.route.value, this).also {
            b.pane.player = it
            it.playLive()
        }
        supportActionBar?.subtitle = "Live View · ${Connection.route.value.label}"
        showSound(false)
        showQuality()
        // Only what this camera and this route can really do.
        btnTalk.visibility = if (!Prefs.workerMode && player?.canTalk == true) View.VISIBLE else View.GONE
        btnPtz.visibility = if (!Prefs.workerMode && (cam.supportPtz || Connection.route.value == Route.LOCAL)) View.VISIBLE else View.GONE
        if (btnPtz.visibility == View.GONE) showPtz(false)
        invalidateOptionsMenu()
    }

    private fun landscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun showSound(on: Boolean) {
        for (btn in listOfNotNull(btnSound, overlaySound)) btn.setIconResource(if (on) R.drawable.ic_sound_on else R.drawable.ic_sound_off)
        btnSound.text = if (on) "Sound On" else "Sound Off"
        btnSound.chosen(on)
        overlaySound?.contentDescription = btnSound.text
    }

    private fun showQuality() {
        val hd = player?.isHd == true
        val auto = player?.fixedHd == null && Prefs.autoQuality
        btnHd.text = (if (auto) "Auto " else "") + if (hd) "HD" else "SD"
        btnHd.contentDescription = "Video Quality, ${btnHd.text}"
        btnHd.chosen(hd)
    }

    /** For this video only; Network Performance in Settings has the choice for all. */
    private fun qualitySheet() {
        val p = player ?: return
        sheet("Video Quality", listOfNotNull(
            Choice("Automatic", sub = "HD when the network carries it, otherwise SD.", on = p.fixedHd == null) { p.setHd(null) }.takeIf { Prefs.autoQuality },
            Choice("HD", sub = "Sharper video that uses more data.", on = if (Prefs.autoQuality) p.fixedHd == true else p.isHd) { p.setHd(true) },
            Choice("SD", sub = "Starts faster on a slow network.", on = if (Prefs.autoQuality) p.fixedHd == false else !p.isHd) { p.setHd(false) },
        ))
    }

    private fun showPtz(on: Boolean) { ptzPanel.visibility = if (on) View.VISIBLE else View.GONE; btnPtz.chosen(on) }

    private fun showOverlay(on: Boolean) { b.overlay.visibility = if (landscape() && (on || b.pane.alwaysShown)) View.VISIBLE else View.GONE }

    /** After opening or turning: the buttons are shown for a moment, so it is clear how to get back. */
    private fun arrangeBars() {
        b.pane.bottomInset = if (landscape()) dp(48) else 0
        b.pane.showControls(); showOverlay(b.pane.controlsShown)
    }

    private fun buildControls() {
        val c = b.controls
        btnSound = control(R.drawable.ic_sound_off, "Sound Off") { showSound(player?.toggleSound() ?: false) }
        btnHd = control(R.drawable.ic_live, "SD") { qualitySheet() }
        btnTalk = control(R.drawable.ic_mic, "Talk") { toggleTalk() }
        btnRec = control(R.drawable.ic_record, "Record") { toggleRecord() }
        btnPtz = control(R.drawable.ic_ptz, "PTZ") { showPtz(ptzPanel.visibility != View.VISIBLE) }
        val btnShot = control(R.drawable.ic_snapshot, "Snapshot") { snapshot() }
        val btnFull = control(R.drawable.ic_fullscreen, "Full Screen") { toggleFullscreen() }
        val btnPlayback = control(R.drawable.ic_playback, "Playback", "Open Playback") { startActivity(PlaybackActivity.intent(this, cam)) }
        ptzPanel = buildPtz()

        // Workers: watching only. No phone recording, snapshot, talk or PTZ.
        val shown = if (Prefs.workerMode) listOfNotNull(btnHd, btnSound, btnFull, btnPlayback.takeIf { cam.index in Prefs.workerPlayChannels })
            else listOf(btnHd, btnSound, btnShot, btnRec, btnTalk, btnPtz, btnPlayback, btnFull)
        c.addView(WrapRow(this, 4).apply { shown.forEach { addView(it) } }, LinearLayout.LayoutParams(-1, -2))
        val more = Connection.visible().size > 1
        if (more) c.addView(row(
            button("Previous Camera", icon = R.drawable.ic_prev) { switchCamera(-1) },
            button("Next Camera", icon = R.drawable.ic_next) { switchCamera(1) }.apply { iconGravity = MaterialButton.ICON_GRAVITY_TEXT_END },
        ))
        c.addView(ptzPanel)
        showPtz(false)

        // The same actions over the video in full screen.
        fun over(icon: Int, what: String, go: () -> Unit) = iconButton(icon, what) { b.pane.showControls(); go() }.apply {
            iconTint = android.content.res.ColorStateList.valueOf(getColor(R.color.video_on))
            b.overlay.addView(this, LinearLayout.LayoutParams(dp(64), dp(48)))
        }
        if (more) over(R.drawable.ic_prev, "Previous Camera") { switchCamera(-1) }
        overlaySound = over(R.drawable.ic_sound_off, "Sound Off") { showSound(player?.toggleSound() ?: false) }
        if (!Prefs.workerMode) {
            over(R.drawable.ic_snapshot, "Snapshot") { snapshot() }
            overlayRec = over(R.drawable.ic_record, "Record") { toggleRecord() }
        }
        if (more) over(R.drawable.ic_next, "Next Camera") { switchCamera(1) }
        over(R.drawable.ic_fullscreen_exit, "Exit Full Screen") { toggleFullscreen() }
    }

    /** Moves the camera itself. Enlarging the picture on the phone is separate (pinch, or the zoom buttons on the video). */
    private fun buildPtz() = card().apply {
        addView(text("PTZ", R.style.Type_Subtitle))
        addView(note("Hold a button to move the camera. Fixed cameras do not move."))
        fun line(vararg v: View) = addView(row(*v))
        line(View(context), holdButton("Up", R.drawable.ic_up) { ptz("up", it) }, View(context))
        line(holdButton("Left", R.drawable.ic_prev) { ptz("left", it) }, holdButton("Down", R.drawable.ic_down) { ptz("down", it) }, holdButton("Right", R.drawable.ic_next) { ptz("right", it) })
        addView(text("Lens", R.style.Type_Label, R.color.ink_secondary).apply { setPadding(0, dp(12), 0, dp(4)) })
        line(holdButton("Zoom Out", R.drawable.ic_zoom_out) { ptz("zoom_out", it) }, holdButton("Zoom In", R.drawable.ic_zoom_in) { ptz("zoom_in", it) })
        line(holdButton("Focus Near") { ptz("focus_near", it) }, holdButton("Focus Far") { ptz("focus_far", it) })
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        if (!Prefs.workerMode && cam.cloudSerial != null) menu.add(0, 1, 0, "Verification Code")
        return true
    }
    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean = if (item.itemId == 1) { askCode(); true } else super.onOptionsItemSelected(item)

    private fun switchCamera(step: Int) {
        val cams = Connection.visible()
        if (cams.isEmpty()) return
        val i = cams.indexOfFirst { it.index == cam.index && it.cloudSerial == cam.cloudSerial }
        cam = cams[((if (i < 0) 0 else i) + step + cams.size) % cams.size]
        title = cam.name
        showPtz(false)
        newPlayer()
    }

    private fun ptz(dir: String, start: Boolean) {
        val route = Connection.route.value
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching {
                if (route == Route.LOCAL && cam.hasLocal) LocalApi.ptz(cam.localChannel, dir, start)
                else if (cam.cloudSerial != null) {
                    val cmd = when (dir) {
                        "up" -> EZPTZCommand.EZPTZCommandUp; "down" -> EZPTZCommand.EZPTZCommandDown
                        "left" -> EZPTZCommand.EZPTZCommandLeft; "right" -> EZPTZCommand.EZPTZCommandRight
                        "zoom_in" -> EZPTZCommand.EZPTZCommandZoomIn; "zoom_out" -> EZPTZCommand.EZPTZCommandZoomOut
                        "focus_near" -> EZPTZCommand.EZPTZCommandFocusNear; else -> EZPTZCommand.EZPTZCommandFocusFar
                    }
                    CloudApi.ptz(cam.cloudSerial!!, cam.cloudCameraNo, cmd, start); true
                } else false
            }
            if (start && r.getOrDefault(false) == false) withContext(Dispatchers.Main) {
                toast(r.exceptionOrNull()?.let { "PTZ Failed: ${CloudApi.errText(it)}" } ?: "PTZ Unavailable For This Camera")
            }
        }
    }

    private fun snapshot() {
        lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) { player?.snapshot() }
            toast(if (f != null) "Snapshot Saved" else "Snapshot Failed. Wait For The Video.")
        }
    }

    private fun toggleRecord() {
        val p = player ?: return
        if (p.recordFile != null) p.stopRecording()
        else if (!p.startRecording()) toast("Recording Failed. Wait For The Video.")
    }

    private fun toggleTalk() {
        val p = player ?: return
        if (p.talking) { p.stopTalk(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            confirm("Allow Microphone", "Talk sends your voice to ${cam.name}. AF Cam uses the microphone only while Talk is on.", "Continue") {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            }
            return
        }
        btnTalk.text = "Connecting"
        p.startTalk()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) toggleTalk()
    }

    private fun askCode() {
        val serial = cam.cloudSerial ?: return
        val input = field("Verification Code", Prefs.verifyCode(serial), android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        HomeDialog(this).setTitle("Verification Code Required")
            .setView(dialogBody(text("${cam.name} sends encrypted video through EZVIZ. Enter the 6-letter code on the device label.", R.style.Type_BodyMd, R.color.ink_secondary), input))
            .setPositiveButton("Save") { _, _ -> Prefs.setVerifyCode(serial, input.text.toString()); newPlayer() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toggleFullscreen() = when {
        !landscape() -> turner.landscape(true)
        openedFull -> finish()
        else -> turner.landscape(false)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!landscape()) openedFull = false
        applyVideoLayout(b.videoBox, b.controlsScroll)
        arrangeBars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (landscape()) toggleFullscreen() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) player?.stop()
    }

    override fun onRestart() {
        super.onRestart()
        player?.playLive()
    }

    override fun onDestroy() {
        super.onDestroy()
        turner.stop()
        player?.release()
    }

    // ---- CamPlayer.Listener ----
    override fun onState(state: CamPlayer.State, message: String) {
        b.pane.show(state, message)
        if (state == CamPlayer.State.NEED_CODE && !Prefs.workerMode) askCode()
    }

    override fun onProgress(stage: com.afcam.viewer.LoadStage) = b.pane.loading(stage)
    override fun onBuffering(on: Boolean) = b.pane.buffering(on)
    override fun onQuality() { if (::btnHd.isInitialized && player != null) showQuality() }

    override fun onRecording(active: Boolean, file: File?) {
        b.recBadge.visibility = if (active) View.VISIBLE else View.GONE
        for (btn in listOfNotNull(btnRec, overlayRec)) { btn.setIconResource(if (active) R.drawable.ic_stop else R.drawable.ic_record); btn.contentDescription = if (active) "Stop Recording" else "Record" }
        btnRec.text = if (active) "Stop" else "Record"
        btnRec.chosen(active, alert = true)
        if (!active && file != null) toast("Recording Saved")
    }

    override fun onTalk(active: Boolean, message: String) {
        btnTalk.text = if (active) "End Talk" else "Talk"
        btnTalk.chosen(active, alert = true)
        b.talkBadge.visibility = if (active) View.VISIBLE else View.GONE
        if (message.isNotEmpty()) toast(message)
    }
}
