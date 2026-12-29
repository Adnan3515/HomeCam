package com.afcam.viewer.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.afcam.viewer.App
import com.afcam.viewer.Connection
import com.afcam.viewer.ModePref
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.Updater

/** AF Cam's own preferences. Nothing here changes the recorder. */
class PreferencesActivity : SecureActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val box = page("App Preferences")

        // ---- Security ----
        box.addView(heading("Security"))
        box.addView(group(
            setting("Fingerprint Lock", "Asks for your fingerprint or phone PIN when AF Cam is opened, and after 30 seconds in the background.", Prefs.appLock) { btn, on -> lock(btn, on) },
            setting("Allow Screenshots", "When off, screenshots, screen recording and the recent-apps preview are blocked. Applies when a screen is opened again.", Prefs.allowScreenshots) { btn, on -> secure(btn) { Prefs.allowScreenshots = on } },
            setting("Copy To Phone Gallery", "Other apps can then open your snapshots and recordings. When off, they stay inside AF Cam.", Prefs.copyToGallery) { btn, on -> secure(btn) { Prefs.copyToGallery = on } },
        ))
        box.addView(note("Saved passwords are encrypted with a key held by Android's Keystore."))

        // ---- Notifications ----
        box.addView(heading("Notifications"))
        box.addView(group(setting("Motion Events", "Checks for new events every 15 minutes through EZVIZ.", Prefs.alarmNotify) { _, on ->
            Prefs.alarmNotify = on
            (application as App).scheduleAlarmCheck()
            if (on && Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }))

        // ---- Appearance ----
        box.addView(heading("Appearance"))
        val themes = LinearLayout(this)
        val shown = mutableMapOf<String, MaterialButton>()
        for ((k, n) in listOf("system" to "System", "light" to "Light", "dark" to "Dark")) {
            val b = button(n) { shown.forEach { (x, v) -> v.chosen(x == k) }; Prefs.theme = k }
            shown[k] = b; b.chosen(Prefs.theme == k)
            themes.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (shown.size > 1) marginStart = dp(8) })
        }
        box.addView(card().apply { addView(text("Theme", R.style.Type_Label, R.color.ink_secondary).apply { setPadding(0, 0, 0, dp(8)) }); addView(themes) })

        // ---- Connection ----
        box.addView(heading("Connection"))
        fun name(m: ModePref) = when (m) { ModePref.AUTO -> "Automatic Connection"; ModePref.LOCAL -> "Home Network"; ModePref.CLOUD -> "Cloud Connection" }
        val modeName = text(name(Prefs.mode), R.style.Type_BodySm, R.color.ink_muted)
        val mode = listRow(R.drawable.ic_network, "Route", null, trailing = modeName) {
            sheet("Connection", ModePref.values().map { m ->
                Choice(name(m), when (m) { ModePref.AUTO -> R.drawable.ic_network; ModePref.LOCAL -> R.drawable.ic_wifi; ModePref.CLOUD -> R.drawable.ic_cloud },
                    if (m == ModePref.AUTO) "Home Network first, otherwise Cloud Connection." else null, on = Prefs.mode == m) { Prefs.mode = m; modeName.text = name(m); Connection.refresh() }
            })
        }
        box.addView(group(mode,
            listRow(R.drawable.ic_faster, "Network Performance", "Video quality, data and connection speed") { startActivity(android.content.Intent(this, NetworkActivity::class.java)) },
            setting("Live Previews On Home", "When off, Home shows still pictures until you open a camera.", Prefs.gridLive) { _, on -> Prefs.gridLive = on },
        ))

        // ---- App updates and about ----
        val updates = UpdateSection(this)
        box.addView(updates)
        box.addView(heading("About"))
        box.addView(card().apply {
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_mark) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(8) })
            addView(text("AF Cam ${Updater.installed}", R.style.Type_Title))
            addView(note("Views and manages a Hikvision recorder and its cameras. AF Cam is an independent app; it is not made or endorsed by Hikvision or EZVIZ."))
            addView(note("Icons: Lucide, ISC Licence."))
        })
        val scroll = box.parent as ScrollView
        if (intent.getBooleanExtra("updates", false) && savedInstanceState == null) scroll.post { scroll.scrollTo(0, updates.top) }
    }

    /** A switch with its explanation below it. */
    private fun setting(name: String, sub: String, value: Boolean, change: (CompoundButton, Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(8))
        addView(MaterialSwitch(context).apply {
            text = name; isChecked = value
            setOnCheckedChangeListener { b, on -> if (b.tag != REVERT) change(b, on) }
        }, LinearLayout.LayoutParams(-1, -2))
        addView(note(sub).apply { setPadding(0, 0, dp(64), dp(4)) })
    }

    private fun revert(b: CompoundButton) { b.tag = REVERT; b.isChecked = !b.isChecked; b.tag = null }

    private fun lock(btn: CompoundButton, on: Boolean) {
        AppLock.unavailableReason(this)?.let { inform("Fingerprint Lock Unavailable", it); revert(btn); return }
        // Confirmed with the fingerprint both to turn it on and to turn it off.
        AppLock.prompt(this, if (on) "Turn On Fingerprint Lock" else "Turn Off Fingerprint Lock", onSuccess = {
            Prefs.appLock = on; AppLock.markUnlocked(); toast(if (on) "Fingerprint Lock On" else "Fingerprint Lock Off")
        }, onFail = { revert(btn) })
    }

    /** Needs the fingerprint (when the lock is on) before a privacy setting changes. */
    private fun secure(btn: CompoundButton, set: () -> Unit) {
        if (Prefs.appLock && AppLock.unavailableReason(this) == null) AppLock.prompt(this, "Confirm Security Change", onSuccess = set, onFail = { revert(btn) })
        else set()
    }

    private companion object { const val REVERT = "revert" }
}
