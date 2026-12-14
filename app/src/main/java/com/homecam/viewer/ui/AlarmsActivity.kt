package com.homecam.viewer.ui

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
import com.homecam.viewer.AlarmEvent
import com.homecam.viewer.Camera
import com.homecam.viewer.CloudApi
import com.homecam.viewer.Connection
import com.homecam.viewer.Prefs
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
        title = "Alarms & events"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val scroll = ScrollView(this)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(20)) }
        scroll.addView(box)
        setContentView(scroll)

        if (!Prefs.cloudConfigured) {
            box.addView(note("Alarms come from the EZVIZ cloud. Add your EZVIZ AppKey in Settings to see them."))
            return
        }
        box.addView(heading("Arm / disarm"))
        val armBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(armBox)
        box.addView(heading("Last 7 days"))
        status = note("Loading…")
        box.addView(status)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(list)
        box.addView(ctrlButton("Load more") { load(list) })

        lifecycleScope.launch {
            val devices = withContext(Dispatchers.IO) {
                runCatching { CloudApi.cameras(); CloudApi.lastDevices }.getOrDefault(emptyList())
                    .map { (serial, name) -> Triple(serial, name, CloudApi.isArmed(serial)) }
            }
            for ((serial, name, armed) in devices) {
                val sw = MaterialSwitch(this@AlarmsActivity).apply {
                    text = "$name – motion alerts"
                    isChecked = armed == true
                    isEnabled = armed != null
                    setOnCheckedChangeListener { v, on ->
                        lifecycleScope.launch {
                            val ok = withContext(Dispatchers.IO) { runCatching { CloudApi.setArmed(serial, on) }.getOrDefault(false) }
                            if (!ok) { v.isChecked = !on; toast("Couldn't change arm state") }
                            else toast(if (on) "Armed" else "Disarmed")
                        }
                    }
                }
                armBox.addView(sw)
            }
            if (devices.isEmpty()) armBox.addView(note("No EZVIZ devices found. ${CloudApi.lastError}"))
        }
        load(list)
    }

    private fun load(list: LinearLayout) {
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { CloudApi.alarms(page, 20) } }
            r.onSuccess { new ->
                page++
                events += new
                status.text = if (events.isEmpty()) "No events in the last 7 days." else "${events.size} events"
                new.forEach { list.addView(row(it)) }
                if (new.isNotEmpty()) withContext(Dispatchers.IO) { CloudApi.markRead(new.filter { !it.read }.map { it.id }) }
            }.onFailure { status.text = "Couldn't load events: ${CloudApi.errText(it)}" }
        }
    }

    private fun row(ev: AlarmEvent): LinearLayout {
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF000000.toInt()) }
        val txt = TextView(this).apply {
            val cam = camFor(ev)
            text = "${ev.name}\n${cam?.name ?: "Camera ${ev.cameraNo}"}\n${ev.time}"
            setTextColor(if (ev.read) getColor(com.homecam.viewer.R.color.text_dim) else 0xFFFFFFFF.toInt())
            setPadding(dp(10), 0, 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
            addView(img, LinearLayout.LayoutParams(dp(128), dp(72)))
            addView(txt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener { open(ev) }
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

    private fun open(ev: AlarmEvent) {
        val cam = camFor(ev) ?: Camera(
            index = ev.cameraNo, name = "Camera ${ev.cameraNo}", cloudSerial = ev.deviceSerial, cloudCameraNo = ev.cameraNo
        )
        val time = runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(ev.time)!!.time
        }.getOrNull()
        val choices = mutableListOf("Live view")
        if (time != null) choices.add(0, "Play recording from this moment")
        AlertDialog.Builder(this).setTitle(ev.name)
            .setItems(choices.toTypedArray()) { _, i ->
                if (choices[i] == "Live view") startActivity(LiveActivity.intent(this, cam))
                else startActivity(PlaybackActivity.intent(this, cam, time!! - 10_000))
            }.show()
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
