package com.afcam.viewer.ui

import android.os.Bundle
import android.view.Gravity
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.afcam.viewer.Camera
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Show / hide cameras in the app, and turn recording on the recorder on / off per camera. */
class ManageCamerasActivity : SecureActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val box = page("Cameras")
        val cams = Connection.cameras.value
        val local = Connection.route.value == Route.LOCAL
        if (cams.isEmpty()) { box.addView(emptyState(R.drawable.ic_live, "No Cameras Found", Connection.status.value)); return }
        if (!local) box.addView(alertBox("Home Network Required for recorder recording and blocking. Showing and hiding works everywhere."))
        box.addView(row(
            button("Show All") { cams.forEach { Prefs.setHidden(it.index, false) }; recreate() },
            button("Hide All") { cams.forEach { Prefs.setHidden(it.index, true) }; recreate() },
        ))
        box.addView(note("Show In AF Cam changes only this phone. Recorder Recording and Block Camera change the recorder for everyone."))
        for (cam in cams) box.addView(cameraRow(cam, local))
    }

    private fun cameraRow(cam: Camera, local: Boolean): LinearLayout {
        fun switch(name: String, on: Boolean) = MaterialSwitch(this).apply { text = name; isChecked = on; contentDescription = "$name, ${cam.name}" }
        val show = switch("Show In AF Cam", !Prefs.isHidden(cam.index))
        show.setOnCheckedChangeListener { _, on -> Prefs.setHidden(cam.index, !on); toast(if (on) "Camera Shown" else "Camera Hidden") }
        val rec = switch("Recorder Recording", false).apply { isEnabled = false }
        val status = note(if (local && cam.hasLocal) "Checking" else "Home Network Required").apply { setPadding(0, dp(4), 0, 0) }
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
        val block = switch("Block Camera", cam.blocked).apply { isEnabled = local && cam.hasLocal }
        block.setOnCheckedChangeListener(blockListener(cam, status))
        return card().apply {
            val state = when { cam.blocked -> chip("Blocked", Tone.DANGER, R.drawable.ic_lock); !cam.cloudOnline -> chip("Camera Offline", Tone.DANGER, R.drawable.ic_offline); else -> null }
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(cam.name, R.style.Type_Subtitle)); addView(text("Channel ${cam.index}", R.style.Type_Caption, R.color.ink_muted))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                state?.let { addView(it) }
            })
            for (s in listOf(show, rec, block)) addView(s, LinearLayout.LayoutParams(-1, -2))
            addView(status)
        }
    }

    private fun blockListener(cam: Camera, status: TextView): CompoundButton.OnCheckedChangeListener =
        object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(btn: CompoundButton, on: Boolean) {
                if (on) confirm("Block Camera?", "The recorder disconnects ${cam.name}. Other phones and apps show it as offline, and it is not recorded while blocked. " +
                    "AF Cam still shows it on the home network by connecting to the camera directly.", "Block", danger = true, onCancel = { revert(btn, false) }) { apply(btn, true) }
                else confirm("Unblock Camera?", "The recorder connects ${cam.name} again. Others can view it and recording resumes.", "Unblock", onCancel = { revert(btn, true) }) { apply(btn, false) }
            }

            private fun revert(btn: CompoundButton, value: Boolean) {
                btn.setOnCheckedChangeListener(null); btn.isChecked = value; btn.setOnCheckedChangeListener(this)
            }

            private fun apply(btn: CompoundButton, on: Boolean) {
                btn.isEnabled = false
                status.text = if (on) "Blocking" else "Unblocking"
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { LocalApi.setBlocked(cam, on) }
                    btn.isEnabled = true
                    if (ok) {
                        status.text = if (on) "Blocked For Other Devices" else "Unblocked"
                        toast(if (on) "Camera Blocked" else "Camera Unblocked")
                        Connection.refresh()
                    } else if (LocalApi.needsCameraPassword != null) {
                        revert(btn, !on)
                        status.text = ""
                        askCameraPassword(LocalApi.needsCameraPassword!!) { apply(btn.also { revert(it, on) }, on) }
                    } else {
                        revert(btn, !on)
                        inform(if (on) "Camera Not Blocked" else "Camera Not Unblocked", LocalApi.lastError.ifEmpty { "The recorder did not accept the change." })
                        status.text = ""
                    }
                }
            }
        }

    /** Asks for a camera's own password (used only to talk to that camera; stored on this phone). */
    private fun askCameraPassword(ip: String, then: () -> Unit) {
        val input = field("Camera Password", "", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        HomeDialog(this).setTitle("Camera Password Required")
            .setView(dialogBody(text("The camera at $ip has its own password. It is checked with the camera before anything changes, and saved encrypted on this phone.", R.style.Type_BodyMd, R.color.ink_secondary), input))
            .setPositiveButton("Save") { _, _ ->
                val p = input.text.toString()
                if (p.isNotEmpty()) { Prefs.setCameraPassword(ip, p); then() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun recText(on: Boolean) = if (on) "Recorder Recording On" else "Recorder Recording Off"

    private fun recListener(cam: Camera, status: TextView): CompoundButton.OnCheckedChangeListener =
        object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(btn: CompoundButton, on: Boolean) {
                if (!on) {
                    confirm("Stop Recorder Recording?", "The recorder stops saving video of ${cam.name} until you turn it on again. Live View still works.", "Stop", danger = true,
                        onCancel = { revert(btn, true) }) { apply(btn, cam, false, status) }
                } else apply(btn, cam, true, status)
            }

            private fun revert(btn: CompoundButton, value: Boolean) {
                btn.setOnCheckedChangeListener(null)
                btn.isChecked = value
                btn.setOnCheckedChangeListener(this)
            }

            private fun apply(btn: CompoundButton, cam: Camera, on: Boolean, status: TextView) {
                btn.isEnabled = false
                status.text = "Saving"
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { LocalApi.setRecordingEnabled(cam.localChannel, on) }
                    btn.isEnabled = true
                    if (ok) {
                        status.text = recText(on)
                        toast("Changes Saved")
                    } else {
                        revert(btn, !on)
                        status.text = LocalApi.lastError.ifEmpty { "Recording Not Changed. Try Again." }
                    }
                }
            }
        }

}
