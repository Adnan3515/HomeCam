package com.homecam.viewer.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.homecam.viewer.App
import com.homecam.viewer.CloudApi
import com.homecam.viewer.Connection
import com.homecam.viewer.LocalApi
import com.homecam.viewer.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : SecureActivity() {
    private lateinit var ip: EditText
    private lateinit var port: EditText
    private lateinit var user: EditText
    private lateinit var pass: EditText
    private lateinit var localResult: TextView
    private lateinit var appKey: EditText
    private lateinit var appSecret: EditText
    private lateinit var cloudResult: TextView
    private lateinit var code: EditText

    private val oauthReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { onSignedIn() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Settings"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(40)) }
        scroll.addView(box)
        setContentView(scroll)

        // ---------- Local recorder ----------
        box.addView(heading("Home recorder – used on your Wi-Fi (like Hik-Connect)"))
        box.addView(note("Enter the recorder's address and its own login (the one you use on the recorder's screen, usually \"admin\"). Tap Scan to find it on your Wi-Fi."))
        ip = field("Recorder IP, e.g. 192.168.1.64", Prefs.localIp, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        port = field("Port (8000)", Prefs.localPort.toString(), InputType.TYPE_CLASS_NUMBER)
        user = field("Username", Prefs.localUser)
        pass = field("Recorder password", Prefs.localPassword, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        box.addView(ip); box.addView(port); box.addView(user); box.addView(pass)
        box.addView(row(
            ctrlButton("Scan Wi-Fi") { scan() },
            ctrlButton("Test") { testLocal() },
            ctrlButton("Reboot recorder") { confirmReboot() },
        ))
        localResult = note("")
        box.addView(localResult)
        box.addView(row(
            ctrlButton("Manage cameras") { startActivity(Intent(this, ManageCamerasActivity::class.java)) },
            ctrlButton("Delete recordings") { startActivity(Intent(this, StorageActivity::class.java)) },
        ))

        // ---------- EZVIZ cloud ----------
        box.addView(heading("EZVIZ cloud – used on mobile data (like the EZVIZ app)"))
        box.addView(note(
            "One-time setup: open the EZVIZ developer site for your account's region and sign in with your normal EZVIZ login:\n" +
                "• Asia / Middle East: isgpopen.ezviz.com/console/home.html\n" +
                "• Europe: ieuopen.ezviz.com/console/home.html\n" +
                "• India: iindiaopen.ezviz.com/console/home.html\n" +
                "• North America: iusopen.ezviz.com/console/home.html\n" +
                "Then go to Account Settings → Appkey management, copy the AppKey, press Check next to the Secret and copy it here. " +
                "The app finds your region by itself."
        ))
        appKey = field("AppKey", Prefs.appKey)
        appSecret = field("Secret", Prefs.appSecret, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        box.addView(appKey); box.addView(appSecret)
        box.addView(row(
            ctrlButton("Save & test") { testCloud() },
            ctrlButton("Sign in with EZVIZ") { signIn() },
            ctrlButton("Sign out") { CloudApi.signOut(); cloudResult.text = "Signed out"; Connection.refresh() },
        ))
        cloudResult = note(if (Prefs.accessToken.isNotEmpty()) "Connected to EZVIZ" else "")
        box.addView(cloudResult)
        box.addView(ctrlButton("Recorder disk status (cloud)") { diskStatus() })

        box.addView(heading("Video encryption"))
        box.addView(note("If EZVIZ video encryption is on, enter the 6-letter verification code printed on the recorder's label."))
        code = field("Verification code", Prefs.defaultVerifyCode, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        box.addView(code)

        // ---------- Security ----------
        box.addView(heading("Security"))
        box.addView(MaterialSwitch(this).apply {
            text = "Fingerprint lock (ask for fingerprint or phone PIN to open the app)"
            isChecked = Prefs.appLock
            setOnCheckedChangeListener(object : android.widget.CompoundButton.OnCheckedChangeListener {
                override fun onCheckedChanged(btn: android.widget.CompoundButton, on: Boolean) {
                    fun revert() { btn.setOnCheckedChangeListener(null); btn.isChecked = !on; btn.setOnCheckedChangeListener(this) }
                    AppLock.unavailableReason(this@SettingsActivity)?.let { toast(it); revert(); return }
                    // Confirm with the fingerprint both to turn it on and to turn it off.
                    AppLock.prompt(this@SettingsActivity,
                        if (on) "Turn on fingerprint lock" else "Turn off fingerprint lock",
                        onSuccess = {
                            Prefs.appLock = on
                            AppLock.markUnlocked()
                            toast(if (on) "Fingerprint lock is on" else "Fingerprint lock is off")
                        },
                        onFail = { revert() })
                }
            })
        })
        box.addView(note("When on, the app locks when opened and after 30 seconds in the background."))
        box.addView(secureSwitch("Block screenshots & screen recording", !Prefs.allowScreenshots) { Prefs.allowScreenshots = !it })
        box.addView(note("Stops other apps (and spyware) from recording or capturing the camera video, and hides it in the recent-apps view. Takes effect when you reopen a screen."))
        box.addView(secureSwitch("Copy snapshots & recordings to the phone's Gallery", Prefs.copyToGallery) { Prefs.copyToGallery = it })
        box.addView(note("Off = they're kept only inside HomeCam (Menu → Gallery), where other apps can't read them."))
        box.addView(note("Saved passwords are encrypted with a key stored in the phone's secure hardware."))

        // ---------- Options ----------
        box.addView(heading("Options"))
        box.addView(MaterialSwitch(this).apply {
            text = "Start in HD (uses more data)"
            isChecked = Prefs.hdDefault
            setOnCheckedChangeListener { _, v -> Prefs.hdDefault = v }
        })
        box.addView(MaterialSwitch(this).apply {
            text = "Live previews on the home grid"
            isChecked = Prefs.gridLive
            setOnCheckedChangeListener { _, v -> Prefs.gridLive = v }
        })
        box.addView(MaterialSwitch(this).apply {
            text = "Notify me about new motion alarms (checks every 15 min)"
            isChecked = Prefs.alarmNotify
            setOnCheckedChangeListener { _, v -> Prefs.alarmNotify = v; (application as App).scheduleAlarmCheck() }
        })
        box.addView(note("Switch between Wi-Fi and cloud automatically with \"Auto\" on the home screen, or force one."))
        box.addView(ctrlButton("Save") { save(); toast("Saved"); finish() })

        ContextCompat.registerReceiver(
            this, oauthReceiver, IntentFilter("com.videogo.action.OAUTH_SUCCESS_ACTION"), ContextCompat.RECEIVER_EXPORTED
        )
    }

    /** A switch that needs the fingerprint (when the lock is on) before it makes the app less secure. */
    private fun secureSwitch(label: String, value: Boolean, set: (Boolean) -> Unit) = MaterialSwitch(this).apply {
        text = label
        isChecked = value
        setOnCheckedChangeListener(object : android.widget.CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(btn: android.widget.CompoundButton, on: Boolean) {
                fun revert() { btn.setOnCheckedChangeListener(null); btn.isChecked = !on; btn.setOnCheckedChangeListener(this) }
                if (Prefs.appLock && AppLock.unavailableReason(this@SettingsActivity) == null) {
                    AppLock.prompt(this@SettingsActivity, "Confirm security change", onSuccess = { set(on) }, onFail = { revert() })
                } else set(on)
            }
        })
    }

    private fun save() {
        Prefs.localIp = ip.text.toString()
        Prefs.localPort = port.text.toString().toIntOrNull() ?: 8000
        Prefs.localUser = user.text.toString().ifBlank { "admin" }
        Prefs.localPassword = pass.text.toString()
        val keyChanged = appKey.text.toString().trim() != Prefs.appKey || appSecret.text.toString().trim() != Prefs.appSecret
        Prefs.appKey = appKey.text.toString()
        Prefs.appSecret = appSecret.text.toString()
        if (keyChanged) { Prefs.accessToken = ""; Prefs.tokenExpiry = 0 }
        Prefs.defaultVerifyCode = code.text.toString()
        CloudApi.initSdk(application)
        (application as App).scheduleAlarmCheck()
        LocalApi.logout()
        Connection.refresh()
    }

    private fun scan() {
        localResult.text = "Scanning your Wi-Fi for recorders and cameras…"
        lifecycleScope.launch {
            // Recorders (NVR / DVR, model DS-7xxx / DS-9xxx / iDS-7xxx) first, then cameras.
            val found = withContext(Dispatchers.IO) { LocalApi.scan(this@SettingsActivity) }
                .sortedBy { if (isRecorder(it.deviceTypeDes)) 0 else 1 }
            if (found.isEmpty()) {
                localResult.text = "Nothing found. Make sure the phone is on the same Wi-Fi as the recorder."
                return@launch
            }
            localResult.text = "Found ${found.size} device(s)"
            val labels = found.map { (if (isRecorder(it.deviceTypeDes)) "★ RECORDER  " else "Camera  ") +
                "${it.deviceTypeDes ?: "Device"}\n${it.localIp}:${it.localPort}" +
                if (!it.isActived) "  (not activated)" else "" }
            AlertDialog.Builder(this@SettingsActivity).setTitle("Choose your recorder")
                .setItems(labels.toTypedArray()) { _, i ->
                    ip.setText(found[i].localIp)
                    port.setText((found[i].localPort.takeIf { it > 0 } ?: 8000).toString())
                }.show()
        }
    }

    private fun isRecorder(model: String?) =
        model != null && Regex("^(i?DS-(7|8|9)\\d|.*NVR|.*DVR)", RegexOption.IGNORE_CASE).containsMatchIn(model)

    private fun testLocal() {
        save()
        localResult.text = "Connecting to ${Prefs.localIp}…"
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) {
                when {
                    !Prefs.localConfigured -> "Enter the IP address and password first."
                    !LocalApi.reachable(3000) -> "No answer from ${Prefs.localIp}:${Prefs.localPort}. Are you on the home Wi-Fi?"
                    LocalApi.login() < 0 -> LocalApi.lastError
                    else -> "✔ Connected\n" + LocalApi.describe() + "\nCameras: ${LocalApi.cameras().size}"
                }
            }
            localResult.text = msg
        }
    }

    private fun confirmReboot() {
        AlertDialog.Builder(this).setTitle("Reboot recorder?")
            .setMessage("Recording stops for about 2 minutes while it restarts.")
            .setPositiveButton("Reboot") { _, _ ->
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { LocalApi.reboot() }
                    toast(if (ok) "Recorder is rebooting" else "Reboot failed – test the connection first")
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun testCloud() {
        save()
        cloudResult.text = "Connecting to EZVIZ…"
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    when {
                        Prefs.appKey.isEmpty() -> "Enter your AppKey first."
                        !CloudApi.ensureToken() -> CloudApi.lastError.ifEmpty { "Couldn't sign in. Check AppKey and Secret." }
                        else -> {
                            val cams = CloudApi.cameras()
                            "✔ Connected – ${CloudApi.lastDevices.size} device(s), ${cams.size} camera(s)\n" +
                                CloudApi.lastDevices.joinToString("\n") { "${it.second} (${it.first})" }
                        }
                    }
                }.getOrElse { "Error: ${CloudApi.errText(it)}" }
            }
            cloudResult.text = msg
            Connection.refresh()
        }
    }

    private fun signIn() {
        if (appKey.text.isBlank()) { toast("Enter your AppKey first"); return }
        save()
        lifecycleScope.launch {
            val areas = withContext(Dispatchers.IO) { runCatching { CloudApi.sdk.areaList }.getOrNull() }
            if (areas.isNullOrEmpty()) {
                cloudResult.text = "Couldn't load regions. Check the AppKey and internet connection."
                return@launch
            }
            AlertDialog.Builder(this@SettingsActivity).setTitle("Your EZVIZ account region")
                .setItems(areas.map { it.name }.toTypedArray()) { _, i -> CloudApi.sdk.openLoginPage(areas[i].id) }
                .show()
        }
    }

    private fun onSignedIn() {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { Prefs.accessToken = ""; Prefs.tokenExpiry = 0; CloudApi.ensureToken() }
            cloudResult.text = if (ok) "✔ Signed in to EZVIZ" else "Sign-in did not complete"
            Connection.refresh()
        }
    }

    private fun diskStatus() {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    if (!CloudApi.ensureToken()) return@runCatching "Connect EZVIZ first."
                    if (CloudApi.lastDevices.isEmpty()) CloudApi.cameras()
                    CloudApi.lastDevices.joinToString("\n\n") { (s, n) -> "$n\n" + CloudApi.storageStatus(s) }
                }.getOrElse { CloudApi.errText(it) }
            }
            AlertDialog.Builder(this@SettingsActivity).setTitle("Storage").setMessage(text.ifEmpty { "No devices" })
                .setPositiveButton("OK", null).show()
        }
    }

    override fun onPause() {
        super.onPause()
        if (isFinishing) save()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(oauthReceiver) }
    }

    override fun onSupportNavigateUp(): Boolean { save(); finish(); return true }
}
