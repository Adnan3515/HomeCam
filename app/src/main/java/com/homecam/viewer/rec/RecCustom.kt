package com.homecam.viewer.rec

import android.app.DatePickerDialog
import android.content.Intent
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.homecam.viewer.LocalApi
import com.homecam.viewer.ui.AppLock
import com.homecam.viewer.ui.ctrlButton
import com.homecam.viewer.ui.dp
import com.homecam.viewer.ui.field
import com.homecam.viewer.ui.note
import com.homecam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.File
import java.util.Calendar
import java.util.UUID

// ---------------------------------------------------------------------------------------------
// Shared helpers
// ---------------------------------------------------------------------------------------------

private fun RecPageActivity.button(box: LinearLayout, text: String, danger: Boolean = false, onClick: () -> Unit) {
    box.addView(ctrlButton(text) { onClick() }.apply {
        if (danger) setBackgroundColor(0xFFC62828.toInt())
    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(6) })
}

/** Big changes: explain, make the user type a word, then fingerprint (when the phone has one). */
fun RecPageActivity.confirmDanger(title: String, message: String, word: String, go: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message)
        .setPositiveButton("Continue") { _, _ ->
            val input = field("Type $word", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
            AlertDialog.Builder(this).setTitle("Type $word to confirm").setView(input)
                .setPositiveButton("OK") { _, _ ->
                    if (input.text.toString().trim().uppercase() != word) { toast("Cancelled – you didn't type $word"); return@setPositiveButton }
                    if (AppLock.unavailableReason(this) == null) AppLock.prompt(this, title, onSuccess = { go() }, onFail = { toast("Cancelled") })
                    else go()
                }
                .setNegativeButton("Cancel", null).show()
        }
        .setNegativeButton("Cancel", null).show()
}

private fun RecPageActivity.progressDialog(title: String): Triple<AlertDialog, ProgressBar, TextView> {
    val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
    val text = note("Starting…")
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), 0); addView(text); addView(bar) }
    val d = AlertDialog.Builder(this).setTitle(title).setView(box).setCancelable(false).show()
    return Triple(d, bar, text)
}

private fun RecPageActivity.info(title: String, msg: String) =
    AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()

private fun xmlElements(r: LocalApi.IsapiResult, tag: String): List<Element> =
    if (!r.ok) emptyList() else runCatching { Doc.parseXml(r.text.trim().trimStart('﻿')).documentElement.findAll(tag) }.getOrDefault(emptyList())

// ---------------------------------------------------------------------------------------------
// System → Maintenance
// ---------------------------------------------------------------------------------------------

