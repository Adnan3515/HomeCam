package com.homecam.viewer.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.View
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.homecam.viewer.CamPlayer
import com.homecam.viewer.Camera
import com.homecam.viewer.CloudApi
import com.homecam.viewer.Connection
import com.homecam.viewer.LocalApi
import com.homecam.viewer.Prefs
import com.homecam.viewer.Route
import com.homecam.viewer.databinding.ActivityLiveBinding
import com.videogo.openapi.EZConstants.EZPTZCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Full live view of one camera with all controls. */
class LiveActivity : SecureActivity(), SurfaceHolder.Callback, CamPlayer.Listener {
    override val allowedForWorkers = true
    companion object {
        fun intent(ctx: Context, cam: Camera) = Intent(ctx, LiveActivity::class.java).putExtra("cam", cam)
    }

    private lateinit var b: ActivityLiveBinding
    private lateinit var cam: Camera
    private var player: CamPlayer? = null
    private lateinit var btnSound: Button
    private lateinit var btnRec: Button
    private lateinit var btnTalk: Button
    private lateinit var btnHd: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLiveBinding.inflate(layoutInflater)
        setContentView(b.root)
        @Suppress("DEPRECATION")
        cam = intent.getSerializableExtra("cam") as Camera
        title = cam.name
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        b.surface.holder.addCallback(this)
        buildControls()
        applyVideoLayout(b.videoBox, b.controlsScroll)
        b.videoBox.setOnClickListener { toggleFullscreen() }
        newPlayer()
    }

    private fun newPlayer() {
        player?.release()
        val route = Connection.route.value
        player = CamPlayer(this, cam, route, this).also {
            if (b.surface.holder.surface?.isValid == true) it.attach(b.surface.holder)
            it.playLive()
        }
        btnHd.text = if (player?.isHd == true) "HD" else "SD"
        btnTalk.isEnabled = player?.canTalk == true
    }

    private fun buildControls() {
        val c = b.controls
        btnSound = ctrlButton("Sound off") { btn ->
            val on = player?.toggleSound() ?: false
            btn.text = if (on) "Sound on" else "Sound off"
        }
        val btnShot = ctrlButton("Snapshot") { snapshot() }
        btnRec = ctrlButton("Record") { toggleRecord() }
        btnTalk = ctrlButton("Talk") { toggleTalk() }
        btnHd = ctrlButton("SD") { btn ->
            val p = player ?: return@ctrlButton
            p.setHd(!p.isHd)
            btn.text = if (p.isHd) "HD" else "SD"
        }
        val btnFull = ctrlButton("Full screen") { toggleFullscreen() }
        val btnPlayback = ctrlButton("Playback") { startActivity(PlaybackActivity.intent(this, cam)) }
        val btnCode = ctrlButton("Verify code") { askCode() }

        if (Prefs.workerMode) {
            // Workers: live view only.
            c.addView(row(btnSound, btnHd, btnFull))
            btnShot.visibility = View.GONE; btnRec.visibility = View.GONE; btnTalk.visibility = View.GONE
            val cams = Connection.visible()
            if (cams.size > 1) c.addView(row(
                ctrlButton("◀ Previous camera") { switchCamera(-1) },
                ctrlButton("Next camera ▶") { switchCamera(1) },
            ))
            return
        }
        c.addView(row(btnSound, btnShot, btnRec, btnTalk))
        c.addView(row(btnHd, btnFull, btnPlayback, btnCode))

        // Camera switcher
        val cams = Connection.visible()
        if (cams.size > 1) {
            c.addView(row(
                ctrlButton("◀ Previous camera") { switchCamera(-1) },
                ctrlButton("Next camera ▶") { switchCamera(1) },
            ))
        }

        // Pan / tilt / zoom
        c.addView(heading("Pan · Tilt · Zoom"))
        c.addView(note(if (cam.supportPtz || Connection.route.value == Route.LOCAL)
            "Hold a button to move the camera. Fixed cameras ignore these." else "This camera does not report PTZ support."))
        val grid = GridLayout(this).apply { columnCount = 3 }
        fun cell(v: View?) {
            val lp = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f))
            lp.width = 0
            grid.addView(v ?: View(this), lp)
        }
        cell(holdButton("Zoom −") { ptz("zoom_out", it) })
        cell(holdButton("▲") { ptz("up", it) })
        cell(holdButton("Zoom +") { ptz("zoom_in", it) })
        cell(holdButton("◀") { ptz("left", it) })
        cell(null)
        cell(holdButton("▶") { ptz("right", it) })
        cell(holdButton("Focus −") { ptz("focus_near", it) })
        cell(holdButton("▼") { ptz("down", it) })
        cell(holdButton("Focus +") { ptz("focus_far", it) })
        c.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        c.addView(note("Route: " + when (Connection.route.value) {
            Route.LOCAL -> "home Wi-Fi, directly from the recorder"
            Route.CLOUD -> "EZVIZ cloud"
            Route.NONE -> "offline"
        }))
    }

    private fun switchCamera(step: Int) {
        val cams = Connection.visible()
        if (cams.isEmpty()) return
        val i = cams.indexOfFirst { it.index == cam.index && it.cloudSerial == cam.cloudSerial }
        cam = cams[((if (i < 0) 0 else i) + step + cams.size) % cams.size]
        title = cam.name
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
                toast(r.exceptionOrNull()?.let { "PTZ failed: ${CloudApi.errText(it)}" } ?: "PTZ not supported")
            }
        }
    }

    private fun snapshot() {
        lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) { player?.snapshot() }
            toast(if (f != null) "Snapshot saved to Pictures/HomeCam" else "Snapshot failed – is video playing?")
        }
    }

    private fun toggleRecord() {
        val p = player ?: return
        if (p.recordFile != null) p.stopRecording()
        else if (!p.startRecording()) toast("Recording failed – is video playing?")
    }

    private fun toggleTalk() {
        val p = player ?: return
        if (p.talking) { p.stopTalk(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            return
        }
        btnTalk.text = "Connecting…"
        p.startTalk()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) toggleTalk()
    }

    private fun askCode() {
        val serial = cam.cloudSerial
        if (serial == null) { toast("Only needed for EZVIZ cloud video"); return }
        val input = field("6-letter code on the device label", Prefs.verifyCode(serial))
        AlertDialog.Builder(this).setTitle("Verification code for $serial")
            .setMessage("Encrypted EZVIZ video needs the device's verification code (printed on its label).")
            .setView(input)
            .setPositiveButton("Save") { _, _ -> Prefs.setVerifyCode(serial, input.text.toString()); newPlayer() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toggleFullscreen() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (land) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyVideoLayout(b.videoBox, b.controlsScroll)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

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
        player?.release()
    }

    // ---- SurfaceHolder ----
    override fun surfaceCreated(holder: SurfaceHolder) { player?.attach(holder) }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { player?.attach(null) }

    // ---- CamPlayer.Listener ----
    override fun onState(state: CamPlayer.State, message: String) {
        b.state.text = when (state) {
            CamPlayer.State.CONNECTING -> "Connecting…"
            CamPlayer.State.PLAYING -> ""
            CamPlayer.State.STOPPED -> "Stopped"
            CamPlayer.State.FINISHED -> ""
            CamPlayer.State.FAILED -> message
            CamPlayer.State.NEED_CODE -> { askCode(); message }
        }
    }

    override fun onRecording(active: Boolean, file: File?) {
        b.recBadge.visibility = if (active) View.VISIBLE else View.GONE
        btnRec.text = if (active) "Stop rec" else "Record"
        if (!active && file != null) toast("Video saved to Movies/HomeCam")
    }

    override fun onTalk(active: Boolean, message: String) {
        btnTalk.text = if (active) "Stop talk" else "Talk"
        if (message.isNotEmpty()) toast(message)
    }
}
