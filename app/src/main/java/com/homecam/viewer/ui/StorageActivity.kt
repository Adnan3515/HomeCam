package com.homecam.viewer.ui

import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.homecam.viewer.Camera
import com.homecam.viewer.Connection
import com.homecam.viewer.LocalApi
import com.homecam.viewer.Prefs
import com.homecam.viewer.R
import com.homecam.viewer.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Deleting recordings on the recorder: per camera (how long to keep) or the whole disk. */
class StorageActivity : SecureActivity() {
    private val choices = listOf(
        0 to "Keep until disk is full (default)",
        1 to "Keep 1 day", 2 to "Keep 2 days", 3 to "Keep 3 days",
        7 to "Keep 7 days", 14 to "Keep 14 days", 30 to "Keep 30 days",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Delete recordings"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(40)) }
        scroll.addView(box)
        setContentView(scroll)

        if (Connection.route.value != Route.LOCAL) {
            box.addView(note("Connect to your home Wi-Fi to manage the recorder's disk. This can't be done through the EZVIZ cloud."))
            return
        }

        // ---- Per camera ----
        box.addView(heading("Delete by camera"))
        box.addView(note(
            "Hikvision recorders can't erase one camera's video instantly.\n" +
                "• Keep days: the recorder deletes that camera's recordings older than the days you choose (usually within an hour).\n" +
                "• Delete all: stops recording that camera and tells the recorder to erase all of its video. Everything is gone " +
                "within about a day. Then tap Resume to start recording again."
        ))
        val cams = Connection.cameras.value.filter { it.hasLocal }
        if (cams.isEmpty()) box.addView(note("No cameras connected."))
        for (cam in cams) box.addView(cameraRow(cam))

        // ---- Whole disk ----
        box.addView(heading("Delete everything"))
        box.addView(note(
            "Formats the recorder's hard disk (${LocalApi.diskCount().takeIf { it > 0 }?.let { "$it disk(s)" } ?: "all disks"}). " +
                "ALL recordings of ALL cameras are erased permanently and can't be recovered. Recording starts again afterwards."
        ))
        box.addView(Button(this).apply {
            text = "Delete ALL recordings (format disk)"
            setBackgroundColor(getColor(R.color.rec))
            setTextColor(getColor(android.R.color.white))
            setOnClickListener { confirmFormat() }
        })
    }

    private fun label(days: Int?) = when (days) {
        null -> "Unknown"
        0 -> "Keeps recordings until the disk is full"
        1 -> "Keeps 1 day"
        else -> "Keeps $days days"
    }

