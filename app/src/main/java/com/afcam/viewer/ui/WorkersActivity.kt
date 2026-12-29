package com.afcam.viewer.ui

import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.afcam.viewer.Camera
import com.afcam.viewer.Connection
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.Route
import com.afcam.viewer.WorkerCloud
import com.afcam.viewer.Workers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owner's screen for workers: Worker Types (which cameras) and the workers themselves.
 * Each worker is a limited user on the recorder (live view, and playback if allowed); their phone is set up with a code
 * that is shown only when the worker is added or gets a new password.
 */
class WorkersActivity : SecureActivity() {
    private lateinit var box: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        box = page("Workers")
        build()
    }

    private fun cameras(): List<Camera> = Connection.cameras.value.filter { it.hasLocal }.sortedBy { it.index }
    private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"
    private fun rights(t: Workers.Type) = if (t.playback) "Live View And Playback" else "Live View Only"

    private fun build() {
        box.removeAllViews()
        box.addView(note("Workers view only the cameras of their Worker Type, and only on the home network unless you turn on Mobile Access for them. " +
            "They have no recorder settings, PTZ or Talk. The recorder enforces each worker's permissions."))
        if (Connection.route.value != Route.LOCAL) {
            box.addView(alertBox("Home Network Required. Workers are stored on the recorder.", Tone.WARNING, "Retry") { Connection.refresh(); box.postDelayed({ if (!isFinishing) build() }, 3000) })
            // Away from home a lost phone can still be cut off: Mobile Access is at EZVIZ, not on the recorder.
            Workers.workers.filter { it.cloudId != null }.takeIf { it.isNotEmpty() }?.let { l ->
                box.addView(heading("Mobile Access"))
                box.addView(group(*l.map { w -> listRow(R.drawable.ic_cloud, w.name, "On · Turn Off") { mobileOff(w) } }.toTypedArray()))
            }
            return
        }
        val types = Workers.types
        val ws = Workers.workers

        box.addView(heading("Workers"))
        if (ws.isEmpty()) box.addView(card(0).apply { addView(emptyState(R.drawable.ic_people, "No Workers Added", if (types.isEmpty()) "Add a Worker Type first." else "")) })
        else box.addView(group(*ws.map { w ->
            val t = types.firstOrNull { it.name == w.type }
            listRow(R.drawable.ic_person, w.name, "${w.type} · ${count(t?.channels?.size ?: 0, "Camera", "Cameras")}${if (w.cloudId != null) " · Mobile Access" else ""}") { workerMenu(w) }
        }.toTypedArray()))
        if (types.isNotEmpty()) box.addView(button("Add Worker", Look.PRIMARY, R.drawable.ic_add) { addWorker() }, LinearLayout.LayoutParams(-1, -2))

        box.addView(heading("Worker Types"))
        if (types.isNotEmpty()) box.addView(group(*types.map { t ->
            listRow(R.drawable.ic_live, t.name, "${count(t.channels.size, "Camera", "Cameras")} · ${count(ws.count { it.type == t.name }, "Worker", "Workers")} · ${rights(t)}") { typeMenu(t) }
        }.toTypedArray()))
        box.addView(button("Add Type", if (types.isEmpty()) Look.PRIMARY else Look.SECONDARY, R.drawable.ic_add) { editType(null) }, LinearLayout.LayoutParams(-1, -2))
    }

    // ---------------- Worker Types ----------------

    private fun typeMenu(t: Workers.Type) = sheet(t.name, listOf(
        Choice("Change Cameras", R.drawable.ic_live) { editType(t) },
        Choice(if (t.playback) "Turn Off Playback" else "Turn On Playback", R.drawable.ic_playback, "Now: ${rights(t)}") { setPlayback(t, !t.playback) },
        Choice("Delete Type", R.drawable.ic_delete, danger = true) {
            if (Workers.workers.any { it.type == t.name }) inform("Worker Type In Use", "Move or delete the workers of ${t.name} first.")
            else confirm("Delete Worker Type?", "${t.name} is removed from AF Cam. Nothing changes on the recorder.", "Delete", danger = true) {
                Workers.types = Workers.types.filter { it.name != t.name }; build()
            }
        },
    ))

    /** Recordings show the past, so this is always the owner's own decision. */
    private fun setPlayback(t: Workers.Type, on: Boolean) {
        val n = count(Workers.workers.count { it.type == t.name }, "worker", "workers")
        confirm(if (on) "Turn On Playback?" else "Turn Off Playback?",
            if (on) "${t.name}: $n can then also view the recordings of their cameras on the home network."
            else "${t.name}: $n can then view live video only. Open playback stops within about 20 seconds.", if (on) "Turn On" else "Turn Off") {
            val new = t.copy(playback = on)
            Workers.types = Workers.types.map { if (it.name == t.name) new else it }
            build(); applyTypeToWorkers(new)
        }
    }

    private fun editType(old: Workers.Type?) {
        val cams = cameras()
        if (cams.isEmpty()) { toast("No Cameras Found"); return }
        val name = field("Worker Type", old?.name ?: "").apply { example = "Guard"; isEnabled = old == null }
        val play = MaterialSwitch(this).apply { text = "Allow Playback"; isChecked = old?.playback ?: false }
        val d = HomeDialog(this).setTitle(if (old == null) "Add Worker Type" else "Change Worker Type")
            .setView(dialogBody(name, play, note("Off: workers of this type view live video only.")))
            .setPositiveButton("Cameras", null).setNegativeButton("Cancel", null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = name.text.toString().trim()
            if (n.isEmpty()) { name.error = "Enter A Name"; return@setOnClickListener }
            if (old == null && Workers.types.any { it.name.equals(n, true) }) { name.error = "Name Already Used"; return@setOnClickListener }
            d.dismiss()
            pickCameras(n, cams, old?.channels?.toSet() ?: emptySet()) { chosen ->
                val t = Workers.Type(n, chosen.sorted(), play.isChecked)
                Workers.types = Workers.types.filter { it.name != n } + t
                build(); toast("Changes Saved")
                if (old != null) applyTypeToWorkers(t)
            }
        }
    }

    private fun pickCameras(name: String, cams: List<Camera>, current: Set<Int>, done: (Set<Int>) -> Unit) {
        val ticks = BooleanArray(cams.size) { cams[it].index in current }
        val dlg = HomeDialog(this).setTitle("Cameras For $name")
            .setMultiChoiceItems(cams.map { it.name }.toTypedArray(), ticks) { _, i, on -> ticks[i] = on }
            .setPositiveButton("Save", null).setNeutralButton("Select All", null).setNegativeButton("Cancel", null).show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val all = !ticks.all { it }
            for (i in ticks.indices) { ticks[i] = all; dlg.listView.setItemChecked(i, all) }
        }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val chosen = cams.filterIndexed { i, _ -> ticks[i] }.map { it.index }.toSet()
            if (chosen.isEmpty()) { toast("Select At Least 1 Camera"); return@setOnClickListener }
            dlg.dismiss(); done(chosen)
        }
    }

    private fun wait(title: String) = HomeDialog(this).setTitle(title).setMessage("The recorder is saving the change.").setCancelable(false).show()

    /** Updates the recorder permissions of every worker of a type after its cameras changed. */
    private fun applyTypeToWorkers(t: Workers.Type) {
        val ws = Workers.workers.filter { it.type == t.name }
        if (ws.isEmpty()) return
        val wait = wait("Updating Workers")
        lifecycleScope.launch {
            val failed = withContext(Dispatchers.IO) { ws.mapNotNull { w -> (Workers.setPermissions(w.recorderId, t.channels, t.playback) ?: WorkerCloud.update(w, t))?.let { "${w.name}: $it" } } }
            wait.dismiss()
            if (failed.isEmpty()) toast("Workers Updated") else inform("Some Workers Not Updated", failed.joinToString("\n"))
        }
    }

    // ---------------- Workers ----------------

    private fun addWorker() = sheet("Select Worker Type", Workers.types.map { t -> Choice(t.name, R.drawable.ic_live, "${count(t.channels.size, "Camera", "Cameras")} · ${rights(t)}") { nameWorker(t) } })

    private fun nameWorker(type: Workers.Type) {
        val input = field("Worker Name", "", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val d = HomeDialog(this).setTitle("Add Worker").setView(dialogBody(input, note("Worker Type: ${type.name}")))
            .setPositiveButton("Add", null).setNegativeButton("Cancel", null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) { input.error = "Enter A Name"; return@setOnClickListener }
            d.dismiss(); create(name, type)
        }
    }

    private fun create(name: String, type: Workers.Type) {
        val wait = wait("Adding Worker")
        lifecycleScope.launch {
            val (w, err) = withContext(Dispatchers.IO) {
                val user = Workers.userNameFor(name)
                val pass = Workers.newPassword()
                val (id, e) = Workers.createOnRecorder(user, pass, type.channels, type.playback)
                if (id == null) null to e
                else {
                    Prefs.setWorkerPassword(user, pass)
                    val w = Workers.Worker(name, user, type.name, id)
                    Workers.workers = Workers.workers + w
                    w to ""
                }
            }
            wait.dismiss(); build()
            if (w == null) inform("Worker Not Added", err) else { toast("Worker Added"); showCode(w) }
        }
    }

    private fun workerMenu(w: Workers.Worker) = sheet(w.name, listOf(
        Choice("Worker Type", R.drawable.ic_live, w.type) { changeType(w) },
        Choice("Mobile Access", R.drawable.ic_cloud, if (w.cloudId != null) "On. Cameras also away from home." else "Off. Home network only.") { if (w.cloudId != null) mobileOff(w) else mobileOn(w) },
        Choice("New Password", R.drawable.ic_key, "Shows a new worker code. The old phone loses access.") { newPassword(w) },
        Choice("Delete Worker", R.drawable.ic_delete, danger = true) { deleteWorker(w) },
    ), "Recorder Username: ${w.user}")

    private fun changeType(w: Workers.Worker) = sheet("Worker Type For ${w.name}", Workers.types.map { t ->
        Choice(t.name, R.drawable.ic_live, "${count(t.channels.size, "Camera", "Cameras")} · ${rights(t)}", on = t.name == w.type) {
            lifecycleScope.launch {
                // EZVIZ first: if that fails, nothing has changed yet.
                val err = withContext(Dispatchers.IO) { WorkerCloud.update(w, t) ?: Workers.setPermissions(w.recorderId, t.channels, t.playback) }
                if (err != null) { inform("Worker Type Not Changed", err); return@launch }
                Workers.workers = Workers.workers.map { if (it.user == w.user) it.copy(type = t.name) else it }
                build(); toast("Changes Saved")
            }
        }
    })

    private fun mobileOn(w: Workers.Worker) {
        WorkerCloud.missing()?.let { inform("Mobile Access Not Available", it); return }
        val t = Workers.typeOf(w)
        confirm("Turn On Mobile Access?", "${w.name} can then view their ${count(t?.channels?.size ?: 0, "camera", "cameras")}${if (t?.playback == true) " and recordings" else ""} from anywhere, over mobile data or other Wi-Fi.\n\n" +
            "To receive it, their phone must have AF Cam open on the home Wi-Fi while yours is open too. This is needed again at least once a week. " +
            "Their phone also gets the recorder's video verification code, but never your EZVIZ login.", "Turn On") { mobile(w, true) }
    }

    private fun mobileOff(w: Workers.Worker) =
        confirm("Turn Off Mobile Access?", "${w.name} can then view the cameras only on the home network.", "Turn Off", danger = true) { mobile(w, false) }

    private fun mobile(w: Workers.Worker, on: Boolean) {
        val wait = HomeDialog(this).setTitle("Mobile Access").setMessage("EZVIZ is saving the change.").setCancelable(false).show()
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) { if (on) WorkerCloud.turnOn(w) else WorkerCloud.turnOff(w) }
            wait.dismiss(); build()
            if (err != null) inform(if (on) "Mobile Access Not Turned On" else "Mobile Access Still On", err) else toast(if (on) "Mobile Access On" else "Mobile Access Off")
        }
    }

    private fun newPassword(w: Workers.Worker) =
        confirm("Create New Password?", "${w.name}'s phone loses access until it scans or types the new worker code. Use this when a phone is lost.", "New Password") {
            lifecycleScope.launch {
                val pass = Workers.newPassword()
                // The old phone loses Mobile Access as well: the new one gets its own.
                val mobile = w.cloudId != null
                val err = withContext(Dispatchers.IO) { WorkerCloud.turnOff(w)?.let { "Mobile Access could not be turned off. $it" } ?: Workers.setPassword(w.recorderId, w.user, pass) }
                if (err != null) { build(); inform("Password Not Changed", err); return@launch }
                Prefs.setWorkerPassword(w.user, pass)
                val again = if (mobile) withContext(Dispatchers.IO) { WorkerCloud.turnOn(w) } else null
                build(); showCode(w)
                if (again != null) inform("Mobile Access Is Off", "Turn it on again for ${w.name}. $again")
            }
        }

    private fun deleteWorker(w: Workers.Worker) =
        confirm("Delete Worker?", "${w.name}'s account is removed from the recorder and their phone can no longer view the cameras. This cannot be undone.", "Delete", danger = true) {
            lifecycleScope.launch {
                val cloud = withContext(Dispatchers.IO) { WorkerCloud.turnOff(w) }
                if (cloud != null) { inform("Worker Not Deleted", "Mobile Access could not be turned off. $cloud"); return@launch }
                val ok = withContext(Dispatchers.IO) { Workers.deleteOnRecorder(w.recorderId) }
                if (ok) { forget(w); toast("Worker Deleted") }
                else confirm("Worker Not Deleted", "The recorder did not remove ${w.name}'s account, so their phone may still have access. Remove the worker from this list anyway?", "Remove", danger = true) { forget(w) }
            }
        }

    private fun forget(w: Workers.Worker) {
        Workers.workers = Workers.workers.filter { it.user != w.user }
        Prefs.setWorkerPassword(w.user, null)
        build()
    }

    /** Shown once, after adding a worker or making a new password. Never in a screenshot, whatever the preference says. */
    private fun showCode(w: Workers.Worker) {
        val pass = Prefs.workerPassword(w.user)
        val bmp = qr(Workers.qrText(w, pass)) ?: run { inform("Worker Code Unavailable", "Use New Password to try again."); return }
        val typed = Workers.typedCode(w, pass)
        val code = if (typed != null) text(typed, R.style.Type_Title).apply { typeface = android.graphics.Typeface.MONOSPACE; gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(8)) }
            else note("No typed code is available for this worker.")
        HomeDialog(this).setTitle("Worker Code")
            .setView(dialogBody(
                text("${w.name} · ${w.type}", R.style.Type_Subtitle),
                ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true; setPadding(0, dp(12), 0, dp(12)); contentDescription = "QR Code For ${w.name}" },
                text("Or Type This Code", R.style.Type_Label, R.color.ink_secondary), code,
                note("On the worker's phone, install AF Cam and choose Scan Code or Type Code. Do not share a picture: the code is the worker's login. It is shown only now; use New Password to make another.")))
            .setPositiveButton("Close", null).show().window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun qr(text: String): Bitmap? {
        val m = runCatching { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 640, 640, mapOf(EncodeHintType.MARGIN to 2)) }.getOrNull() ?: return null
        val bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565)
        // Always black on white, in both themes: scanners need it.
        for (x in 0 until m.width) for (y in 0 until m.height) bmp.setPixel(x, y, if (m[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        return bmp
    }
}
