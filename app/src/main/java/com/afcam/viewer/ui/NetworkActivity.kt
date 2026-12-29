package com.afcam.viewer.ui

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.NetPerf
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How the network in use performs, and how AF Cam may use it. No addresses or logins are shown. */
class NetworkActivity : SecureActivity() {
    private val values = LinkedHashMap<String, TextView>()
    private lateinit var previewBox: LinearLayout
    private val qualities = LinkedHashMap<Boolean, MaterialButton>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val box = page("Network Performance")

        box.addView(heading("Now"))
        box.addView(group(*listOf("Connection", "Route", "Profile", "Response Time", "Download Speed").map(::value).toTypedArray()))
        box.addView(heading("Last Video"))
        box.addView(group(*listOf("Status", "Quality", "First Picture", "Interruptions").map(::value).toTypedArray()))
        box.addView(note("AF Cam always uses the network this phone is connected to. A slow network is never swapped for another one."))

        box.addView(heading("Video"))
        box.addView(card().apply {
            addView(text("Preferred Video Quality", R.style.Type_Label, R.color.ink_secondary).apply { setPadding(0, 0, 0, dp(8)) })
            val line = LinearLayout(context)
            for ((hd, n) in listOf(true to "HD", false to "SD")) {
                val b = button(n) { Prefs.preferHd = hd; showQuality() }
                qualities[hd] = b
                line.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (!hd) marginStart = dp(8) })
            }
            addView(line)
            addView(note("For a single large camera. Several cameras side by side always use their light preview stream."))
        })
        box.addView(group(
            setting("Automatic Quality", "Uses SD while the network can't carry HD, and returns to HD when it can.", Prefs.autoQuality) { Prefs.autoQuality = it },
            setting("Data Saver", "Always the light stream, and fewer cameras starting at once.", Prefs.dataSaver) { Prefs.dataSaver = it; showQuality() },
            setting("Playback Buffer", "After an interruption, collects a moment of video before playing on, so it doesn't stop again at once.", Prefs.playbackBuffer) { Prefs.playbackBuffer = it },
            setting("Pause Background Work", "Update checks, event checks and preview pictures wait while you watch a camera.", Prefs.pauseBackground) { Prefs.pauseBackground = it },
        ))
        showQuality()

        previewBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(previewBox)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                NetPerf.page(true)
                try { NetPerf.state.collect { show(it) } } finally { NetPerf.page(false) }
            }
        }
        lifecycleScope.launch { Connection.route.collect { if (it == Route.LOCAL) loadPreviews() else previewBox.removeAllViews() } }
    }

    private fun value(name: String): View {
        val v = text("", R.style.Type_BodyMd, R.color.ink_secondary)
        values[name] = v
        return listRow(0, name, null, trailing = v, onClick = null)
    }

    private fun show(s: NetPerf.Snapshot) {
        fun put(k: String, v: String) { values.getValue(k).let { if (it.text.toString() != v) it.text = v } }
        val route = Connection.route.value
        put("Connection", if (Connection.onWifi()) "Wi-Fi" else if (route == Route.NONE) "Not Connected" else "Mobile Data")
        put("Route", route.label)
        put("Profile", NetPerf.profile.label)
        put("Response Time", s.latencyMs?.let { "$it ms" } ?: if (route == Route.NONE) "Unavailable" else "Measuring")
        put("Download Speed", if (s.bestKbps >= 100) "Up To %.1f Mbit/s".format(s.bestKbps / 1000f) else "Open A Camera To Measure")
        val seen = s.startMs > 0
        put("Status", when { s.buffering -> "Buffering"; s.playing > 0 -> if (s.playback) "Playing Recording" else "Live"; seen -> "Closed"; else -> "No Video Yet" })
        put("Quality", when { !seen || s.hd == null -> "No Video Yet"; s.hd -> "HD"; else -> "SD" })
        put("First Picture", if (seen) "After %.1f s".format(s.startMs / 1000f) else "No Video Yet")
        put("Interruptions", if (!seen) "No Video Yet" else if (s.freezes == 0) "None" else "${s.freezes}, %.0f s In Total".format(s.frozenMs / 1000f))
    }

    private fun showQuality() = qualities.forEach { (hd, b) -> b.chosen(hd == (Prefs.preferHd && !Prefs.dataSaver)); b.isEnabled = !Prefs.dataSaver }

    private fun setting(name: String, sub: String, value: Boolean, change: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(8))
        addView(MaterialSwitch(context).apply { text = name; isChecked = value; setOnCheckedChangeListener { _, on -> change(on) } }, LinearLayout.LayoutParams(-1, -2))
        addView(note(sub).apply { setPadding(0, 0, dp(64), dp(4)) })
    }

    // ---- the recorder's preview streams ----

    /** Enough for a sharp small window; larger preview pictures get a little more. */
    private fun target(p: LocalApi.Preview) = if (p.width > 800) 1024 else 512

    private suspend fun previews(): List<LocalApi.Preview> = withContext(Dispatchers.IO) {
        Connection.cameras.value.filter { it.hasLocal && !it.blocked }.chunked(4).flatMap { few -> few.map { c -> async { runCatching { LocalApi.previewStream(LocalApi.isapiId(c.localChannel)) }.getOrNull() } }.awaitAll() }.filterNotNull()
    }

    private suspend fun loadPreviews() {
        val all = previews()
        previewBox.removeAllViews()
        if (all.isEmpty()) return
        val heavy = all.filter { it.kbps > target(it) }
        val old = Prefs.previewLimits
        previewBox.addView(heading("Preview Streams"))
        previewBox.addView(card().apply {
            addView(text(if (heavy.isEmpty()) "Light Previews" else "Heavy Previews", R.style.Type_Subtitle))
            addView(note(if (heavy.isEmpty()) "The recorder's preview streams are small enough for a weak network."
                else "${heavy.size} of ${all.size} cameras may use up to ${heavy.maxOf { it.kbps }} kbit/s for their small preview. On weak Wi-Fi and mobile data this makes cameras start slowly and stand still. Recordings use another stream and don't change."))
            if (heavy.isNotEmpty()) addView(button("Reduce Previews") {
                confirm("Reduce Preview Streams?", "The recorder will limit the preview stream of ${heavy.size} cameras to 512 kbit/s, or 1024 kbit/s for large previews. Every app that shows these previews gets the smaller stream. Recordings and HD video stay the same.", "Reduce") {
                    change(heavy.map { it to target(it) }, remember = true)
                }
            })
            if (old.isNotEmpty()) addView(button("Restore Previews") {
                confirm("Restore Preview Streams?", "The recorder gets back the limits it had before AF Cam reduced them.", "Restore") {
                    change(all.mapNotNull { p -> old[p.camera]?.let { p to it } }, remember = false)
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        })
    }

    private fun change(list: List<Pair<LocalApi.Preview, Int>>, remember: Boolean) {
        previewBox.removeAllViews()
        val progress = note("").also { previewBox.addView(heading("Preview Streams")); previewBox.addView(it) }
        lifecycleScope.launch {
            var bad = 0
            list.forEachIndexed { i, (p, kbps) ->
                progress.text = "Saving camera ${i + 1} of ${list.size}. Keep this page open."
                // The old value is kept first, so it can be restored even if this is interrupted.
                if (remember && p.camera !in Prefs.previewLimits) Prefs.previewLimits = Prefs.previewLimits + (p.camera to p.kbps)
                val ok = withContext(Dispatchers.IO) { runCatching { LocalApi.setPreviewLimit(p, kbps) }.getOrDefault(false) }
                if (!ok) bad++
                if (!remember && ok) Prefs.previewLimits = Prefs.previewLimits - p.camera
            }
            if (bad == 0) toast("Changes Saved") else inform("Some Previews Not Changed", "$bad of ${list.size} cameras did not accept the new limit. Change it in Recorder Settings, under Video / Image.")
            loadPreviews()
        }
    }
}