    private fun cameraRow(cam: Camera): LinearLayout {
        val status = note("Checking…")
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = android.view.View.GONE }
        bars[cam.localChannel] = bar
        val btn = ctrlButton("Keep days") { }
        val del = ctrlButton("Delete all") { }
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
        val name = TextView(this).apply {
            text = cam.name
            textSize = 16f
            setTextColor(getColor(android.R.color.white))
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(name); addView(status); addView(bar) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(6))
            addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val btns = LinearLayout(this@StorageActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(btn, LinearLayout.LayoutParams(dp(120), dp(48)))
                addView(del, LinearLayout.LayoutParams(dp(120), dp(48)))
            }
            addView(btns)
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
            del.text = "Delete all"
            btn.isEnabled = days != null
            return
        }
        btn.isEnabled = false
        bar?.visibility = android.view.View.VISIBLE
        del.text = "Stop"
        status.text = "Deleting… checking progress"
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
                    // Time since deleting started, out of the 24 h the recorder needs.
                    val byTime = ((System.currentTimeMillis() - c.second) * 100 / win).toInt()
                    val pct = if (left == 0L) 100 else maxOf(byData, byTime).coerceIn(0, 99)
                    val hidden = Prefs.deletedBefore(ch)
                    bar?.progress = pct
                    if (left == 0L) {
                        status.text = "100% deleted – no recordings left. Not recording. Tap Resume to record again."
                        del.text = "Resume"
                        return@launch
                    }
                    val h = left / 3600_000; val m = (left / 60_000) % 60
                    // Each file goes when its last minute is 1 day old (+ up to ~1 h until the recorder's next check).
                    val goneBy = if (lastEnd > 0) minOf(lastEnd, c.second) + win + 3600_000L else doneBy
                    val nextAt = if (firstEnd > 0) firstEnd + win + 3600_000L else 0L
                    val stuck = firstEnd > 0 && System.currentTimeMillis() - firstEnd > win + 3 * 3600_000L &&
                        System.currentTimeMillis() - c.second > 2L * 3600_000
                    status.text = (if (hidden > 0) "✔ Deleted in HomeCam – nothing before ${fmt.format(java.util.Date(hidden))} " +
                        "can be played here any more.\nThe recorder's disk: " else "") +
                        "$pct% erased · ${if (h > 0) "${h}h " else ""}${m}m still on the disk · " +
                        (if (hours == 1) "recorder keeps 1 hour · " else "recorder keeps $hours h (it doesn't accept hours) · ") +
                        (if (nextAt > System.currentTimeMillis()) "next part goes about ${fmt.format(java.util.Date(nextAt))} · " else "") +
                        "all gone by about ${fmt.format(java.util.Date(goneBy))}. Not recording." +
                        if (stuck) "\n⚠ The recorder hasn't removed old video yet. Check Recorder settings → Storage → Advanced: " +
                            "the camera's Expired time should be 1 day or less." else ""
                } else status.text = "Deleting… (couldn't read progress: ${LocalApi.lastError})"
                delay(30_000)
            }
        }
    }

    private fun confirmClear(cam: Camera, status: TextView, btn: Button, del: Button) {
        AlertDialog.Builder(this).setTitle("Delete all recordings of ${cam.name}?")
            .setMessage("This will:\n• stop recording ${cam.name} now\n• make the recorder erase ALL of its recordings " +
                "(finished within about a day)\n\nOther cameras aren't affected. Live view still works. Erased video can't be " +
                "recovered. When you're done, tap Resume to start recording again.")
            .setPositiveButton("Delete all") { _, _ ->
                status.text = "Saving…"
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) {
                        val prev = LocalApi.retentionDays(cam.localChannel) ?: return@withContext "Couldn't read the camera's settings"
                        Prefs.setClearingTotal(cam.localChannel, LocalApi.recordedMs(cam.localChannel) ?: 0L)
                        if (!LocalApi.setRecordingEnabled(cam.localChannel, false)) return@withContext LocalApi.lastError.ifEmpty { "Couldn't stop recording" }
                        // Fastest first: keep only 1 hour (if this recorder accepts hours), else 1 day.
                        if (!LocalApi.setExpiryHours(cam.localChannel, 1) && !LocalApi.setRetentionDays(cam.localChannel, 1)) {
                            LocalApi.setRecordingEnabled(cam.localChannel, true)
                            return@withContext LocalApi.lastError.ifEmpty { "Couldn't change the setting" }
                        }
                        val now = System.currentTimeMillis()
                        Prefs.setClearing(cam.localChannel, (if (prev == 1) 0 else prev) to now)
                        Prefs.setDeletedBefore(cam.localChannel, now)
                        null
                    }
                    if (err != null) {
                        status.text = err
                        toast("Not changed: $err")
                    } else {
                        toast("${cam.name}: deleting all recordings")
                    }
                    showState(cam, withContext(Dispatchers.IO) { LocalApi.retentionDays(cam.localChannel) }, status, btn, del)
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun resume(cam: Camera, status: TextView, btn: Button, del: Button) {
        val c = Prefs.clearing(cam.localChannel) ?: return
        val stoppedEarly = del.text == "Stop"
        val go = {
            status.text = "Saving…"
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    LocalApi.setRecordingEnabled(cam.localChannel, true) && LocalApi.setRetentionDays(cam.localChannel, c.first)
                }
                // Stopped before the recorder finished: what is left is kept, so show it again.
                if (ok && stoppedEarly) Prefs.setDeletedBefore(cam.localChannel, 0L)
                if (ok) { Prefs.setClearing(cam.localChannel, null); Prefs.setClearingTotal(cam.localChannel, 0L); toast("${cam.name}: recording again") }
                else toast("Couldn't change: ${LocalApi.lastError}")
                showState(cam, withContext(Dispatchers.IO) { LocalApi.retentionDays(cam.localChannel) }, status, btn, del)
            }
        }
        if (del.text == "Stop") AlertDialog.Builder(this).setTitle("Stop deleting ${cam.name}?")
            .setMessage("Deleting isn't finished yet. If you stop now, the recordings that are left are kept and the camera starts recording again.")
            .setPositiveButton("Stop deleting") { _, _ -> go() }
            .setNegativeButton("Keep deleting", null).show()
        else go()
    }

    private fun pick(cam: Camera, status: TextView) {
        AlertDialog.Builder(this).setTitle(cam.name)
            .setItems(choices.map { it.second }.toTypedArray()) { _, i ->
                val days = choices[i].first
                val go = {
                    status.text = "Saving…"
                    lifecycleScope.launch {
                        val ok = withContext(Dispatchers.IO) { LocalApi.setRetentionDays(cam.localChannel, days) }
                        if (ok) {
                            status.text = label(days)
                            toast(if (days == 0) "${cam.name}: keep until full" else "${cam.name}: older than $days day(s) will be deleted")
                        } else {
                            status.text = LocalApi.lastError.ifEmpty { "Couldn't change" }
                        }
                    }
                }
                if (days == 0) go() else AlertDialog.Builder(this)
                    .setTitle("Delete older recordings of ${cam.name}?")
                    .setMessage("The recorder will permanently delete this camera's recordings older than $days day(s), and keep doing so.")
                    .setPositiveButton("Delete older") { _, _ -> go() }
                    .setNegativeButton("Cancel", null).show()
            }.show()
    }

    private fun confirmFormat() {
        AlertDialog.Builder(this).setTitle("Delete ALL recordings?")
            .setMessage("Every recording of every camera on the recorder will be erased permanently. This can't be undone.")
            .setPositiveButton("Continue") { _, _ ->
                val input = field("Type DELETE", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
                AlertDialog.Builder(this).setTitle("Type DELETE to confirm")
                    .setView(input)
                    .setPositiveButton("Format disk") { _, _ ->
                        if (input.text.toString().trim().uppercase() == "DELETE") {
                            AppLock.prompt(this, "Confirm formatting", onSuccess = { format() }, onFail = {
                                // No fingerprint / screen lock set up: the typed confirmation is enough.
                                if (AppLock.unavailableReason(this) != null) format() else toast("Cancelled")
                            })
                        } else toast("Not deleted – you didn't type DELETE")
                    }
                    .setNegativeButton("Cancel", null).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun format() {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val text = note("Formatting… keep the app open and the recorder powered on.")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), 0)
            addView(text); addView(bar)
        }
        val dlg = AlertDialog.Builder(this).setTitle("Deleting all recordings").setView(box).setCancelable(false).show()
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                LocalApi.formatAllDisks { p -> runOnUiThread { bar.progress = p; text.text = "Formatting… $p%" } }
            }
            dlg.dismiss()
            AlertDialog.Builder(this@StorageActivity)
                .setTitle(if (err == null) "Done" else "Formatting failed")
                .setMessage(err ?: "All recordings were deleted. The recorder has started recording again.")
                .setPositiveButton("OK", null).show()
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
