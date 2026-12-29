package com.afcam.viewer.ui

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.afcam.viewer.AlarmEvent
import com.afcam.viewer.Camera
import com.afcam.viewer.CloudApi
import com.afcam.viewer.Connection
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

/** Motion / alarm events from the EZVIZ cloud, plus arm / disarm. */
class AlarmsActivity : SecureActivity() {
    private lateinit var box: LinearLayout
    private lateinit var status: TextView
    private var page = 0
    private val events = mutableListOf<AlarmEvent>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        box = page("Events")
        if (!Prefs.cloudConfigured) {
            box.addView(emptyState(R.drawable.ic_alarm, "Cloud Connection Not Set Up", "Events come from your EZVIZ account.", "Set Up") {
                startActivity(android.content.Intent(this, SetupActivity::class.java).putExtra("step", SetupActivity.CLOUD))
            })
            return
        }
        filterBtn = button("All Events", icon = R.drawable.ic_filter) {
            sheet("Event Type", listOf("All Events", "Motion", "Alarm").map { f -> Choice(f, on = filter == f) { filter = f; filterBtn.text = f; show() } })
        }
        box.addView(filterBtn, LinearLayout.LayoutParams(-1, -2))
        status = note("Last 7 Days")
        box.addView(status)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(skeleton()) }
        box.addView(list)
        more = button("Show More") { load() }.apply { visibility = android.view.View.GONE }
        box.addView(more, LinearLayout.LayoutParams(-1, -2))
        box.addView(heading("Motion Alerts"))
        val armBox = card(0)
        box.addView(armBox)
        armBox.addView(note("Checking the devices in your EZVIZ account.").apply { setPadding(dp(16), dp(12), dp(16), dp(12)) })

        lifecycleScope.launch {
            val devices = withContext(Dispatchers.IO) {
                runCatching { CloudApi.cameras(); CloudApi.lastDevices }.getOrDefault(emptyList())
                    .map { (serial, name) -> Triple(serial, name, CloudApi.isArmed(serial)) }
            }
            armBox.removeAllViews()
            for ((serial, name, armed) in devices) {
                val sw = MaterialSwitch(this@AlarmsActivity).apply {
                    text = name; setPadding(dp(16), 0, dp(16), 0)
                    isChecked = armed == true
                    isEnabled = armed != null
                    setOnCheckedChangeListener { v, on ->
                        if (v.tag == null)
                        lifecycleScope.launch {
                            val ok = withContext(Dispatchers.IO) { runCatching { CloudApi.setArmed(serial, on) }.getOrDefault(false) }
                            if (!ok) { v.tag = 1; v.isChecked = !on; v.tag = null; toast("Motion Alerts Not Changed") }
                            else toast(if (on) "Motion Alerts On" else "Motion Alerts Off")
                        }
                    }
                }
                armBox.addRow(sw)
            }
            if (devices.isEmpty()) armBox.addView(note("No Devices Found. ${CloudApi.lastError}").apply { setPadding(dp(16), dp(12), dp(16), dp(12)) })
        }
        load()
    }

    private var filter = "All Events"
    private lateinit var filterBtn: MaterialButton
    private lateinit var more: MaterialButton
    private lateinit var list: LinearLayout

    private fun matches(e: AlarmEvent) = when (filter) {
        "Motion" -> e.name.contains("motion", true)
        "Alarm" -> !e.name.contains("motion", true)
        else -> true
    }

    private fun show() {
        val shown = events.filter { matches(it) }
        status.text = "Last 7 Days · ${shown.size} Shown"
        list.removeAllViews()
        if (shown.isEmpty()) list.addView(emptyState(R.drawable.ic_alarm, "No Events Found")) else shown.forEach { list.addView(row(it)) }
    }

    private fun load() {
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { CloudApi.alarms(page, 20) } }
            r.onSuccess { new ->
                page++
                events += new
                show()
                more.visibility = if (new.size < 20) android.view.View.GONE else android.view.View.VISIBLE
                if (new.isNotEmpty()) withContext(Dispatchers.IO) { CloudApi.markRead(new.filter { !it.read }.map { it.id }) }
            }.onFailure {
                if (events.isEmpty()) list.removeAllViews()
                status.text = "Events Unavailable. ${CloudApi.errText(it)}"
                more.text = "Retry"; more.visibility = android.view.View.VISIBLE
            }
        }
    }

    private fun row(ev: AlarmEvent): LinearLayout {
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(getColor(R.color.video_viewport)); contentDescription = "Event Picture" }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(8), dp(8))
            addView(text(camFor(ev)?.name ?: "Camera ${ev.cameraNo}", R.style.Type_Label))
            addView(text(ev.name + if (ev.read) "" else " · New", R.style.Type_BodySm, if (ev.read) R.color.ink_muted else R.color.primary_text))
            addView(text(ev.time, R.style.Type_Caption, R.color.ink_muted))
        }
        val r = card(0).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(img, LinearLayout.LayoutParams(dp(128), dp(80)))
            addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.ic_more, "Event Actions") { open(ev) })
            ripple(); setOnClickListener { play(ev) }
        }
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { CloudApi.alarmPicture(ev) }.getOrNull() }
            if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { img.setImageBitmap(it) }
        }
        return r
    }

    private fun camFor(ev: AlarmEvent): Camera? =
        Connection.cameras.value.firstOrNull { it.cloudSerial == ev.deviceSerial && it.cloudCameraNo == ev.cameraNo }
            ?: Connection.cameras.value.firstOrNull { it.index == ev.cameraNo }

    private fun camera(ev: AlarmEvent) = camFor(ev) ?: Camera(index = ev.cameraNo, name = "Camera ${ev.cameraNo}", cloudSerial = ev.deviceSerial, cloudCameraNo = ev.cameraNo)

    /** A few seconds before the event, so its start is seen. */
    private fun play(ev: AlarmEvent) {
        val time = runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(ev.time)!!.time }.getOrNull()
        startActivity(if (time == null) LiveActivity.intent(this, camera(ev)) else PlaybackActivity.intent(this, camera(ev), time - 10_000))
    }

    private fun open(ev: AlarmEvent) = sheet(camera(ev).name, listOf(
        Choice("Open Playback", R.drawable.ic_playback) { play(ev) },
        Choice("Open Live View", R.drawable.ic_live) { startActivity(LiveActivity.intent(this, camera(ev))) },
    ), "${ev.name} · ${ev.time}")
}
