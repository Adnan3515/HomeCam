package com.homecam.viewer.ui

import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.homecam.viewer.Camera
import com.homecam.viewer.Connection
import com.homecam.viewer.LocalApi
import com.homecam.viewer.Prefs
import com.homecam.viewer.R
import com.homecam.viewer.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Show / hide cameras in the app, and turn recording on the recorder on / off per camera. */
class ManageCamerasActivity : SecureActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Manage cameras"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(40)) }
        scroll.addView(box)
        setContentView(scroll)

        val cams = Connection.cameras.value
        val local = Connection.route.value == Route.LOCAL
        box.addView(note(
            "Show: hidden cameras disappear from the home grid and camera lists (nothing changes on the recorder).\n" +
                "Recording: turns recording on the recorder on or off for that camera. " +
                "Block others: the recorder disconnects the camera, so other phones and the EZVIZ / Hik-Connect apps " +
                "show it as unreachable, and it isn't recorded while blocked. On home Wi-Fi this app keeps showing it. " +
                if (local) "Your recording schedule is kept, so turning it back on restores it."
                else "This works only on your home Wi-Fi – connect to it to change recording."
        ))
        box.addView(row(
            ctrlButton("Show all") { cams.forEach { Prefs.setHidden(it.index, false) }; recreate() },
            ctrlButton("Hide all") { cams.forEach { Prefs.setHidden(it.index, true) }; recreate() },
        ))
        if (cams.isEmpty()) box.addView(note("No cameras connected."))
        for (cam in cams) box.addView(cameraRow(cam, local))
    }

    private fun cameraRow(cam: Camera, local: Boolean): LinearLayout {
        val name = TextView(this).apply {
            text = cam.name + if (!cam.cloudOnline) "  (offline)" else ""
            textSize = 16f
            setTextColor(getColor(android.R.color.white))
        }
        val show = MaterialSwitch(this).apply {
            text = "Show"
            isChecked = !Prefs.isHidden(cam.index)
            setOnCheckedChangeListener { _, on -> Prefs.setHidden(cam.index, !on) }
        }
        val rec = MaterialSwitch(this).apply {
            text = "Recording"
            isEnabled = false
        }
        val status = TextView(this).apply {
            textSize = 12f
            setTextColor(getColor(R.color.text_dim))
            text = if (local && cam.hasLocal) "Checking recording…" else "Recording can be changed on home Wi-Fi only"
        }

        if (local && cam.hasLocal) {
            lifecycleScope.launch {
                val on = withContext(Dispatchers.IO) { LocalApi.isRecordingEnabled(cam.localChannel) }
                if (on == null) { status.text = LocalApi.lastError; return@launch }
                rec.isChecked = on
                rec.isEnabled = true
                status.text = recText(on)
                rec.setOnCheckedChangeListener(recListener(cam, status))
            }
        }

        val block = MaterialSwitch(this).apply {
            text = "Block other devices"
            isChecked = cam.blocked
            isEnabled = local && cam.hasLocal
        }
        block.setOnCheckedChangeListener(blockListener(cam, status))

        val switches = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(show, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(rec, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(8))
            addView(name); addView(switches); addView(block); addView(status)
        }
    }

    private fun blockListener(cam: Camera, status: TextView): CompoundButton.OnCheckedChangeListener =
        object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(btn: CompoundButton, on: Boolean) {
                val title = if (on) "Block ${cam.name} on all other devices?" else "Unblock ${cam.name}?"
                val msg = if (on)
                    "The recorder will disconnect this camera:\n\n" +
                        "• Other phones, EZVIZ and Hik-Connect will show it as offline / unreachable.\n" +
                        "• It will NOT be recorded while blocked.\n" +
                        "• This app keeps showing it on your home Wi-Fi by connecting to the camera directly " +
                        "(away from home it is unavailable here too)."
                else "The recorder reconnects the camera. Everyone can view it again and recording resumes."
                AlertDialog.Builder(this@ManageCamerasActivity).setTitle(title).setMessage(msg)
                    .setPositiveButton(if (on) "Block" else "Unblock") { _, _ -> apply(btn, on) }
                    .setNegativeButton("Cancel") { _, _ -> revert(btn, !on) }
                    .setOnCancelListener { revert(btn, !on) }
                    .show()
            }

            private fun revert(btn: CompoundButton, value: Boolean) {
                btn.setOnCheckedChangeListener(null); btn.isChecked = value; btn.setOnCheckedChangeListener(this)
            }

            private fun apply(btn: CompoundButton, on: Boolean) {
                btn.isEnabled = false
                status.text = if (on) "Blocking…" else "Unblocking…"
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { LocalApi.setBlocked(cam, on) }
                    btn.isEnabled = true
                    if (ok) {
                        status.text = if (on) "🔒 Blocked – other devices see it as unreachable" else "Unblocked"
                        toast(if (on) "${cam.name} blocked on other devices" else "${cam.name} unblocked")
                        Connection.refresh()
                    } else if (LocalApi.needsCameraPassword != null) {
                        revert(btn, !on)
                        status.text = ""
                        askCameraPassword(LocalApi.needsCameraPassword!!) { apply(btn.also { revert(it, on) }, on) }
                    } else {
                        revert(btn, !on)
                        AlertDialog.Builder(this@ManageCamerasActivity).setTitle("Couldn't change")
                            .setMessage(LocalApi.lastError.ifEmpty { "The recorder didn't accept the change." })
                            .setPositiveButton("OK", null).show()
                        status.text = ""
                    }
                }
            }
        }

    /** Asks for a camera's own password (used only to talk to that camera; stored on this phone). */
    private fun askCameraPassword(ip: String, then: () -> Unit) {
        val input = field("Camera password", "", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        AlertDialog.Builder(this).setTitle("Camera password needed")
            .setMessage("This camera ($ip) has its own password, different from the recorder's. Enter the camera's " +
                "admin password. It's checked with the camera before anything changes.")
            .setView(input)
            .setPositiveButton("Continue") { _, _ ->
                val p = input.text.toString()
                if (p.isNotEmpty()) { Prefs.setCameraPassword(ip, p); then() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun recText(on: Boolean) = if (on) "● Recorder is recording this camera" else "Recording is OFF on the recorder"

    private fun recListener(cam: Camera, status: TextView): CompoundButton.OnCheckedChangeListener =
        object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(btn: CompoundButton, on: Boolean) {
                if (!on) {
                    AlertDialog.Builder(this@ManageCamerasActivity)
                        .setTitle("Stop recording ${cam.name}?")
                        .setMessage("The recorder will stop saving video from this camera until you turn it back on. " +
                            "Live view still works.")
                        .setPositiveButton("Stop recording") { _, _ -> apply(btn, cam, false, status) }
                        .setNegativeButton("Cancel") { _, _ -> revert(btn, true) }
                        .setOnCancelListener { revert(btn, true) }
                        .show()
                } else apply(btn, cam, true, status)
            }

            private fun revert(btn: CompoundButton, value: Boolean) {
                btn.setOnCheckedChangeListener(null)
                btn.isChecked = value
                btn.setOnCheckedChangeListener(this)
            }

            private fun apply(btn: CompoundButton, cam: Camera, on: Boolean, status: TextView) {
                btn.isEnabled = false
                status.text = "Saving…"
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { LocalApi.setRecordingEnabled(cam.localChannel, on) }
                    btn.isEnabled = true
                    if (ok) {
                        status.text = recText(on)
                        toast(if (on) "Recording turned on" else "Recording stopped")
                    } else {
                        revert(btn, !on)
                        status.text = LocalApi.lastError.ifEmpty { "Couldn't change recording" }
                    }
                }
            }
        }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
