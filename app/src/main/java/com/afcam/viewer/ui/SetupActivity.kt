package com.afcam.viewer.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.afcam.viewer.App
import com.afcam.viewer.CloudApi
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * How AF Cam reaches the recorder. As a wizard (first setup): recorder, cloud, verification code.
 * Opened from Settings with "step": only that part, with a Save button.
 */
class SetupActivity : SecureActivity() {
    companion object { const val RECORDER = 1; const val CLOUD = 2; const val CODE = 3 }

    private lateinit var ip: Field
    private lateinit var port: Field
    private lateinit var user: Field
    private lateinit var pass: Field
    private lateinit var appKey: Field
    private lateinit var appSecret: Field
    private lateinit var code: Field
    private lateinit var parts: Map<Int, LinearLayout>
    private lateinit var header: TextView
    private lateinit var next: MaterialButton
    private lateinit var result: FrameLayout
    private lateinit var cloudResult: FrameLayout
    private var step = RECORDER
    private val wizard get() = !intent.hasExtra("step")

    private val oauthReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { onSignedIn() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        step = savedInstanceState?.getInt("step") ?: intent.getIntExtra("step", RECORDER)
        val box = page(titleOf(step))
        header = text("", R.style.Type_Eyebrow, R.color.ink_muted).apply { visibility = if (wizard) View.VISIBLE else View.GONE }
        box.addView(header)
        result = FrameLayout(this); cloudResult = FrameLayout(this)
        val part = { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { box.addView(it) } }
        parts = mapOf(RECORDER to part(), CLOUD to part(), CODE to part())

        parts[RECORDER]!!.apply {
            addView(note("Use the recorder's own login. Scan Wi-Fi fills in the address."))
            addView(button("Scan Wi-Fi", icon = R.drawable.ic_wifi) { scan() }, wide())
            ip = field("IP Address", Prefs.localIp, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).code()
            port = field("Port", Prefs.localPort.toString(), InputType.TYPE_CLASS_NUMBER).code()
            user = field("Username", Prefs.localUser, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            pass = field("Password", Prefs.localPassword, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            ip.example = "192.168.1.64"
            addView(ip); addView(port); addView(user); addView(pass); addView(result)
            addView(button("Test") { testLocal() }, wide())
        }
        parts[CLOUD]!!.apply {
            addView(note("Used away from home. It needs an AppKey and a Secret from the EZVIZ developer site:\n\n" +
                "1. Open the site for your account's region and sign in with your EZVIZ login.\n" +
                "2. Open Account Settings, then Appkey Management.\n" +
                "3. Copy the AppKey. Tap Check next to the Secret and copy it too."))
            addView(text("Asia, Middle East:\nisgpopen.ezviz.com/console/home.html\nEurope:\nieuopen.ezviz.com/console/home.html\n" +
                "India:\niindiaopen.ezviz.com/console/home.html\nNorth America:\niusopen.ezviz.com/console/home.html", R.style.Type_Code, R.color.ink_secondary).apply { setTextIsSelectable(true) })
            appKey = field("AppKey", Prefs.appKey, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            appSecret = field("Secret", Prefs.appSecret, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            addView(appKey); addView(appSecret); addView(cloudResult)
            addView(button("Test") { testCloud() }, wide())
            addView(row(button("EZVIZ Login") { signIn() }, button("Sign Out") { CloudApi.signOut(); tell(cloudResult, "Signed Out", Tone.NEUTRAL); Connection.refresh() }))
            addView(button("Storage Status", Look.QUIET) { diskStatus() }, wide())
            if (Prefs.accessToken.isNotEmpty()) tell(cloudResult, "EZVIZ access is saved on this phone.", Tone.INFO)
        }
        parts[CODE]!!.apply {
            addView(note("Needed only when EZVIZ video encryption is on. It is the 6-letter code on the recorder's label."))
            code = field("Verification Code", Prefs.defaultVerifyCode, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            addView(code)
        }
        next = button("Save", Look.PRIMARY) { onNext() }
        box.addView(next, wide().apply { topMargin = dp(16) })
        if (wizard) box.addView(button("Skip", Look.QUIET) { if (step == CODE) finish() else showStep(step + 1) }, wide())
        showStep(step)
        ContextCompat.registerReceiver(this, oauthReceiver, IntentFilter("com.videogo.action.OAUTH_SUCCESS_ACTION"), ContextCompat.RECEIVER_EXPORTED)
    }

    private fun wide() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    private fun titleOf(s: Int) = if (wizard) "Set Up Recorder" else when (s) { RECORDER -> "Recorder Connection"; CLOUD -> "Cloud Connection"; else -> "Verification Code" }

    private fun showStep(s: Int) {
        step = s
        title = titleOf(s)
        header.text = "Step $s Of 3 · " + when (s) { RECORDER -> "Home Network"; CLOUD -> "Cloud Connection"; else -> "Verification Code" }
        parts.forEach { (k, v) -> v.visibility = if (k == s) View.VISIBLE else View.GONE }
        next.text = if (!wizard) "Save" else if (s == CODE) "Finish" else "Next"
    }

    private fun onNext() {
        if (step == RECORDER && ip.text.isBlank()) { ip.error = "Enter The IP Address"; return }
        if (step == RECORDER && pass.text.isEmpty()) { pass.error = "Enter The Password"; return }
        save()
        if (wizard && step < CODE) { showStep(step + 1); return }
        toast("Changes Saved"); finish()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("step", step) }

    private fun changed() = ip.text.toString().trim() != Prefs.localIp || (port.text.toString().toIntOrNull() ?: 8000) != Prefs.localPort ||
        user.text.toString().trim().ifBlank { "admin" } != Prefs.localUser || pass.text.toString() != Prefs.localPassword ||
        appKey.text.toString().trim() != Prefs.appKey || appSecret.text.toString().trim() != Prefs.appSecret ||
        code.text.toString().trim().uppercase() != Prefs.defaultVerifyCode

    private fun save() {
        if (!changed()) return
        val keyChanged = appKey.text.toString().trim() != Prefs.appKey || appSecret.text.toString().trim() != Prefs.appSecret
        Prefs.localIp = ip.text.toString()
        Prefs.localPort = port.text.toString().toIntOrNull() ?: 8000
        Prefs.localUser = user.text.toString().ifBlank { "admin" }
        Prefs.localPassword = pass.text.toString()
        Prefs.appKey = appKey.text.toString()
        Prefs.appSecret = appSecret.text.toString()
        if (keyChanged) { Prefs.accessToken = ""; Prefs.tokenExpiry = 0 }
        Prefs.defaultVerifyCode = code.text.toString()
        CloudApi.initSdk(application)
        (application as App).scheduleAlarmCheck()
        LocalApi.logout()
        Connection.refresh()
    }

    private fun leave() {
        if (wizard && step > RECORDER) { showStep(step - 1); return }
        if (!changed()) { finish(); return }
        confirm("Save Changes?", "The connection details were changed.", "Save", cancel = "Discard", onCancel = { finish() }) { save(); toast("Changes Saved"); finish() }
    }
    @Deprecated("Deprecated in Java") override fun onBackPressed() = leave()
    override fun onSupportNavigateUp(): Boolean { leave(); return true }

    private fun tell(where: FrameLayout, message: String, tone: Tone) { where.removeAllViews(); where.addView(alertBox(message, tone)) }

    // ---- Recorder ----

    private fun scan() {
        tell(result, "Scanning the home Wi-Fi for recorders", Tone.INFO)
        lifecycleScope.launch {
            // Recorders (NVR / DVR, model DS-7xxx / DS-9xxx / iDS-7xxx) first, then cameras.
            val found = withContext(Dispatchers.IO) { LocalApi.scan(this@SetupActivity) }.sortedBy { if (isRecorder(it.deviceTypeDes)) 0 else 1 }
            if (found.isEmpty()) { tell(result, "No Recorder Found. Connect This Phone To The Recorder's Wi-Fi.", Tone.WARNING); return@launch }
            result.removeAllViews()
            sheet("Select Recorder", found.map { d ->
                Choice(d.deviceTypeDes ?: "Device", if (isRecorder(d.deviceTypeDes)) R.drawable.ic_recorder else R.drawable.ic_live,
                    (if (isRecorder(d.deviceTypeDes)) "Recorder" else "Camera") + " · ${d.localIp}:${d.localPort}" + if (!d.isActived) " · Not Activated" else "") {
                    ip.setText(d.localIp)
                    port.setText((d.localPort.takeIf { it > 0 } ?: 8000).toString())
                }
            })
        }
    }

    private fun isRecorder(model: String?) =
        model != null && Regex("^(i?DS-(7|8|9)\\d|.*NVR|.*DVR)", RegexOption.IGNORE_CASE).containsMatchIn(model)

    private fun testLocal() {
        save()
        if (!Prefs.localConfigured) { tell(result, "Enter the IP address and the password first.", Tone.WARNING); return }
        tell(result, "Connecting to ${Prefs.localIp}", Tone.INFO)
        lifecycleScope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) {
                when {
                    !LocalApi.reachable(3000) -> false to "Recorder Unavailable. Check The IP Address And The Home Wi-Fi."
                    LocalApi.login() < 0 -> false to LocalApi.lastError
                    else -> true to "Recorder Connected\n" + LocalApi.describe() + "\nCameras: ${LocalApi.cameras().size}"
                }
            }
            tell(result, msg, if (ok) Tone.SUCCESS else Tone.DANGER)
        }
    }

    // ---- Cloud ----

    private fun testCloud() {
        save()
        if (Prefs.appKey.isEmpty()) { appKey.error = "Enter The AppKey"; return }
        tell(cloudResult, "Connecting to EZVIZ", Tone.INFO)
        lifecycleScope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) {
                runCatching {
                    if (!CloudApi.ensureToken()) false to CloudApi.lastError.ifEmpty { "Cloud Connection Failed. Check The AppKey And Secret." }
                    else {
                        val cams = CloudApi.cameras()
                        true to "Cloud Connection Ready\nDevices: ${CloudApi.lastDevices.size}\nCameras: ${cams.size}"
                    }
                }.getOrElse { false to "Cloud Connection Failed. ${CloudApi.errText(it)}" }
            }
            tell(cloudResult, msg, if (ok) Tone.SUCCESS else Tone.DANGER)
            Connection.refresh()
        }
    }

    private fun signIn() {
        if (appKey.text.isBlank()) { appKey.error = "Enter The AppKey"; return }
        save()
        lifecycleScope.launch {
            val areas = withContext(Dispatchers.IO) { runCatching { CloudApi.sdk.areaList }.getOrNull() }
            if (areas.isNullOrEmpty()) { tell(cloudResult, "Regions Unavailable. Check The AppKey And The Internet Connection.", Tone.DANGER); return@launch }
            sheet("Account Region", areas.map { a -> Choice(a.name) { CloudApi.sdk.openLoginPage(a.id) } })
        }
    }

    private fun onSignedIn() {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { Prefs.accessToken = ""; Prefs.tokenExpiry = 0; CloudApi.ensureToken() }
            tell(cloudResult, if (ok) "Signed In To EZVIZ" else "Sign-In Failed. Try Again.", if (ok) Tone.SUCCESS else Tone.DANGER)
            Connection.refresh()
        }
    }

    private fun diskStatus() {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    if (!CloudApi.ensureToken()) return@runCatching CloudApi.lastError.ifEmpty { "Cloud Connection Failed. Check Your EZVIZ Setup." }
                    if (CloudApi.lastDevices.isEmpty()) CloudApi.cameras()
                    CloudApi.lastDevices.joinToString("\n\n") { (s, n) -> "$n\n" + CloudApi.storageStatus(s) }
                }.getOrElse { "Storage Status Unavailable. ${CloudApi.errText(it)}" }
            }
            inform("Storage", text.ifEmpty { "No devices in this EZVIZ account." })
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(oauthReceiver) }
    }
}