fun RecPageActivity.maintenanceTab(box: LinearLayout) {
    val c = card(box, "Reboot")
    button(c, "Restart the recorder") {
        AlertDialog.Builder(this).setTitle("Restart the recorder?")
            .setMessage("Cameras stop recording for about 2 minutes while it restarts.")
            .setPositiveButton("Restart") { _, _ -> recAction("PUT", "/ISAPI/System/reboot", okMsg = "Restarting… back in about 2 minutes") }
            .setNegativeButton("Cancel", null).show()
    }

    val d = card(box, "Default")
    d.addView(note("Restore: resets all settings except network (IP) settings and user accounts."))
    button(d, "Restore", danger = true) {
        confirmDanger("Restore settings?", "All settings except the IP address and user accounts go back to factory values. " +
            "Camera schedules, motion areas, names etc. are lost. Recordings are kept.", "RESTORE") {
            recAction("PUT", "/ISAPI/System/factoryReset?mode=basic", okMsg = "Restoring… the recorder restarts")
        }
    }
    d.addView(note("Default: resets EVERYTHING to factory settings, including the IP address and passwords. " +
        "The app (and Hik-Connect / EZVIZ) will lose the connection and the recorder must be activated again on its own screen."))
    button(d, "Default (full factory reset)", danger = true) {
        confirmDanger("Full factory reset?", "EVERYTHING is reset, including the IP address, admin password and cloud link. " +
            "You will need a monitor and mouse on the recorder to set it up again. Recordings are kept.", "RESET") {
            recAction("PUT", "/ISAPI/System/factoryReset?mode=full", okMsg = "Factory reset started – set the recorder up again on its own screen")
        }
    }

    val e = card(box, "Export / import settings")
    button(e, "Export device parameters (backup file)") {
        lifecycleScope.launch {
            toast("Reading settings from the recorder…")
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/configurationData", outSize = 32 * 1024 * 1024, timeoutMs = 60000) }
            if (!r.ok || r.body.isEmpty()) { info("Export failed", "The recorder said: ${r.message.ifEmpty { "no data" }}"); return@launch }
            createFile("recorder-settings.bin") { uri ->
                runCatching { contentResolver.openOutputStream(uri)?.use { it.write(r.body) } }
                    .onSuccess { toast("Saved (${r.body.size / 1024} KB). Keep this file safe – it contains your recorder's settings.") }
                    .onFailure { toast("Couldn't save the file") }
            }
        }
    }
    button(e, "Import device parameters", danger = true) {
        pickFile { uri ->
            val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes == null || bytes.isEmpty()) { toast("Couldn't read that file"); return@pickFile }
            confirmDanger("Import settings?", "The recorder's settings are replaced with the ones in this file (${bytes.size / 1024} KB), " +
                "then it restarts. Only use a file exported from THIS recorder model.", "IMPORT") {
                lifecycleScope.launch {
                    val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/System/configurationData", bytes, timeoutMs = 120000) }
                    if (r.ok) info("Imported", "The recorder is restarting with the imported settings.")
                    else info("Import failed", "The recorder said: ${r.message}")
                }
            }
        }
    }

    val u = card(box, "Upgrade firmware from a file")
    u.addView(note("Only use the official firmware file (digicap.dav) for the DS-7632NI-K2 from Hikvision. " +
        "Keep the phone near the router and don't switch off the recorder. Takes 1–10 minutes; the recorder restarts by itself."))
    button(u, "Choose firmware file and upgrade", danger = true) {
        pickFile { uri ->
            confirmDanger("Upgrade firmware?", "A wrong or damaged file can stop the recorder working. " +
                "Cameras don't record during the upgrade.", "UPGRADE") {
                val (dlg, bar, text) = progressDialog("Upgrading firmware")
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) {
                        val f = File(cacheDir, "firmware.dav")
                        runCatching { contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } } }
                            .getOrElse { return@withContext "Couldn't read the firmware file" }
                        try {
                            LocalApi.upgradeFirmware(f.absolutePath) { p -> runOnUiThread { bar.progress = p; text.text = "Sending firmware… $p%" } }
                        } finally { f.delete() }
                    }
                    dlg.dismiss()
                    if (err == null) {
                        withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/System/reboot") }
                        info("Upgrade sent", "The recorder is installing the new firmware and restarting. Wait about 5 minutes before using it.")
                    } else info("Upgrade failed", err)
                }
            }
        }
    }
}

