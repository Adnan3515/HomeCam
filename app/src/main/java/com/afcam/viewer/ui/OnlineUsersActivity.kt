package com.afcam.viewer.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.afcam.viewer.BuildConfig
import com.afcam.viewer.Connection
import com.afcam.viewer.Prefs
import com.afcam.viewer.Presence
import com.afcam.viewer.PresenceRule
import com.afcam.viewer.R
import com.afcam.viewer.Route
import com.afcam.viewer.Workers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owner only: who is using the cameras. Workers' phones report by themselves ([Presence]); logins of other
 * devices come from the recorder's own list. Never shows passwords or codes.
 */
class OnlineUsersActivity : SecureActivity() {
    private lateinit var box: LinearLayout
    private lateinit var foot: TextView
    private var sessions: List<com.afcam.viewer.RecorderUser>? = null
    private var asked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val all = page("Online Users")
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        foot = note("")
        all.addView(box); all.addView(foot)
        Presence.activity = "Online Users"
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Presence.seen.collect { draw() } }
                launch { while (isActive) { delay(5_000); draw() } }             // times and time-outs move on
                launch {
                    while (isActive) {
                        if (Connection.route.value == Route.LOCAL) {
                            sessions = withContext(Dispatchers.IO) { runCatching { Presence.recorderSessions() }.getOrNull() }
                            asked = true
                            draw()
                        }
                        delay(15_000)
                    }
                }
            }
        }
    }

    private fun ago(t: Long): String = if (t <= 0) "Never" else if (System.currentTimeMillis() - t < 60_000) "Just Now"
        else DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    private fun draw() {
        box.removeAllViews()
        val now = System.currentTimeMillis()
        val workers = Workers.workers

        box.addView(heading("Owner"))
        card(PresenceRule.Dot.ONLINE, "This Phone", "Owner", "Online", now - Presence.lastTouchTime() < 60_000, listOf(
            "Last Active: ${ago(Presence.lastTouchTime())}",
            "Connection: " + when (Connection.route.value) { Route.NONE -> "Disconnected"; else -> Connection.route.value.label },
            "Device: ${Presence.device}, ${Presence.os}, AF Cam ${BuildConfig.VERSION_NAME}",
        ))
        // Other logins with an owner's account: another phone, a computer, the recorder's web page.
        sessions?.filter { s -> workers.none { it.user.equals(s.user, true) } }?.forEach { s ->
            val mine = s.user.equals(Prefs.localUser, true) && s.ip.isNotEmpty() && s.ip == myIp()
            if (!mine) card(PresenceRule.Dot.ONLINE, s.user, "Recorder Account" + (if (s.type.isNotEmpty()) " (${s.type})" else ""), "Signed In", null, listOfNotNull(
                s.ip.takeIf { it.isNotEmpty() }?.let { "IP Address: $it" }, s.since.takeIf { it.isNotEmpty() }?.let { "Since: ${it.replace('T', ' ').take(19)}" },
            ))
        }

        box.addView(heading("Workers"))
        if (workers.isEmpty()) box.addView(emptyState(R.drawable.ic_people, "No Workers Added"))
        for (w in workers.sortedBy { it.name.lowercase() }) {
            val s = Presence.seen.value[w.user] ?: Presence.Seen()
            val st = PresenceRule.status(now, s.lastSeen, s.lastActive, s.state)
            val rec = sessions?.firstOrNull { it.user.equals(w.user, true) }
            val lines = mutableListOf("Last Active: ${ago(s.lastActive)}")
            var dot = st.dot; var text = st.text
            if (rec != null && st.dot == PresenceRule.Dot.OFFLINE) {
                // Logged in, but this app isn't reporting: an older AF Cam, or a different app.
                dot = PresenceRule.Dot.IDLE; text = "Signed in to the recorder; the app is not reporting"
            }
            lines += "Connection: $text" + (if (s.ip.isNotEmpty() && st.dot != PresenceRule.Dot.OFFLINE) " (${s.ip})" else rec?.ip?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "")
            if (s.device.isNotEmpty()) lines += "Device: ${s.device}, ${s.os}, AF Cam ${s.app}"
            if (st.dot == PresenceRule.Dot.ONLINE && s.activity.isNotEmpty()) lines += "Now: ${s.activity}"
            card(dot, w.name, "Worker · ${w.type}", when (dot) {
                PresenceRule.Dot.ONLINE -> "Online"; PresenceRule.Dot.IDLE -> "Inactive"; PresenceRule.Dot.OFFLINE -> "Offline"
            }, if (dot == PresenceRule.Dot.ONLINE) st.active else null, lines)
        }

        foot.text = "Online: the app is open and connected. Active: used within the last minute.\n\n" +
            "Workers are seen while AF Cam is open here on the same home network, and only with AF Cam 1.3 or newer. " +
            when {
                Connection.route.value != Route.LOCAL -> "This phone is not on the home network, so workers are shown as Offline."
                asked && sessions == null -> "The recorder did not provide its own list of users."
                else -> ""
            }
    }

    private fun myIp(): String = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.first { it is java.net.Inet4Address && it.isSiteLocalAddress }.hostAddress
    }.getOrNull() ?: ""

    private fun card(dot: PresenceRule.Dot, name: String, type: String, state: String, active: Boolean?, lines: List<String>) {
        val tone = when (dot) { PresenceRule.Dot.ONLINE -> Tone.SUCCESS; PresenceRule.Dot.IDLE -> Tone.WARNING; PresenceRule.Dot.OFFLINE -> Tone.NEUTRAL }
        box.addView(card().apply {
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(name, R.style.Type_Subtitle)); addView(text(type, R.style.Type_BodySm, R.color.ink_muted))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(chip(state + (if (active == true) " · Active" else if (active == false) " · Inactive" else ""), tone, R.drawable.ic_dot), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            })
            addView(text(lines.joinToString("\n"), R.style.Type_BodySm, R.color.ink_secondary).apply { setPadding(0, dp(8), 0, 0) })
        })
    }
}
