package com.afcam.viewer.ui

import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.afcam.viewer.Camera
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Deleting recordings on the recorder: per camera (how long to keep) or the whole disk. */
class StorageActivity : SecureActivity() {
    private val choices = listOf(
        0 to "Keep Until Storage Is Full",
        1 to "Keep 1 Day", 2 to "Keep 2 Days", 3 to "Keep 3 Days",
        7 to "Keep 7 Days", 14 to "Keep 14 Days", 30 to "Keep 30 Days",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val box = page("Delete Recordings")
        if (Connection.route.value != Route.LOCAL) {
            box.addView(alertBox("Home Network Required. Recordings can be deleted only with a direct connection to the recorder."))
            return
        }
        // ---- Per camera ----
        box.addView(heading("By Camera"))
        box.addView(alertBox("Delete All hides a camera's recordings in AF Cam immediately and stops recording it. The recorder erases the stored video later, " +
            "usually within about 24 hours; until then it may still be visible in other apps. Select Resume to record again.", Tone.INFO))
        val cams = Connection.cameras.value.filter { it.hasLocal }
        if (cams.isEmpty()) box.addView(emptyState(R.drawable.ic_live, "No Cameras Found"))
        for (cam in cams) box.addView(cameraRow(cam))

        // ---- Whole disk ----
        box.addView(heading("Recorder Storage"))
        box.addView(card().apply {
            addView(text("Format", R.style.Type_Subtitle))
            addView(note("Erases all recordings of all cameras on ${disks()} of the recorder at ${Prefs.localIp}. This cannot be undone. Recording starts again afterwards."))
            addView(button("Format", Look.DANGER, R.drawable.ic_storage) { confirmFormat() }, LinearLayout.LayoutParams(-1, -2))
        })
    }

    private fun disks() = when (val n = LocalApi.diskCount()) { 1 -> "the hard drive"; in 2..99 -> "the $n hard drives"; else -> "all hard drives" }

    private fun label(days: Int?) = when (days) {
        null -> "Unknown"
        0 -> "Recordings Kept Until Storage Is Full"
        1 -> "Recordings Kept 1 Day"
        else -> "Recordings Kept $days Days"
    }