fun RecPageActivity.onlineUpgradeTab(box: LinearLayout) {
    val c = card(box, "Online upgrade")
    val ver = note("Current version: …")
    val st = note("")
    c.addView(ver); c.addView(st)
    lifecycleScope.launch {
        val (d, _) = withContext(Dispatchers.IO) { Doc.load("/ISAPI/System/deviceInfo") }
        val r = (d as? XmlDoc)?.root
        ver.text = "Current version: ${r?.text("firmwareVersion") ?: "?"} ${r?.text("firmwareReleasedDate") ?: ""}"
        val s = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/onlineUpgrade/server") }
        st.text = if (s.ok) "Upgrade server: " + (Regex("<connectStatus>([^<]+)").find(s.text)?.groupValues?.get(1) ?: "ok") else ""
    }
    button(c, "Check for upgrade") {
        lifecycleScope.launch {
            toast("Checking…")
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/onlineUpgrade/version?check=true", timeoutMs = 30000) }
            if (!r.ok) { info("Couldn't check", r.message); return@launch }
            val newVer = Regex("<newVersionAvailable>([^<]+)").find(r.text)?.groupValues?.get(1)
            val name = Regex("<newVersion>([^<]+)").find(r.text)?.groupValues?.get(1)
            val log = Regex("<changelog>([^<]*)").find(r.text)?.groupValues?.get(1)
            if (newVer == "true") {
                AlertDialog.Builder(this@onlineUpgradeTab).setTitle("New version ${name ?: ""}")
                    .setMessage((log ?: "") + "\n\nUpgrade now? The recorder restarts and doesn't record for a few minutes.")
                    .setPositiveButton("Upgrade") { _, _ -> runOnlineUpgrade() }
                    .setNegativeButton("Not now", null).show()
            } else info("Up to date", "This recorder already has the latest firmware.")
        }
    }
    formSection(box, FormSpec("Automatic download", "/ISAPI/System/onlineUpgrade/deviceParameter?format=json"))
}

