package com.homecam.viewer.ui

import android.graphics.Bitmap
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.homecam.viewer.Camera
import com.homecam.viewer.Connection
import com.homecam.viewer.Prefs
import com.homecam.viewer.Route
import com.homecam.viewer.Workers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owner's screen for workers: worker types (which cameras) and the workers themselves.
 * Each worker is a live-view-only user on the recorder; their phone is set up with a QR code.
 */
class WorkersActivity : SecureActivity() {
    private lateinit var box: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Workers"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val scroll = ScrollView(this)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(40)) }
        scroll.addView(box)
        setContentView(scroll)
        build()
    }

    private fun cameras(): List<Camera> = Connection.cameras.value.filter { it.hasLocal }.sortedBy { it.index }

    private fun build() {
        box.removeAllViews()
        box.addView(note(
            "Workers can only watch LIVE video of the cameras of their type, and only when their phone is on your home Wi-Fi. " +
                "No playback, no recordings, no settings. The recorder itself enforces this.\n\n" +
                "1. Make worker types (e.g. \"Guard\" with 12 cameras, \"Helper\" with 6).\n" +
                "2. Add each worker and choose their type.\n" +
                "3. Install HomeCam on the worker's phone, choose \"Worker – scan code\" and scan the QR code shown here."
        ))
        if (Connection.route.value != Route.LOCAL) {
            box.addView(note("⚠ Connect to your home Wi-Fi first: workers are created on the recorder."))
            return
        }

        // ---- Types ----
        box.addView(heading("Worker types"))
        val types = Workers.types
        if (types.isEmpty()) box.addView(note("No types yet."))
        for (t in types) {
            val count = Workers.workers.count { it.type == t.name }
            box.addView(listRow("${t.name}  —  ${t.channels.size} cameras  ·  $count worker(s)") { typeMenu(t) })
        }
        box.addView(ctrlButton("+ Add worker type") { editType(null) })

        // ---- Workers ----
        box.addView(heading("Workers"))
        val ws = Workers.workers
        if (ws.isEmpty()) box.addView(note("No workers yet."))
        for (w in ws) {
            box.addView(listRow("${w.name}  —  ${w.type}\n    login: ${w.user}") { workerMenu(w) })
        }
        box.addView(ctrlButton("+ Add worker") {
            if (Workers.types.isEmpty()) toast("Add a worker type first") else addWorker()
        })
    }

    private fun listRow(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTextColor(getColor(android.R.color.white))
        setPadding(dp(4), dp(12), dp(4), dp(12))
        setBackgroundResource(android.R.drawable.list_selector_background)
        setOnClickListener { onClick() }
    }

    // ---------------- types ----------------

    private fun typeMenu(t: Workers.Type) {
        AlertDialog.Builder(this).setTitle(t.name)
            .setItems(arrayOf("Change cameras", "Delete type")) { _, i ->
                if (i == 0) editType(t)
                else if (Workers.workers.any { it.type == t.name }) toast("Move or delete the workers of this type first")
                else { Workers.types = Workers.types.filter { it.name != t.name }; build() }
            }.show()
    }

    private fun editType(old: Workers.Type?) {
        val cams = cameras()
        if (cams.isEmpty()) { toast("No cameras found"); return }
        val nameF = field("Type name (e.g. Guard)", old?.name ?: "")
        if (old != null) nameF.isEnabled = false
        AlertDialog.Builder(this).setTitle(if (old == null) "New worker type" else "Cameras for ${old.name}")
            .setView(LinearLayout(this).apply { setPadding(dp(18), dp(4), dp(18), 0); addView(nameF, LinearLayout.LayoutParams(-1, -2)) })
            .setPositiveButton("Next – choose cameras") { _, _ ->
                val name = nameF.text.toString().trim()
                if (name.isEmpty()) { toast("Enter a name"); return@setPositiveButton }
                if (old == null && Workers.types.any { it.name.equals(name, true) }) { toast("That type already exists"); return@setPositiveButton }
                pickCameras(name, cams, old?.channels?.toSet() ?: emptySet()) { chosen ->
                    val t = Workers.Type(name, chosen.sorted())
                    Workers.types = Workers.types.filter { it.name != name } + t
                    build()
                    if (old != null) applyTypeToWorkers(t)
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pickCameras(name: String, cams: List<Camera>, current: Set<Int>, done: (Set<Int>) -> Unit) {
        val ticks = BooleanArray(cams.size) { cams[it].index in current }
        val dlg = AlertDialog.Builder(this).setTitle("$name – cameras they may watch")
            .setMultiChoiceItems(cams.map { "D${it.index}  ${it.name}" }.toTypedArray(), ticks) { _, i, on -> ticks[i] = on }
            .setPositiveButton("Save", null)
            .setNeutralButton("All", null)
            .setNegativeButton("Cancel", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val all = !ticks.all { it }
                for (i in ticks.indices) { ticks[i] = all; dlg.listView.setItemChecked(i, all) }
            }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosen = cams.filterIndexed { i, _ -> ticks[i] }.map { it.index }.toSet()
                if (chosen.isEmpty()) { toast("Tick at least one camera"); return@setOnClickListener }
                dlg.dismiss(); done(chosen)
            }
        }
        dlg.show()
    }

    /** Updates the recorder permissions of every worker of a type after its cameras changed. */
    private fun applyTypeToWorkers(t: Workers.Type) {
        val ws = Workers.workers.filter { it.type == t.name }
        if (ws.isEmpty()) return
        val wait = AlertDialog.Builder(this).setMessage("Updating ${ws.size} worker(s) on the recorder…").setCancelable(false).show()
        lifecycleScope.launch {
            val failed = withContext(Dispatchers.IO) { ws.mapNotNull { w -> Workers.setLiveOnly(w.recorderId, t.channels)?.let { "${w.name}: $it" } } }
            wait.dismiss()
            if (failed.isEmpty()) toast("Updated. Workers see the new cameras next time they open the app.")
            else AlertDialog.Builder(this@WorkersActivity).setTitle("Some workers weren't updated")
                .setMessage(failed.joinToString("\n")).setPositiveButton("OK", null).show()
        }
    }

    // ---------------- workers ----------------

    private fun typeSpinner(selected: String?): Spinner = Spinner(this).apply {
        val names = Workers.types.map { "${it.name} (${it.channels.size} cameras)" }
        adapter = ArrayAdapter(this@WorkersActivity, android.R.layout.simple_spinner_dropdown_item, names)
        setSelection(Workers.types.indexOfFirst { it.name == selected }.coerceAtLeast(0))
    }

    private fun addWorker() {
        val nameF = field("Worker's name", "")
        val sp = typeSpinner(null)
        AlertDialog.Builder(this).setTitle("Add worker")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0)
                addView(nameF); addView(TextView(context).apply { text = "Type" }); addView(sp)
            })
            .setPositiveButton("Add") { _, _ ->
                val name = nameF.text.toString().trim()
                if (name.isEmpty()) { toast("Enter a name"); return@setPositiveButton }
                val type = Workers.types[sp.selectedItemPosition]
                val wait = AlertDialog.Builder(this).setMessage("Creating $name on the recorder…").setCancelable(false).show()
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        val user = Workers.userNameFor(name)
                        val pass = Workers.newPassword()
                        val (id, err) = Workers.createOnRecorder(user, pass, type.channels)
                        if (id == null) null to err
                        else {
                            Prefs.setWorkerPassword(user, pass)
                            val w = Workers.Worker(name, user, type.name, id)
                            Workers.workers = Workers.workers + w
                            w to ""
                        }
                    }
                    wait.dismiss()
                    build()
                    val w = res.first
                    if (w == null) AlertDialog.Builder(this@WorkersActivity).setTitle("Worker not added")
                        .setMessage(res.second).setPositiveButton("OK", null).show()
                    else showQr(w)
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun workerMenu(w: Workers.Worker) {
        AlertDialog.Builder(this).setTitle(w.name)
            .setItems(arrayOf("Show QR code (set up their phone)", "Change type", "New password (old phone stops working)", "Delete worker")) { _, i ->
                when (i) {
                    0 -> showQr(w)
                    1 -> changeType(w)
                    2 -> newPassword(w)
                    3 -> deleteWorker(w)
                }
            }.show()
    }

    private fun changeType(w: Workers.Worker) {
        val sp = typeSpinner(w.type)
        AlertDialog.Builder(this).setTitle("Type for ${w.name}")
            .setView(LinearLayout(this).apply { setPadding(dp(18), dp(8), dp(18), 0); addView(sp) })
            .setPositiveButton("Save") { _, _ ->
                val t = Workers.types[sp.selectedItemPosition]
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) { Workers.setLiveOnly(w.recorderId, t.channels) }
                    if (err != null) { toast(err); return@launch }
                    Workers.workers = Workers.workers.map { if (it.user == w.user) it.copy(type = t.name) else it }
                    build()
                    toast("${w.name} is now ${t.name}. Their app shows the new cameras next time it opens.")
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun newPassword(w: Workers.Worker) {
        AlertDialog.Builder(this).setTitle("New password for ${w.name}?")
            .setMessage("Their phone stops working until they scan the new QR code. Use this if a phone is lost or the worker leaves.")
            .setPositiveButton("Change") { _, _ ->
                lifecycleScope.launch {
                    val pass = Workers.newPassword()
                    val err = withContext(Dispatchers.IO) { Workers.setPassword(w.recorderId, w.user, pass) }
                    if (err != null) { toast(err); return@launch }
                    Prefs.setWorkerPassword(w.user, pass)
                    showQr(w)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun deleteWorker(w: Workers.Worker) {
        AlertDialog.Builder(this).setTitle("Delete ${w.name}?")
            .setMessage("Their login is removed from the recorder; their phone can't watch any camera any more.")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { Workers.deleteOnRecorder(w.recorderId) }
                    if (!ok) toast("The recorder didn't delete the login – removed from the list anyway")
                    Workers.workers = Workers.workers.filter { it.user != w.user }
                    Prefs.setWorkerPassword(w.user, null)
                    build()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun showQr(w: Workers.Worker) {
        val pass = Prefs.workerPassword(w.user)
        if (pass.isEmpty()) { toast("Password unknown – use \"New password\""); return }
        val bmp = qr(Workers.qrText(w, pass)) ?: run { toast("Couldn't make the QR code"); return }
        val img = ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        val typed = Workers.typedCode(w, pass)
        val codeView = TextView(this).apply {
            text = typed ?: "(no typed code for this worker – use New password to make one)"
            textSize = if (typed != null) 20f else 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(getColor(android.R.color.white))
            gravity = android.view.Gravity.CENTER
            setPadding(dp(12), dp(4), dp(12), dp(8))
            setTextIsSelectable(false)
        }
        AlertDialog.Builder(this).setTitle("${w.name} – scan on their phone")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(img, LinearLayout.LayoutParams(-1, -2))
                addView(note("Camera not working on their phone? Type this code instead:").apply { setPadding(dp(18), 0, dp(18), 0) })
                addView(codeView)
                addView(note("On the worker's phone: install HomeCam → \"Worker – scan code\" or \"Worker – type code\".\n" +
                    "Don't share a photo of these codes: they are the worker's login.").apply { setPadding(dp(18), 0, dp(18), 0) })
            })
            .setPositiveButton("Done", null).show()
    }

    private fun qr(text: String): Bitmap? {
        val m = runCatching {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 640, 640, mapOf(EncodeHintType.MARGIN to 2))
        }.getOrNull() ?: return null
        val bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565)
        for (x in 0 until m.width) for (y in 0 until m.height) bmp.setPixel(x, y, if (m[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        return bmp
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
