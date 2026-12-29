package com.afcam.viewer.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.afcam.viewer.Prefs
import com.afcam.viewer.R

/**
 * Fingerprint lock. When enabled, the app asks for the fingerprint (or the phone's PIN /
 * pattern as a fallback) on launch and whenever it comes back after being in the
 * background for more than [GRACE_MS].
 */
object AppLock {
    private const val GRACE_MS = 30_000L
    const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    @Volatile private var unlocked = false
    private var backgroundSince = 0L

    fun install() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) { backgroundSince = SystemClock.elapsedRealtime() }
            override fun onStart(owner: LifecycleOwner) {
                if (backgroundSince > 0 && SystemClock.elapsedRealtime() - backgroundSince > GRACE_MS) unlocked = false
            }
        })
    }

    val needsUnlock get() = Prefs.appLock && !unlocked

    fun markUnlocked() { unlocked = true }

    /** Null when the phone can do it, otherwise a reason to show the user. */
    fun unavailableReason(ctx: Context): String? =
        when (BiometricManager.from(ctx).canAuthenticate(AUTHENTICATORS)) {
            BiometricManager.BIOMETRIC_SUCCESS -> null
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                "This phone has no fingerprint or screen lock. Add one in the phone's security settings first."
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE, BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
                "The fingerprint sensor is not available."
            else -> "This phone does not support Fingerprint Lock."
        }

    /** Shows the system fingerprint dialog. */
    fun prompt(activity: AppCompatActivity, title: String, onSuccess: () -> Unit, onFail: (String) -> Unit = {}) {
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
                override fun onAuthenticationError(code: Int, msg: CharSequence) = onFail(msg.toString())
            })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle("Use your fingerprint or phone PIN")
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build()
        )
    }
}

/** Base for every screen: sends the user to the lock screen when the app is locked. */
abstract class SecureActivity : AppCompatActivity() {
    /** Screens a worker's phone may open (live view and playback only). */
    open val allowedForWorkers = false

    override fun onCreate(savedInstanceState: Bundle?) {
        if (resources.configuration.fontScale > 1.4f) theme.applyStyle(R.style.AFCam_LargeText, true)
        super.onCreate(savedInstanceState)
        if (Prefs.workerMode && !allowedForWorkers) { finish(); return }
        // Block screenshots / screen recording / recent-apps thumbnails unless the user allowed them.
        if (!Prefs.allowScreenshots || Prefs.appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        com.afcam.viewer.Presence.touched()
    }

    override fun onContentChanged() {
        super.onContentChanged()
        // Ignore taps when another app draws over us (tap-jacking / fake overlay attacks).
        window.decorView.filterTouchesWhenObscured = true
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    override fun onResume() {
        super.onResume()
        if (!Prefs.activated) {
            startActivity(Intent(this, ActivationActivity::class.java))
            overridePendingTransition(0, 0)
            return
        }
        if (AppLock.needsUnlock) {
            startActivity(Intent(this, LockActivity::class.java))
            overridePendingTransition(0, 0)
        }
    }
}

/**
 * Asked once on every phone AF Cam is installed on: the install code. Only a salted hash of the
 * code is in the app. Wrong codes make you wait longer each time.
 */
class ActivationActivity : AppCompatActivity() {
    private companion object {
        // PBKDF2-HMAC-SHA256, 150 000 rounds: slow on purpose, so guessing the code from the app takes very long.
        const val SALT = "homecam-install-v3"
        const val ROUNDS = 150_000
        const val HASH = "667cdc55d506cf3e3aaf41d1e68ebe905ea5fc6539fecb31ccc7103a98342c2f"

        fun hashOf(code: String): String {
            val spec = javax.crypto.spec.PBEKeySpec(code.toCharArray(), SALT.toByteArray(), ROUNDS, 256)
            return javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
                .joinToString("") { "%02x".format(it) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val box = welcome("AF Cam", "Enter the Install Code to use AF Cam on this phone.")
        val input = field("Install Code", "", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        box.addView(input, LinearLayout.LayoutParams(-1, -2))
        var checking = false
        box.addView(button("Continue", Look.PRIMARY) { btn ->
            val now = System.currentTimeMillis()
            if (now < Prefs.codeLockUntil) { input.error = "Too Many Attempts. Try again in ${(Prefs.codeLockUntil - now) / 1000 + 1} s."; return@button }
            if (checking || input.text.isEmpty()) return@button
            checking = true; btn.isEnabled = false; btn.text = "Checking"
            val typed = input.text.toString()
            Thread {
                val hash = runCatching { hashOf(typed) }.getOrDefault("")
                runOnUiThread { checking = false; btn.isEnabled = true; btn.text = "Continue"; onChecked(hash, input) }
            }.start()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        window.decorView.filterTouchesWhenObscured = true
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }
        })
    }

    private fun onChecked(hash: String, input: Field) {
            val now = System.currentTimeMillis()
            if (java.security.MessageDigest.isEqual(hash.toByteArray(), HASH.toByteArray())) {
                Prefs.activated = true; Prefs.codeFails = 0
                finish(); overridePendingTransition(0, 0)
            } else {
                val fails = Prefs.codeFails + 1
                Prefs.codeFails = fails
                if (fails >= 3) Prefs.codeLockUntil = now + 30_000L * (1L shl (fails - 3).coerceAtMost(6))
                input.setText("")
                input.error = if (fails >= 3) "Install Code Incorrect. Wait ${30L * (1L shl (fails - 3).coerceAtMost(6))} s before trying again." else "Install Code Incorrect. Try Again."
            }
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.activated) finish()
    }
}

/** The lock screen. */
class LockActivity : AppCompatActivity() {
    private lateinit var msg: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val box = welcome("AF Cam Locked", "", R.drawable.ic_lock)
        msg = note("Use your fingerprint or phone PIN.").apply { gravity = Gravity.CENTER }
        box.addView(msg)
        box.addView(button("Unlock", Look.PRIMARY) { ask() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        window.decorView.filterTouchesWhenObscured = true

        // Back from the lock screen leaves the app (still locked) instead of revealing it.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }
        })
    }

    override fun onResume() {
        super.onResume()
        if (!AppLock.needsUnlock) { finish(); return }
        ask()
    }

    private var prompting = false

    private fun ask() {
        if (prompting) return   // returning from the PIN screen resumes us; don't ask twice
        prompting = true
        AppLock.prompt(this, "Unlock AF Cam",
            onSuccess = {
                prompting = false
                AppLock.markUnlocked()
                finish()
                overridePendingTransition(0, 0)
            },
            onFail = { prompting = false; msg.text = it })
    }
}