private fun RecPageActivity.runOnlineUpgrade() {
    val (dlg, bar, text) = progressDialog("Online upgrade")
    lifecycleScope.launch {
        val start = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/System/onlineUpgrade/upgrade") }
        if (!start.ok) { dlg.dismiss(); info("Upgrade failed", start.message); return@launch }
        repeat(600) {
            delay(2000)
            val s = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/onlineUpgrade/status") }
            if (!s.ok) { text.text = "The recorder is restarting…"; delay(3000); dlg.dismiss(); info("Upgrading", "The recorder is installing the update and restarting. Wait about 5 minutes."); return@launch }
            val p = Regex("<percent>(\\d+)").find(s.text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val state = Regex("<status>([^<]+)").find(s.text)?.groupValues?.get(1) ?: ""
            bar.progress = p; text.text = "$state $p%"
            if (state.contains("fail", true)) { dlg.dismiss(); info("Upgrade failed", state); return@launch }
        }
        dlg.dismiss()
    }
}

fun RecPageActivity.logTab(box: LinearLayout) {
    val c = card(box, "Search log")
    val majors = listOf("All", "Alarm", "Exception", "Operation", "Information")
    val sp = Spinner(this).apply { adapter = ArrayAdapter(this@logTab, android.R.layout.simple_spinner_dropdown_item, majors) }
    c.addView(sp)
    val from = Calendar.getInstance(); val to = Calendar.getInstance()
    fun fmt(cal: Calendar) = "%04d-%02d-%02d".format(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
    val fromBtn = ctrlButton("From ${fmt(from)}") { }
    val toBtn = ctrlButton("To ${fmt(to)}") { }
    fromBtn.setOnClickListener { DatePickerDialog(this, { _, y, m, d -> from.set(y, m, d); fromBtn.text = "From ${fmt(from)}" },
        from.get(Calendar.YEAR), from.get(Calendar.MONTH), from.get(Calendar.DAY_OF_MONTH)).show() }
    toBtn.setOnClickListener { DatePickerDialog(this, { _, y, m, d -> to.set(y, m, d); toBtn.text = "To ${fmt(to)}" },
        to.get(Calendar.YEAR), to.get(Calendar.MONTH), to.get(Calendar.DAY_OF_MONTH)).show() }
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(fromBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
        addView(toBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
    })
    val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val lines = ArrayList<String>()
    var pos = 0
    var searchId = ""
    val more = ctrlButton("Load more") { }.apply { visibility = View.GONE }
    fun search(next: Boolean) {
        if (!next) { pos = 0; searchId = UUID.randomUUID().toString(); results.removeAllViews(); lines.clear() }
        val major = majors[sp.selectedItemPosition]
        val meta = if (major == "All") "log.std-cgi.com" else "log.std-cgi.com/$major"
        val body = "<?xml version='1.0' encoding='utf-8'?><CMSearchDescription><searchID>$searchId</searchID><metaId>$meta</metaId>" +
            "<timeSpanList><timeSpan><startTime>${fmt(from)}T00:00:00Z</startTime><endTime>${fmt(to)}T23:59:59Z</endTime></timeSpan></timeSpanList>" +
            "<maxResults>100</maxResults><searchResultPostion>$pos</searchResultPostion></CMSearchDescription>"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("POST", "/ISAPI/ContentMgmt/logSearch", body.toByteArray(), timeoutMs = 30000) }
            if (!r.ok) { info("Search failed", r.message); return@launch }
            val items = xmlElements(r, "searchMatchItem")
            for (it in items) {
                val meta2 = (it.find("metaId")?.textContent ?: "").split("/")
                val line = "${(it.find("StartDateTime")?.textContent ?: "").replace("T", " ").replace("Z", "")}  " +
                    "${meta2.getOrElse(1) { "" }} / ${humanize(meta2.getOrElse(2) { "" })}" +
                    (it.find("localId")?.textContent?.takeIf { v -> v.isNotBlank() && v != "0" }?.let { v -> "  ch $v" } ?: "") +
                    (it.find("userName")?.textContent?.takeIf { v -> v.isNotBlank() }?.let { v -> "  user $v" } ?: "") +
                    (it.find("ipAddress")?.textContent?.takeIf { v -> v.isNotBlank() && v != "0.0.0.0" }?.let { v -> "  $v" } ?: "")
                lines += line
                results.addView(TextView(this@logTab).apply { text = line; setTextColor(0xFFDDDDDD.toInt()); setPadding(0, dp(3), 0, dp(3)) })
            }
            pos += items.size
            val status = Regex("<responseStatusStrg>([^<]+)").find(r.text)?.groupValues?.get(1)
            more.visibility = if (status == "MORE") View.VISIBLE else View.GONE
            if (lines.isEmpty()) results.addView(note("Nothing found."))
        }
    }
    more.setOnClickListener { search(true) }
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(ctrlButton("Search") { search(false) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        addView(ctrlButton("Export txt") {
            if (lines.isEmpty()) { toast("Search first"); return@ctrlButton }
            val f = File(cacheDir, "recorder-log.txt").apply { writeText(lines.joinToString("\n")) }
            val uri = FileProvider.getUriForFile(this@logTab, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export log"))
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
    })
    c.addView(results)
    c.addView(more)
}

// ---------------------------------------------------------------------------------------------
// System → Camera management
// ---------------------------------------------------------------------------------------------

/** Add (id == null) or change a camera. */
fun RecPageActivity.ipCameraEdit(id: String?, newId: Int) {
    lifecycleScope.launch {
        val doc = if (id != null) withContext(Dispatchers.IO) { Doc.load("/ISAPI/ContentMgmt/InputProxy/channels/$id").first as? XmlDoc } else null
        if (id != null && doc == null) { toast("Couldn't read this camera's settings"); return@launch }
        val src = doc?.root?.child("sourceInputPortDescriptor")
        val nameF = field("Camera name", doc?.root?.text("name") ?: "")
        val ip = field("IP camera address", src?.text("ipAddress") ?: "")
        val proto = Spinner(this@ipCameraEdit).apply {
            val opts = listOf("HIKVISION", "ONVIF")
            adapter = ArrayAdapter(this@ipCameraEdit, android.R.layout.simple_spinner_dropdown_item, opts)
            setSelection(opts.indexOf(src?.text("proxyProtocol") ?: "HIKVISION").coerceAtLeast(0))
        }
        val port = field("Management port", src?.text("managePortNo") ?: "8000", InputType.TYPE_CLASS_NUMBER)
        val chn = field("Channel no.", src?.text("srcInputPort") ?: "1", InputType.TYPE_CLASS_NUMBER)
        val user = field("User name", src?.text("userName") ?: "admin")
        val pass = field(if (id != null) "Password (leave empty to keep)" else "Password", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val transfer = Spinner(this@ipCameraEdit).apply {
            val opts = listOf("auto", "tcp", "udp")
            adapter = ArrayAdapter(this@ipCameraEdit, android.R.layout.simple_spinner_dropdown_item, listOf("Auto", "TCP", "UDP"))
            setSelection(opts.indexOf(src?.text("streamType") ?: "auto").coerceAtLeast(0))
        }
        val form = LinearLayout(this@ipCameraEdit).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0)
            addView(nameF); addView(ip); addView(TextView(context).apply { text = "Protocol" }); addView(proto)
            addView(port); addView(chn); addView(user); addView(pass)
            addView(TextView(context).apply { text = "Transfer protocol" }); addView(transfer)
        }
        AlertDialog.Builder(this@ipCameraEdit).setTitle(if (id == null) "Add IP camera" else "Modify D$id")
            .setView(android.widget.ScrollView(this@ipCameraEdit).apply { addView(form) })
            .setPositiveButton("OK") { _, _ ->
                val protoV = proto.selectedItem.toString()
                val transferV = listOf("auto", "tcp", "udp")[transfer.selectedItemPosition]
                if (id != null && doc != null) {
                    val s = doc.root.child("sourceInputPortDescriptor") ?: doc.root.add("sourceInputPortDescriptor")
                    if (nameF.text.isNotBlank()) {
                        val n = doc.root.child("name") ?: doc.doc.createElement("name").also { el ->
                            val after = doc.root.child("id")?.nextSibling
                            if (after != null) doc.root.insertBefore(el, after) else doc.root.appendChild(el)
                        }
                        n.textContent = nameF.text.toString().trim()
                    }
                    s.setText("ipAddress", ip.text.toString().trim())
                    s.setText("proxyProtocol", protoV)
                    s.setText("managePortNo", port.text.toString().trim())
                    s.setText("srcInputPort", chn.text.toString().trim())
                    s.setText("userName", user.text.toString().trim())
                    s.child("streamType")?.textContent = transferV
                    if (pass.text.isNotEmpty()) {
                        val pw = s.child("password") ?: doc.doc.createElement("password").also { el ->
                            val after = s.child("userName")?.nextSibling
                            if (after != null) s.insertBefore(el, after) else s.appendChild(el)
                        }
                        pw.textContent = pass.text.toString()
                    }
                    lifecycleScope.launch {
                        val r = withContext(Dispatchers.IO) { doc.save() }
                        if (r.ok) { toast("Saved"); build(); com.homecam.viewer.Connection.refresh() } else info("Not saved", r.message)
                    }
                } else {
                    if (pass.text.isEmpty() || ip.text.isBlank()) { toast("Enter the IP address and password"); return@setPositiveButton }
                    val x = newCameraXml(newId, ip.text.toString().trim(), protoV, port.text.toString().trim(), chn.text.toString().trim(),
                        user.text.toString().trim(), pass.text.toString(), transferV)
                    recAction("POST", "/ISAPI/ContentMgmt/InputProxy/channels", x, okMsg = "Camera added as D$newId") { build() }
                }
            }
            .setNegativeButton("Cancel", null).show()
    }
}

private fun esc(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

private fun newCameraXml(id: Int, ip: String, proto: String, port: String, ch: String, user: String, pass: String, transfer: String) =
    "<?xml version='1.0' encoding='UTF-8'?><InputProxyChannel><id>$id</id><sourceInputPortDescriptor>" +
        "<proxyProtocol>${esc(proto)}</proxyProtocol><addressingFormatType>ipaddress</addressingFormatType><ipAddress>${esc(ip)}</ipAddress>" +
        "<managePortNo>${esc(port)}</managePortNo><srcInputPort>${esc(ch)}</srcInputPort><userName>${esc(user)}</userName>" +
        "<password>${esc(pass)}</password><streamType>$transfer</streamType></sourceInputPortDescriptor></InputProxyChannel>"

// ---------------------------------------------------------------------------------------------
// Users (recorder users and ONVIF users)
// ---------------------------------------------------------------------------------------------

class UserKind(val listPath: String, val levelTag: String, val levels: List<Pair<String, String>>)

val RECORDER_USERS = UserKind("/ISAPI/Security/users", "userLevel", listOf("Operator" to "Operator", "Viewer" to "Viewer"))
val ONVIF_USERS = UserKind("/ISAPI/Security/ONVIF/users", "userType",
    listOf("administrator" to "Administrator", "operator" to "Operator", "mediaUser" to "Media user"))

fun RecPageActivity.usersTab(box: LinearLayout, kind: UserKind, title: String) {
    val c = card(box, title)
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    c.addView(list)
    val token = pageToken
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", kind.listPath) }
        if (token != pageToken) return@launch
        val users = xmlElements(r, "User")
        if (!r.ok) list.addView(note("Not available (${r.message})."))
        else if (users.isEmpty()) list.addView(note("No users."))
        for (u in users) {
            val id = u.text("id") ?: continue
            val name = u.text("userName") ?: ""
            list.addView(TextView(this@usersTab).apply {
                text = "$id.  $name   —   ${u.text(kind.levelTag) ?: ""}"
                setTextColor(0xFFEEEEEE.toInt()); textSize = 16f
                setPadding(0, dp(10), 0, dp(10))
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener { userMenu(kind, id, name, u.text(kind.levelTag) ?: "") }
            })
        }
        button(c, "Add user") { userEdit(kind, null, "", "", (users.mapNotNull { it.text("id")?.toIntOrNull() }.maxOrNull() ?: 0) + 1) }
    }
}

private fun RecPageActivity.userMenu(kind: UserKind, id: String, name: String, level: String) {
    val isAdmin = kind == RECORDER_USERS && (id == "1" || level.equals("Administrator", true))
    val items = if (isAdmin) arrayOf("Change password") else arrayOf("Modify (password / level)", "Delete")
    AlertDialog.Builder(this).setTitle(name).setItems(items) { _, w ->
        if (w == 0) userEdit(kind, id, name, level, 0)
        else confirmDanger("Delete user $name?", "$name won't be able to log in to the recorder any more, " +
            "from any app or computer.", "DELETE") {
            recAction("DELETE", "${kind.listPath}/$id", okMsg = "User deleted") { build() }
        }
    }.show()
}

private fun RecPageActivity.userEdit(kind: UserKind, id: String?, name: String, level: String, newId: Int) {
    val isAdmin = kind == RECORDER_USERS && (id == "1" || level.equals("Administrator", true))
    val nameF = field("User name", name)
    val pass = field("New password (8–16 characters)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
    val pass2 = field("Confirm password", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
    val lv = Spinner(this).apply {
        adapter = ArrayAdapter(this@userEdit, android.R.layout.simple_spinner_dropdown_item, kind.levels.map { it.second })
        setSelection(kind.levels.indexOfFirst { it.first.equals(level, true) }.coerceAtLeast(0))
    }
    val form = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0)
        addView(nameF); addView(pass); addView(pass2)
        if (!isAdmin) { addView(TextView(context).apply { text = "Level" }); addView(lv) }
    }
    if (id != null) nameF.isEnabled = false
    AlertDialog.Builder(this).setTitle(if (id == null) "Add user" else "Modify $name").setView(form)
        .setPositiveButton("OK") { _, _ ->
            val p = pass.text.toString()
            if (p != pass2.text.toString()) { toast("The passwords don't match"); return@setPositiveButton }
            if (id == null && (p.length < 8 || nameF.text.isBlank())) { toast("Enter a name and a password of at least 8 characters"); return@setPositiveButton }
            val levelV = kind.levels[lv.selectedItemPosition].first
            val x = StringBuilder("<?xml version='1.0' encoding='UTF-8'?><User><id>${id ?: newId}</id><userName>${esc(nameF.text.toString().trim())}</userName>")
            if (p.isNotEmpty()) x.append("<password>${esc(p)}</password>")
            x.append("<${kind.levelTag}>${if (isAdmin) "Administrator" else levelV}</${kind.levelTag}></User>")
            if (id == null) recAction("POST", kind.listPath, x.toString(), okMsg = "User added") { build() }
            else {
                if (isAdmin && p.isNotEmpty()) toast("If this is the account the app uses, update the password in Settings → Recorder afterwards")
                recAction("PUT", "${kind.listPath}/$id", x.toString(), okMsg = "Saved") { build() }
            }
        }
        .setNegativeButton("Cancel", null).show()
}

// ---------------------------------------------------------------------------------------------
// Storage
// ---------------------------------------------------------------------------------------------

fun RecPageActivity.hddTab(box: LinearLayout) {
    val c = card(box, "HDD management")
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    c.addView(list)
    val token = pageToken
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/Storage/hdd") }
        if (token != pageToken) return@launch
        val hdds = xmlElements(r, "hdd")
        if (hdds.isEmpty()) list.addView(note("No hard disks found (${r.message})."))
        for (h in hdds) {
            val id = h.text("id") ?: continue
            val cap = (h.text("capacity")?.toLongOrNull() ?: 0) / 1024.0
            val free = (h.text("freeSpace")?.toLongOrNull() ?: 0) / 1024.0
            list.addView(TextView(this@hddTab).apply {
                text = "HDD $id   %.2f GB   free %.2f GB\n    Status: %s   Property: %s   Type: %s".format(cap, free,
                    h.text("status") ?: "?", h.text("property") ?: "?", h.text("hddType") ?: "?")
                setTextColor(0xFFEEEEEE.toInt())
                setPadding(0, dp(10), 0, dp(10))
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener { hddMenu(id) }
            })
        }
        c.addView(note("Tap a disk to change its property or format it."))
    }
}

private fun RecPageActivity.hddMenu(id: String) {
    AlertDialog.Builder(this).setTitle("HDD $id").setItems(arrayOf("Set property (R/W, read-only, redundancy)", "Format this disk")) { _, w ->
        if (w == 0) {
            val opts = listOf("RW" to "Read / write (normal)", "RO" to "Read-only (protect recordings)", "Redund" to "Redundancy")
            AlertDialog.Builder(this).setTitle("Property").setItems(opts.map { it.second }.toTypedArray()) { _, i ->
                lifecycleScope.launch {
                    val (d, err) = withContext(Dispatchers.IO) { Doc.load("/ISAPI/ContentMgmt/Storage/hdd/$id") }
                    val x = d as? XmlDoc ?: run { toast("Couldn't read the disk: $err"); return@launch }
                    x.root.setText("property", opts[i].first)
                    x.dirty = true
                    val r = withContext(Dispatchers.IO) { x.save() }
                    if (r.ok) { toast("Saved"); build() } else info("Not saved", r.message)
                }
            }.show()
        } else confirmDanger("Format HDD $id?", "ALL recordings on this disk are erased permanently.", "DELETE") {
            val (dlg, bar, text) = progressDialog("Formatting HDD $id")
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/ContentMgmt/Storage/hdd/$id/format", timeoutMs = 60000) }
                if (!r.ok) { dlg.dismiss(); info("Format failed", r.message); return@launch }
                repeat(900) {
                    delay(2000)
                    val s = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/Storage/hdd/$id/formatStatus") }
                    val p = Regex("<percent>(\\d+)").find(s.text)?.groupValues?.get(1)?.toIntOrNull()
                    val done = Regex("<formating>([^<]+)").find(s.text)?.groupValues?.get(1)
                    if (!s.ok || p == null || p >= 100 || done == "false") { dlg.dismiss(); toast("Format finished"); build(); return@launch }
                    bar.progress = p; text.text = "Formatting… $p%"
                }
                dlg.dismiss()
            }
        }
    }.show()
}

