package com.afcam.viewer.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.afcam.viewer.LinkCodec
import com.afcam.viewer.PcLink
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Links this phone with AF Cam PC by scanning or typing the code it shows, and shows the PCs linked already. */
class LinkActivity : SecureActivity() {
    private lateinit var box: LinearLayout
    private var wait: AlertDialog? = null
    private val scan = registerForActivityResult(ScanQr()) { res -> res?.let { accept(it, typed = false) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        box = page("Linked PCs")
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { PcLink.online.collect { build() } } }
    }

    private fun build() {
        box.removeAllViews()
        box.addView(note("A linked PC needs no login of its own. The recorder login, cloud access, camera names and order, and workers stay the same on both while both apps are open on the home network."))
        val pcs = PcLink.pcs
        if (pcs.isEmpty()) box.addView(card(0).apply { addView(emptyState(R.drawable.ic_pc, "No PC Linked", "Open AF Cam on the PC and choose Link Phone. Then scan or type the code it shows.")) })
        else box.addView(group(*pcs.map { pc ->
            val on = pc.key in PcLink.online.value
            listRow(R.drawable.ic_pc, pc.name, null, trailing = chip(if (on) "Connected" else "Not Connected", if (on) Tone.SUCCESS else Tone.NEUTRAL, if (on) R.drawable.ic_check else R.drawable.ic_offline)) { remove(pc) }
        }.toTypedArray()))
        box.addView(button("Scan Code", Look.PRIMARY, R.drawable.ic_scan) {
            scan.launch("Scan the code in AF Cam on the PC")
        }, LinearLayout.LayoutParams(-1, -2))
        box.addView(button("Type Code", Look.SECONDARY, R.drawable.ic_edit) { typeCode("", null) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun typeCode(value: String, problem: String?) {
        val input = field("PC Code", value, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).code()
        if (problem != null) input.error = problem
        HomeDialog(this).setTitle("Type Code")
            .setView(dialogBody(text("On the PC, choose Link Phone. The code is below the QR code. Dashes and spaces are optional.", R.style.Type_BodyMd, R.color.ink_secondary), input))
            .setPositiveButton("Link") { _, _ -> accept(input.text.toString(), typed = true) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun accept(text: String, typed: Boolean) {
        val code = LinkCodec.code(text)
        if (code == null) {
            if (typed) typeCode(text, "Code Incorrect. Check all 12 characters.")
            else inform("Code Not Accepted", "Scan the code shown under Link Phone in AF Cam on the PC. If it is that code, update AF Cam on the PC.")
            return
        }
        confirm("Link This PC?", if (Prefs.localConfigured) "The PC gets full owner access: this phone's recorder login, cloud access and workers. Link only a PC you trust."
            else "This phone gets the recorder login, cloud access and workers from the PC.", "Link") {
            if (Prefs.appLock && AppLock.unavailableReason(this) == null) AppLock.prompt(this, "Link This PC", onSuccess = { link(code) }) else link(code)
        }
    }

    private fun link(code: String) {
        val dialog = HomeDialog(this).setTitle("Linking").setMessage("Waiting for the PC. Both must be on the home network.").setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> PcLink.cancel() }.show()
        wait = dialog
        lifecycleScope.launch {
            val secret = withContext(Dispatchers.Default) { LinkCodec.secret(code) }
            if (dialog.isShowing) PcLink.link(secret) { ok -> runOnUiThread { if (!isDestroyed) linked(ok) } }
        }
    }

    private fun linked(ok: Boolean) {
        wait?.dismiss(); wait = null
        if (!ok) { inform("PC Not Linked", "Check that the PC shows the code and that both are on the same home network. Then try again."); return }
        toast("PC Linked")
        if (intent.getBooleanExtra("first", false)) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        else build()
    }

    private fun remove(pc: PcLink.Pc) = confirm("Remove ${pc.name}?", "Changes are no longer shared. The PC keeps its access until you sign out there or change the recorder password.", "Remove", danger = true) {
        PcLink.remove(pc); build()
    }

    override fun onDestroy() { wait?.dismiss(); super.onDestroy() }
}
