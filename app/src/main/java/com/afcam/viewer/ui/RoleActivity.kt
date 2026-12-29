package com.afcam.viewer.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import com.afcam.viewer.Connection
import com.afcam.viewer.Presence
import com.afcam.viewer.R
import com.afcam.viewer.Workers

/** A calm page with the AF Cam mark (or an icon), a title and what follows. Used before the app itself opens. */
fun AppCompatActivity.welcome(title: String, message: String, icon: Int = R.drawable.ic_mark): LinearLayout {
    supportActionBar?.hide()
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(40), dp(24), dp(40)) }
    box.addView(ImageView(this).apply {
        setImageResource(icon); if (icon != R.drawable.ic_mark) setColorFilter(getColor(R.color.primary_text))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(64), dp(64)))
    box.addView(text(title, R.style.Type_PageTitle).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(4)); ViewCompat.setAccessibilityHeading(this, true) })
    if (message.isNotEmpty()) box.addView(text(message, R.style.Type_BodyMd, R.color.ink_muted).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(16)) })
    setContentView(ScrollView(this).apply { isFillViewport = true; addView(box) })
    return box
}

/** Whose phone this is: the owner's (set up the recorder) or a worker's (scan or type the code from the owner). */
class RoleActivity : SecureActivity() {
    private val scan = registerForActivityResult(ScanQr()) { res -> res?.let { accept(it, typed = false) } }
    private val workerOnly get() = intent.getBooleanExtra("worker", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val box = welcome(if (workerOnly) "Worker Phone" else "AF Cam", if (workerOnly) "Use the code shown on the owner's phone." else "Who uses this phone?")
        val rows = mutableListOf<View>()
        if (!workerOnly) rows += listRow(R.drawable.ic_recorder, "Owner — Set Up Recorder", "Full access") { startActivity(Intent(this, SetupActivity::class.java)); finish() }
        if (!workerOnly) rows += listRow(R.drawable.ic_pc, "Owner — Link PC", "Takes the access from AF Cam on your PC") { startActivity(Intent(this, LinkActivity::class.java).putExtra("first", true)) }
        rows += listRow(R.drawable.ic_scan, "Worker — Scan Code", "Assigned cameras, Home Network only") {
            scan.launch("Scan the worker code on the owner's phone")
        }
        rows += listRow(R.drawable.ic_edit, "Worker — Type Code", "When the code cannot be scanned") { typeCode("", null) }
        box.addView(group(*rows.toTypedArray()))
        if (workerOnly) box.addView(button("Cancel", Look.QUIET) { finish() })
    }

    private fun typeCode(value: String, problem: String?) {
        val input = field("Worker Code", value, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).code()
        if (problem != null) input.error = problem
        HomeDialog(this).setTitle("Type Code")
            .setView(dialogBody(text("The code is below the QR code on the owner's phone. Dashes and spaces are optional.", R.style.Type_BodyMd, R.color.ink_secondary), input))
            .setPositiveButton("Connect") { _, _ -> accept(input.text.toString(), typed = true) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun accept(code: String, typed: Boolean) {
        val err = Workers.applyQr(code)
        if (err != null) { if (typed) typeCode(code, err) else inform("Code Not Accepted", err); return }
        toast("Worker Access Ready")
        Connection.refresh(); Presence.restart()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (workerOnly) finish() else finishAffinity() }
}
