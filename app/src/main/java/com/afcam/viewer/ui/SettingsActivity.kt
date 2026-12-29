package com.afcam.viewer.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.afcam.viewer.Connection
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.Route
import com.afcam.viewer.Updater
import com.afcam.viewer.rec.RecorderActivity
import kotlinx.coroutines.launch

/** The owner's Settings: the recorder, people, saved media and the app's own preferences, kept apart from each other. */
class SettingsActivity : SecureActivity() {
    private lateinit var recorder: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val box = page("Settings", root = true)
        fun open(icon: Int, name: String, sub: String?, to: Class<out Activity>, extra: Intent.() -> Unit = {}) =
            listRow(icon, name, sub) { startActivity(Intent(this, to).apply(extra)) }

        recorder = card(0)
        box.addView(recorder)

        box.addView(heading("Recorder"))
        box.addView(group(
            open(R.drawable.ic_settings, "Recorder Settings", "System, network, video, events and storage", RecorderActivity::class.java),
            open(R.drawable.ic_live, "Cameras", "Show, hide, record or block", ManageCamerasActivity::class.java),
            open(R.drawable.ic_delete, "Delete Recordings", null, StorageActivity::class.java),
        ))
        box.addView(heading("Connection Setup"))
        box.addView(group(
            open(R.drawable.ic_recorder, "Recorder Connection", "Address and login on the home network", SetupActivity::class.java) { putExtra("step", SetupActivity.RECORDER) },
            open(R.drawable.ic_cloud, "Cloud Connection", "EZVIZ access away from home", SetupActivity::class.java) { putExtra("step", SetupActivity.CLOUD) },
            open(R.drawable.ic_faster, "Network Performance", "Video quality, data and connection speed", NetworkActivity::class.java),
            open(R.drawable.ic_key, "Verification Code", "For encrypted cloud video", SetupActivity::class.java) { putExtra("step", SetupActivity.CODE) },
        ))
        box.addView(heading("Linked PCs"))
        box.addView(group(open(R.drawable.ic_pc, "AF Cam PC", "Use this phone's access on a PC, without a new login", LinkActivity::class.java)))
        box.addView(heading("People"))
        box.addView(group(
            open(R.drawable.ic_people, "Workers", "Workers and Worker Types", WorkersActivity::class.java),
            open(R.drawable.ic_person, "Online Users", null, OnlineUsersActivity::class.java),
        ))
        box.addView(heading("Activity"))
        box.addView(group(
            open(R.drawable.ic_alarm, "Events", "Motion and alarms", AlarmsActivity::class.java),
            open(R.drawable.ic_image, "Gallery", "Snapshots and videos saved on this phone", GalleryActivity::class.java),
        ))
        box.addView(heading("AF Cam"))
        box.addView(group(
            open(R.drawable.ic_shield, "App Preferences", "Security, notifications, appearance", PreferencesActivity::class.java),
            open(R.drawable.ic_update, "App Updates", "Version ${Updater.installed}", PreferencesActivity::class.java) { putExtra("updates", true) },
            listRow(R.drawable.ic_scan, "Set Up As Worker Phone", "Replaces this phone's owner access") {
                confirm("Set Up As Worker Phone?", "The recorder login and the EZVIZ access saved on this phone are replaced by the worker's access.", "Set Up", danger = true) {
                    startActivity(Intent(this, RoleActivity::class.java).putExtra("worker", true))
                }
            },
        ))
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Connection.route.collect { showRecorder() } }
                launch { Connection.status.collect { showRecorder() } }
                launch { Connection.busy.collect { showRecorder() } }
            }
        }
    }

    private fun showRecorder() {
        val r = Connection.route.value
        recorder.removeAllViews()
        val busy = Connection.busy.value && r == Route.NONE
        val state = chip(if (busy) "Connecting" else r.label, if (busy) Tone.INFO else if (r == Route.NONE) Tone.DANGER else Tone.SUCCESS,
            when { r == Route.LOCAL -> R.drawable.ic_wifi; r == Route.CLOUD -> R.drawable.ic_cloud; else -> R.drawable.ic_offline })
        recorder.addView(listRow(R.drawable.ic_recorder, "Recorder", Prefs.localIp.ifEmpty { "Not Set Up" }, trailing = state) {
            startActivity(Intent(this, SetupActivity::class.java).putExtra("step", SetupActivity.RECORDER))
        })
        if (r == Route.NONE && !busy) recorder.addView(note(Connection.status.value).apply { setPadding(dp(56), 0, dp(16), dp(12)) })
    }
}