fun RecPageActivity.smartTab(box: LinearLayout, hdd: String) {
    formSection(box, FormSpec("S.M.A.R.T. settings", "/ISAPI/ContentMgmt/Storage/hdd/SMARTTest/config"))
    val c = card(box, "Self-test")
    val types = listOf("short" to "Short test", "expanded" to "Expanded test", "conveyance" to "Conveyance test")
    val sp = Spinner(this).apply { adapter = ArrayAdapter(this@smartTab, android.R.layout.simple_spinner_dropdown_item, types.map { it.second }) }
    c.addView(sp)
    button(c, "Start self-test") {
        recAction("PUT", "/ISAPI/ContentMgmt/Storage/hdd/$hdd/SMARTTest/start",
            "<?xml version='1.0' encoding='UTF-8'?><HDDSMARTTest><testType>${types[sp.selectedItemPosition].first}</testType></HDDSMARTTest>",
            okMsg = "Self-test started – refresh in a few minutes") { build() }
    }
    formSection(box, FormSpec("S.M.A.R.T. status (HDD $hdd)", "/ISAPI/ContentMgmt/Storage/hdd/$hdd/SMARTTest/status", readOnly = true))
}

fun RecPageActivity.badSectorTab(box: LinearLayout, hdd: String) {
    val c = card(box, "Bad sector detection (HDD $hdd)")
    val types = listOf("metadata" to "Key area detection", "full" to "Full detection")
    val sp = Spinner(this).apply { adapter = ArrayAdapter(this@badSectorTab, android.R.layout.simple_spinner_dropdown_item, types.map { it.second }) }
    c.addView(sp)
    val base = "/ISAPI/ContentMgmt/Storage/hdd/$hdd/BadSectorsTest"
    button(c, "Start detect") {
        recAction("PUT", "$base/start", "<?xml version='1.0' encoding='UTF-8'?><BadSectorsTest><testType>${types[sp.selectedItemPosition].first}</testType></BadSectorsTest>",
            okMsg = "Detection started") { build() }
    }
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(ctrlButton("Pause") { recAction("PUT", "$base/pause", okMsg = "Paused") { build() } }, LinearLayout.LayoutParams(0, dp(48), 1f))
        addView(ctrlButton("Resume") { recAction("PUT", "$base/resume", okMsg = "Resumed") { build() } }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
        addView(ctrlButton("Cancel") { recAction("PUT", "$base/Stop", okMsg = "Stopped") { build() } }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
    })
    formSection(box, FormSpec("Status", "$base/status", readOnly = true, actions = listOf("Refresh" to { a, _ -> a.build() })))
}