    private fun cameraRow(cam: Camera): LinearLayout {
        val status = note("Checking")
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = android.view.View.GONE }
        bars[cam.localChannel] = bar
        val btn = button("Keep Days") { }
        val del = button("Delete All", Look.DANGER_QUIET) { }
        btn.isEnabled = false
        del.isEnabled = false
        lifecycleScope.launch {
            val days = withContext(Dispatchers.IO) { LocalApi.retentionDays(cam.localChannel) }
            btn.isEnabled = days != null
            del.isEnabled = days != null
            btn.setOnClickListener { pick(cam, status) }
            del.setOnClickListener {
                if (Prefs.clearing(cam.localChannel) != null) resume(cam, status, btn, del) else confirmClear(cam, status, btn, del)
            }
            showState(cam, days, status, btn, del)
        }
        return card().apply {
            addView(text(cam.name, R.style.Type_Subtitle)); addView(status); addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(row(btn, del))
        }
    }

    private val bars = mutableMapOf<Int, ProgressBar>()
    private val watchers = mutableMapOf<Int, Job>()

    private fun showState(cam: Camera, days: Int?, status: TextView, btn: Button, del: Button) {
        val ch = cam.localChannel
        val c = Prefs.clearing(ch)
        val bar = bars[ch]
        if (c == null) {
            watchers.remove(ch)?.cancel()
            bar?.visibility = android.view.View.GONE
            status.text = label(days)
            del.text = "Delete All"
            btn.isEnabled = days != null
            return
        }
        btn.isEnabled = false
        bar?.visibility = android.view.View.VISIBLE
        del.text = "Stop"
        status.text = "Checking what the recorder has erased"
        if (watchers[ch]?.isActive == true) return
        // Re-check how much video is left every 30 s while this screen is open.
        watchers[ch] = lifecycleScope.launch {
            val fmt = java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault())
            // Cameras already deleting with the 1-day setting: switch to 1 hour if the recorder allows it.
            val hours = withContext(Dispatchers.IO) {
                val now = LocalApi.expiryHours(ch)
                if (now != null && now > 1 && LocalApi.setExpiryHours(ch, 1)) 1 else (now ?: 24).coerceAtLeast(1)
            }
            val win = hours * 3600_000L
            val doneBy = c.second + win + 3600_000L
            while (isActive) {
                val info = withContext(Dispatchers.IO) { LocalApi.recordedInfo(ch) }
                if (Prefs.clearing(ch) == null) return@launch
                if (info != null) {
                    val (left, firstEnd, lastEnd) = info
                    // Video recorded when deleting started. If it wasn't measured then (older app version),
                    // the most that can be left is one day of video, so count from that.
                    var total = Prefs.clearingTotal(ch)
                    if (total <= 0L) total = win
                    val byData = if (left >= total) 0 else ((total - left) * 100 / total).toInt()
                    val pct = if (left == 0L) 100 else byData.coerceIn(0, 99)
                    val hidden = Prefs.deletedBefore(ch)
                    bar?.progress = pct
                    if (left == 0L) {
                        status.text = "Recordings Erased. This camera is not recording. Select Resume to record again."
                        del.text = "Resume"
                        return@launch
                    }
                    val h = left / 3600_000; val m = (left / 60_000) % 60
                    // Each file goes when its last minute is 1 day old (+ up to ~1 h until the recorder's next check).
                    val goneBy = if (lastEnd > 0) minOf(lastEnd, c.second) + win + 3600_000L else doneBy
                    val nextAt = if (firstEnd > 0) firstEnd + win + 3600_000L else 0L
                    val stuck = firstEnd > 0 && System.currentTimeMillis() - firstEnd > win + 3 * 3600_000L &&
                        System.currentTimeMillis() - c.second > 2L * 3600_000
                    status.text = (if (hidden > 0) "Hidden in AF Cam: everything before ${fmt.format(java.util.Date(hidden))}.\n" else "") +
                        "Still stored on the recorder: ${if (h > 0) "${h} h " else ""}${m} min ($pct% erased).\n" +
                        (if (nextAt > System.currentTimeMillis()) "Next part is erased about ${fmt.format(java.util.Date(nextAt))}. " else "") +
                        "Expected to finish about ${fmt.format(java.util.Date(goneBy))}. This camera is not recording." +
                        if (stuck) "\nThe recorder has not removed old video yet. In Recorder Settings, Storage, Advanced, " +
                            "this camera's expired time should be 1 day or less." else ""
                } else status.text = "Progress Unavailable. ${LocalApi.lastError}"
                delay(30_000)
            }
        }
    }

    private fun confirmClear(cam: Camera, status: TextView, btn: Button, del: Button) {
        confirm("Delete All Recordings?", "${cam.name}: AF Cam stops showing its recordings immediately and the recorder stops recording it. " +
            "The recorder may take about 24 hours to erase the stored video. This cannot be undone. Other cameras are not affected.", "Delete", danger = true) {
                status.text = "Saving"
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) {
                        val prev = LocalApi.retentionDays(cam.localChannel) ?: return@withContext "Camera settings could not be read"
                        Prefs.setClearingTotal(cam.localChannel, LocalApi.recordedMs(cam.localChannel) ?: 0L)
                        if (!LocalApi.setRecordingEnabled(cam.localChannel, false)) return@withContext LocalApi.lastError.ifEmpty { "Recording could not be stopped" }
                        // Fastest first: keep only 1 hour (if this recorder accepts hours), else 1 day.
                        if (!LocalApi.setExpiryHours(cam.localChannel, 1) && !LocalApi.setRetentionDays(cam.localChannel, 1)) {
                            LocalApi.setRecordingEnabled(cam.localChannel, true)
                            return@withContext LocalApi.lastError.ifEmpty { "The setting could not be changed" }
                        }
                        val now = System.currentTimeMillis()
                        Prefs.setClearing(cam.localChannel, (if (prev == 1) 0 else prev) to now)
                        Prefs.setDeletedBefore(cam.localChannel, now)
                        null
                    }
                    if (err != null) {
                        status.text = err
                        inform("Recordings Not Deleted", err)
                    } else {
                        toast("Recordings Hidden")
                    }
                    showState(cam, withContext(Dispatchers.IO) { LocalApi.retentionDays(cam.localChannel) }, status, btn, del)
                }
        }
    }

    private fun resume(cam: Camera, status: TextView, btn: Button, del: Button) {
        val c = Prefs.clearing(cam.localChannel) ?: return
        val stoppedEarly = del.text == "Stop"
        val go = {
            status.text = "Saving"
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    LocalApi.setRecordingEnabled(cam.localChannel, true) && LocalApi.setRetentionDays(cam.localChannel, c.first)
                }
                // Stopped before the recorder finished: what is left is kept, so show it again.
                if (ok && stoppedEarly) Prefs.setDeletedBefore(cam.localChannel, 0L)
                if (ok) { Prefs.setClearing(cam.localChannel, null); Prefs.setClearingTotal(cam.localChannel, 0L); toast("Recording Resumed") }
                else inform("Recording Not Resumed", LocalApi.lastError)
                showState(cam, withContext(Dispatchers.IO) { LocalApi.retentionDays(cam.localChannel) }, status, btn, del)
            }
        }
        if (stoppedEarly) confirm("Stop Deleting?", "${cam.name}: the recordings not yet erased are kept and shown again, and the camera starts recording again.", "Stop", cancel = "Keep Deleting") { go() }
        else go()
    }

    private fun pick(cam: Camera, status: TextView) = sheet("Keep Recordings", choices.map { (days, name) ->
        Choice(name) {
            val go: () -> Unit = {
                status.text = "Saving"
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { LocalApi.setRetentionDays(cam.localChannel, days) }
                    if (ok) { status.text = label(days); toast("Changes Saved") }
                    else status.text = "Not Changed. ${LocalApi.lastError}"
                }
            }
            if (days == 0) go() else confirm("Delete Older Recordings?", "${cam.name}: the recorder permanently deletes recordings older than ${if (days == 1) "1 day" else "$days days"}, now and from now on. This cannot be undone.",
                "Delete", danger = true) { go() }
        }
    }, cam.name)

    private fun confirmFormat() = confirmTyped("Format Recorder Disk?",
        "This will erase all recordings of all cameras on ${disks()} of the recorder at ${Prefs.localIp}. This action cannot be undone.", "FORMAT", "Format") { format() }

    private fun format() {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val text = note("Keep AF Cam open and the recorder powered on.")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), dp(8))
            addView(text); addView(bar)
        }
        val dlg = HomeDialog(this).setTitle("Formatting").setView(box).setCancelable(false).show()
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                com.afcam.viewer.Records.clear()
                LocalApi.formatAllDisks { p -> runOnUiThread { bar.progress = p; text.text = "The recorder reports $p%. Keep AF Cam open and the recorder powered on." } }
            }
            dlg.dismiss()
            inform(if (err == null) "Format Complete" else "Format Failed", err ?: "All recordings were erased. The recorder starts recording again.")
        }
    }
}
