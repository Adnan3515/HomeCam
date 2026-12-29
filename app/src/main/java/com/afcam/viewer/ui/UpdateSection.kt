package com.afcam.viewer.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.Updater
import kotlinx.coroutines.launch

/** "App updates" in Settings (owner's phone). */
@SuppressLint("ViewConstructor", "SetTextI18n")
class UpdateSection(private val act: AppCompatActivity) : LinearLayout(act) {
    private val info = act.text("", R.style.Type_BodyMd)
    private val status = act.note("")
    private val bar = LinearProgressIndicator(act).apply { max = 100; visibility = GONE }
    private val checkBtn: MaterialButton = act.button("Check", icon = R.drawable.ic_reload) { Updater.check() }
    private val updateBtn: MaterialButton = act.button("Update", Look.PRIMARY, R.drawable.ic_update) { update() }
    private val laterBtn: MaterialButton = act.button("Later") { Updater.remindLater(act); act.toast("Reminder Set For Tomorrow") }
    private val notesBtn: MaterialButton = act.button("Release Notes") { shownRelease?.let { notes(it) } }
    private val cancelBtn: MaterialButton = act.button("Cancel") { Updater.cancel() }
    private var shownRelease: Updater.Release? = null

    init {
        orientation = VERTICAL
        addView(act.heading("App Updates"))
        addView(act.card().apply {
            addView(info); addView(status); addView(bar, LayoutParams(-1, -2).apply { topMargin = act.dp(8); bottomMargin = act.dp(8) })
            addView(act.row(updateBtn, laterBtn)); addView(cancelBtn, LayoutParams(-1, -2))
            addView(act.row(checkBtn, notesBtn))
            addView(MaterialSwitch(act).apply {
                text = "Check Automatically"
                isChecked = Prefs.autoUpdateCheck
                setOnCheckedChangeListener { _, on -> Prefs.autoUpdateCheck = on }
            }, LayoutParams(-1, -2))
            addView(act.note("Checks once a day. Updates come from AF Cam's public GitHub page and must be signed with the same key as this app. Android asks before installing."))
        })
        act.lifecycleScope.launch { act.repeatOnLifecycle(Lifecycle.State.STARTED) { Updater.state.collect { show(it) } } }
    }

    private fun update() {
        // Android only lets apps the user trusts ask for an installation.
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            act.confirm("Allow App Updates", "Android needs your permission once: turn on \"Allow from this source\" for AF Cam, then return and tap Update again.", "Open Settings") {
                runCatching { act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}"))) }
            }
            return
        }
        Updater.downloadAndInstall()
    }

    private fun notes(r: Updater.Release) {
        act.inform("Release Notes ${r.version}", r.notes.replace(Regex("(?m)^#+\\s*"), "").replace("**", "").replace("`", "").ifBlank { "No release notes." })
    }

    private fun show(s: Updater.State) {
        val rel = when (s) {
            is Updater.State.UpToDate -> s.latest
            is Updater.State.Available -> s.release
            is Updater.State.Downloading -> s.release
            is Updater.State.Verifying -> s.release
            is Updater.State.Installing -> s.release
            is Updater.State.Failed -> s.release
            else -> shownRelease
        }
        shownRelease = rel
        val size = rel?.manifest?.size?.let { " · ${it / 1_000_000} MB" } ?: ""
        info.text = "Installed Version: ${Updater.installed}" +
            (rel?.let { "\nLatest Version: ${it.version}$size" + (if (it.date.isNotEmpty()) "\nReleased: ${it.date}" else "") } ?: "")
        status.text = when (s) {
            is Updater.State.Idle -> if (Prefs.lastUpdateCheck > 0)
                "Last Checked ${android.text.format.DateUtils.getRelativeTimeSpanString(Prefs.lastUpdateCheck)}" else "Not Checked Yet"
            is Updater.State.Checking -> "Checking"
            is Updater.State.UpToDate -> if (s.latest == null) "No Release Available" else "Latest Version Installed"
            is Updater.State.Available -> "Update Available"
            is Updater.State.Downloading -> "Downloading ${s.percent}%"
            is Updater.State.Verifying -> "Checking The Download"
            is Updater.State.Installing -> "Confirm the update in Android's installer. AF Cam then restarts."
            is Updater.State.Failed -> s.message
        }
        status.setTextColor(act.getColor(when (s) {
            is Updater.State.Failed -> R.color.danger
            is Updater.State.Available -> R.color.success
            else -> R.color.ink_muted
        }))
        fun on(v: android.view.View, b: Boolean) { v.visibility = if (b) VISIBLE else GONE }
        val busy = s is Updater.State.Downloading || s is Updater.State.Verifying || s is Updater.State.Checking
        on(bar, busy)
        // A moving bar where no real percentage exists.
        if (s is Updater.State.Downloading) { if (bar.isIndeterminate) { bar.visibility = GONE; bar.isIndeterminate = false; bar.visibility = VISIBLE }; bar.progress = s.percent }
        else if (busy && !bar.isIndeterminate) { bar.visibility = GONE; bar.isIndeterminate = true; bar.visibility = VISIBLE }
        on(updateBtn, (s is Updater.State.Available || s is Updater.State.Installing || (s is Updater.State.Failed && rel?.manifest != null)))
        updateBtn.text = if (s is Updater.State.Failed || s is Updater.State.Installing) "Retry" else "Update"
        on(laterBtn, s is Updater.State.Available)
        on(cancelBtn, s is Updater.State.Downloading)
        on(checkBtn, !busy && s !is Updater.State.Installing)
        on(notesBtn, rel != null)
    }
}