// ---------------------------------------------------------------------------------------------
// Event → Exception
// ---------------------------------------------------------------------------------------------

/** Exception events (disk full, network down, …) as (trigger id, name). */
fun exceptionTriggers(): List<Pair<String, String>> {
    val r = LocalApi.isapiRaw("GET", "/ISAPI/Event/triggers")
    val names = mapOf("diskfull" to "HDD full", "diskerror" to "HDD error", "nicbroken" to "Network disconnected",
        "ipconflict" to "IP conflicted", "illaccess" to "Illegal login", "videomismatch" to "Video signal exception",
        "badvideo" to "Video signal exception", "recordException" to "Recording / capture exception",
        "ipcConflict" to "IP camera IP conflicted", "diskNotExist" to "No HDD", "poePowerException" to "PoE power exception",
        "hddRaidDegrade" to "Array degraded")
    return xmlElements(r, "EventTrigger").filter {
        it.child("videoInputChannelID") == null && it.child("dynVideoInputChannelID") == null && it.child("inputIOPortID") == null &&
            it.child("dynInputIOPortID") == null
    }.mapNotNull {
        val id = it.text("id") ?: return@mapNotNull null
        id to (names[it.text("eventType") ?: ""] ?: names[id] ?: humanize(it.text("eventType") ?: id))
    }
}
