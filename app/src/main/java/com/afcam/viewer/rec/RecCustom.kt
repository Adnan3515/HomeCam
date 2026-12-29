package com.afcam.viewer.rec

import android.content.Intent
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.afcam.viewer.LocalApi
import com.afcam.viewer.R
import com.afcam.viewer.ui.Choice
import com.afcam.viewer.ui.Look
import com.afcam.viewer.ui.button
import com.afcam.viewer.ui.confirm
import com.afcam.viewer.ui.confirmTyped
import com.afcam.viewer.ui.emptyState
import com.afcam.viewer.ui.field
import com.afcam.viewer.ui.iconView
import com.afcam.viewer.ui.inform
import com.afcam.viewer.ui.listRow
import com.afcam.viewer.ui.note
import com.afcam.viewer.ui.row
import com.afcam.viewer.ui.sheet
import com.afcam.viewer.ui.skeleton
import com.afcam.viewer.ui.text
import com.afcam.viewer.ui.toast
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

private const val PASSWORD = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

private fun xmlElements(r: LocalApi.IsapiResult, tag: String): List<Element> =
    if (!r.ok) emptyList() else runCatching { Doc.parseXml(r.text.trim().trimStart('﻿')).documentElement.findAll(tag) }.getOrDefault(emptyList())

private fun RecPageActivity.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

// ---------------------------------------------------------------------------------------------
// System, Maintenance
// ---------------------------------------------------------------------------------------------

fun RecPageActivity.maintenanceTab(box: LinearLayout) {
    val c = card(box, "Reboot")
    c.addView(note("The recorder restarts. Cameras don't record for about 2 minutes."))
    wideButton(c, "Reboot", Look.DANGER_QUIET) { confirmReboot() }

    val e = card(box, "Settings Backup")
    e.addView(note("The backup file contains the recorder's settings and passwords. Keep it private."))
    wideButton(e, "Export Settings") {
        lifecycleScope.launch {
            toast("Reading Settings")
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/configurationData", outSize = 32 * 1024 * 1024, timeoutMs = 60000) }
            if (!r.ok || r.body.isEmpty()) { failed("Export Failed", r); return@launch }
            createFile("recorder-settings.bin") { uri ->
                runCatching { contentResolver.openOutputStream(uri)!!.use { it.write(r.body) } }
                    .onSuccess { toast("Settings Exported") }
                    .onFailure { inform("Export Failed", "The file couldn't be saved on this phone. Choose another folder.") }
            }
        }
    }
    wideButton(e, "Import Settings", Look.DANGER_QUIET) {
        pickFile { uri ->
            val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes == null || bytes.isEmpty()) { inform("File Not Readable", "Choose a settings file exported from this recorder."); return@pickFile }
            confirmTyped("Import Recorder Settings?", "All settings of the recorder are replaced with the ones in this file (${bytes.size / 1024} KB), and the recorder restarts. " +
                "Use only a file exported from this recorder model. This action cannot be undone.", "IMPORT", "Import") {
                lifecycleScope.launch {
                    val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/System/configurationData", bytes, timeoutMs = 120000) }
                    if (r.ok) inform("Settings Imported", "The recorder is restarting with the imported settings.")
                    else failed("Import Failed", r)
                }
            }
        }
    }

    val d = card(box, "Reset")
    d.addView(note("Reset Settings keeps the network settings, users and recordings."))
    wideButton(d, "Reset Settings", Look.DANGER_QUIET) {
        confirmTyped("Reset Recorder Settings?", "All recorder settings except the network settings and users return to factory values: schedules, motion areas, camera names and more. " +
            "Recordings are kept. This action cannot be undone.", "RESET", "Reset") {
            recAction("PUT", "/ISAPI/System/factoryReset?mode=basic", okMsg = "Recorder Resetting")
        }
    }
    d.addView(note("Factory Reset also removes the IP Address, the passwords and the cloud account. AF Cam loses the connection."))
    wideButton(d, "Factory Reset", Look.DANGER_QUIET) {
        confirmTyped("Factory Reset Recorder?", "Every recorder setting is erased, including the IP Address, the admin password and the cloud account. " +
            "You need a monitor and a mouse on the recorder to set it up again. Recordings are kept. This action cannot be undone.", "FACTORY RESET", "Reset") {
            recAction("PUT", "/ISAPI/System/factoryReset?mode=full", okMsg = "Factory Reset Started")
        }
    }
}

fun RecPageActivity.firmwareTab(box: LinearLayout) {
    val c = card(box, "Online Update")
    val ver = text("Checking", R.style.Type_BodyLg)
    c.addView(text("Firmware Version", R.style.Type_BodySm, R.color.ink_muted)); c.addView(ver)
    val token = pageToken
    lifecycleScope.launch {
        val (d, _) = withContext(Dispatchers.IO) { Doc.load("/ISAPI/System/deviceInfo") }
        if (token != pageToken) return@launch
        val r = (d as? XmlDoc)?.root
        ver.text = listOfNotNull(r?.text("firmwareVersion"), r?.text("firmwareReleasedDate")).joinToString(" ").ifEmpty { "Not Available" }
    }
    wideButton(c, "Check For Update", Look.PRIMARY) {
        lifecycleScope.launch {
            toast("Checking For Update")
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/onlineUpgrade/version?check=true", timeoutMs = 30000) }
            if (!r.ok) { failed("Update Check Failed", r); return@launch }
            fun tag(t: String) = Regex("<$t>([^<]*)").find(r.text)?.groupValues?.get(1)?.trim().orEmpty()
            if (tag("newVersionAvailable") != "true") { inform("Firmware Up To Date", "The recorder already has the latest firmware."); return@launch }
            confirmTyped("Update Recorder Firmware?", "Version ${tag("newVersion").ifEmpty { "(not named)" }} is available. ${tag("changelog")}\n\n" +
                "Live View, Playback and recording stop while the recorder updates and restarts. Don't switch it off. An update cannot be undone.", "UPDATE", "Update", "Not Now") { runOnlineUpgrade() }
        }
    }

    formSection(box, FormSpec("Automatic Download", "/ISAPI/System/onlineUpgrade/deviceParameter?format=json"))

    val u = card(box, "Update From File")
    u.addView(note("Use only the official Hikvision firmware file (digicap.dav) for this recorder model. Keep the phone near the router."))
    wideButton(u, "Choose File", Look.DANGER_QUIET) {
        pickFile { uri ->
            confirmTyped("Update Recorder Firmware?", "A wrong or damaged file can stop the recorder from working. Cameras don't record during the update, which takes 1 to 10 minutes. " +
                "Don't switch the recorder off. This action cannot be undone.", "UPDATE", "Update") {
                val progress = Progress(this, "Updating Firmware", "Reading File")
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) {
                        val f = File(cacheDir, "firmware.dav")
                        runCatching { contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } } }
                            .getOrElse { return@withContext "The firmware file couldn't be read." }
                        try {
                            LocalApi.upgradeFirmware(f.absolutePath) { p -> runOnUiThread { progress.set("Sending Firmware · $p%", p) } }
                        } finally { f.delete() }
                    }
                    progress.done()
                    if (err == null) {
                        withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/System/reboot") }
                        inform("Firmware Sent", "The recorder is installing the firmware and restarting. This takes about 5 minutes.")
                    } else inform("Firmware Update Failed", reasonOf(err))
                }
            }
        }
    }
}

private fun RecPageActivity.runOnlineUpgrade() {
    val progress = Progress(this, "Updating Firmware", "Starting Update")
    lifecycleScope.launch {
        val start = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/System/onlineUpgrade/upgrade") }
        if (!start.ok) { progress.done(); failed("Firmware Update Failed", start); return@launch }
        repeat(600) {
            delay(2000)
            val s = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/onlineUpgrade/status") }
            if (!s.ok) {
                progress.done()
                inform("Recorder Restarting", "The recorder stopped answering, as it does while installing firmware. Wait about 5 minutes, then check the Firmware Version.")
                return@launch
            }
            val p = Regex("<percent>(\\d+)").find(s.text)?.groupValues?.get(1)?.toIntOrNull()
            val state = Regex("<status>([^<]+)").find(s.text)?.groupValues?.get(1) ?: ""
            progress.set(humanize(state).ifEmpty { "Updating" } + (p?.let { " · $it%" } ?: ""), p)
            if (state.contains("fail", true)) { progress.done(); inform("Firmware Update Failed", "The recorder reported: ${humanize(state)}. Try again later."); return@launch }
        }
        progress.done()
        inform("Update Still Running", "The recorder hasn't finished yet. Check the Firmware Version in a few minutes.")
    }
}

fun RecPageActivity.logTab(box: LinearLayout) {
    val c = card(box, "Search Logs")
    val majors = listOf("All", "Alarm", "Exception", "Operation", "Information")
    val type = picker("Log Type", listOf("All Logs", "Alarms", "Problems", "User Actions", "Information"))
    c.addView(type)
    val from = Calendar.getInstance(); val to = Calendar.getInstance()
    c.addView(row(dateButton("From", from), dateButton("To", to)))
    fun day(cal: Calendar) = "%04d-%02d-%02d".format(java.util.Locale.US, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
    val results = column()
    val lines = ArrayList<String>()
    var pos = 0
    var searchId = ""
    val more = button("Load More") { }.apply { visibility = View.GONE }
    fun search(next: Boolean) {
        if (from.after(to) && day(from) != day(to)) { inform("Check The Dates", "The From date must be before the To date."); return }
        if (!next) { pos = 0; searchId = UUID.randomUUID().toString(); results.removeAllViews(); lines.clear(); results.addView(skeleton(3)) }
        val major = majors[type.index]
        val meta = if (major == "All") "log.std-cgi.com" else "log.std-cgi.com/$major"
        val body = "<?xml version='1.0' encoding='utf-8'?><CMSearchDescription><searchID>$searchId</searchID><metaId>$meta</metaId>" +
            "<timeSpanList><timeSpan><startTime>${day(from)}T00:00:00Z</startTime><endTime>${day(to)}T23:59:59Z</endTime></timeSpan></timeSpanList>" +
            "<maxResults>100</maxResults><searchResultPostion>$pos</searchResultPostion></CMSearchDescription>"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("POST", "/ISAPI/ContentMgmt/logSearch", body.toByteArray(), timeoutMs = 30000) }
            if (!next) results.removeAllViews()
            if (!r.ok) { failed("Log Search Failed", r); return@launch }
            val items = xmlElements(r, "searchMatchItem")
            for (it in items) {
                val parts = (it.find("metaId")?.textContent ?: "").split("/")
                val title = humanize(parts.getOrElse(2) { parts.getOrElse(1) { "Log Entry" } })
                val at = (it.find("StartDateTime")?.textContent ?: "").replace("T", " ").replace("Z", "")
                fun detail(tag: String, name: String, none: String = "") = it.find(tag)?.textContent?.takeIf { v -> v.isNotBlank() && v != none }?.let { v -> "$name $v" }
                val info = listOfNotNull(at, detail("localId", "Channel", "0"), detail("userName", "User"), detail("ipAddress", "From", "0.0.0.0")).joinToString(" · ")
                lines += "$at\t${parts.getOrElse(1) { "" }}\t$title\t$info"
                results.addView(column().apply {
                    setPadding(0, context.resources.getDimensionPixelSize(R.dimen.space_2), 0, context.resources.getDimensionPixelSize(R.dimen.space_2))
                    addView(text(title, R.style.Type_BodyMd)); addView(text(info, R.style.Type_Caption, R.color.ink_muted))
                })
            }
            pos += items.size
            val status = Regex("<responseStatusStrg>([^<]+)").find(r.text)?.groupValues?.get(1)
            more.visibility = if (status == "MORE") View.VISIBLE else View.GONE
            if (lines.isEmpty()) results.addView(emptyState(R.drawable.ic_calendar, "No Logs Found", "Select another time range or log type."))
        }
    }
    more.setOnClickListener { search(true) }
    c.addView(row(
        button("Search", Look.PRIMARY) { search(false) },
        button("Export") {
            if (lines.isEmpty()) { toast("Search First"); return@button }
            val f = File(cacheDir, "recorder-log.txt").apply { writeText(lines.joinToString("\n")) }
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export Logs"))
        },
    ))
    c.addView(results)
    c.addView(more, LinearLayout.LayoutParams(-1, -2))
}

// ---------------------------------------------------------------------------------------------
// Cameras
// ---------------------------------------------------------------------------------------------

/** Add (id == null) or change a camera. */
fun RecPageActivity.ipCameraEdit(id: String?, newId: Int) {
    lifecycleScope.launch {
        val (loaded, why) = if (id != null) withContext(Dispatchers.IO) { Doc.load("/ISAPI/ContentMgmt/InputProxy/channels/$id") } else null to ""
        val doc = loaded as? XmlDoc
        if (id != null && doc == null) { inform("Camera Settings Not Available", reasonOf(why)); return@launch }
        val src = doc?.root?.child("sourceInputPortDescriptor")
        val protocols = listOf("HIKVISION", "ONVIF")
        val transfers = listOf("auto", "tcp", "udp")
        val nameF = field("Camera Name", doc?.root?.text("name") ?: "")
        val ip = field("IP Address", src?.text("ipAddress") ?: "").apply { example = "Example: 192.168.1.64" }
        val proto = picker("Protocol", listOf("Hikvision", "ONVIF"), protocols.indexOf(src?.text("proxyProtocol") ?: "HIKVISION"))
        val port = field("Port", src?.text("managePortNo") ?: "8000", InputType.TYPE_CLASS_NUMBER)
        val chn = field("Camera Channel", src?.text("srcInputPort") ?: "1", InputType.TYPE_CLASS_NUMBER)
        val user = field("Username", src?.text("userName") ?: "admin")
        val pass = field("Password", "", PASSWORD).apply { if (id != null) example = "Not Changed" }
        val transfer = picker("Transfer", listOf("Automatic", "TCP", "UDP"), transfers.indexOf(src?.text("streamType") ?: "auto"))
        val views = listOfNotNull(nameF.takeIf { id != null }, ip, proto, port, chn, user, pass, transfer)
        formDialog(if (id == null) "Add Camera" else "Edit Camera", if (id == null) "Add" else "Save", *views.toTypedArray()) {
            if (ip.text.isBlank()) { ip.error = "Enter the camera's IP Address."; return@formDialog false }
            if (id == null && pass.text.isEmpty()) { pass.error = "Enter the camera's password."; return@formDialog false }
            val protoV = protocols[proto.index]
            val transferV = transfers[transfer.index]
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
                    if (r.ok) { toast("Changes Saved"); build(); com.afcam.viewer.Connection.refresh() } else failed("Changes Not Saved", r)
                }
            } else {
                val x = newCameraXml(newId, ip.text.toString().trim(), protoV, port.text.toString().trim(), chn.text.toString().trim(),
                    user.text.toString().trim(), pass.text.toString(), transferV)
                recAction("POST", "/ISAPI/ContentMgmt/InputProxy/channels", x, okMsg = "Camera Added") { build() }
            }
            true
        }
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
    listOf("administrator" to "Administrator", "operator" to "Operator", "mediaUser" to "Media User"))

fun RecPageActivity.usersTab(box: LinearLayout, kind: UserKind, title: String) {
    val c = card(box, title)
    if (kind == RECORDER_USERS) c.addView(note("Workers also appear here. Change them in Settings, Workers."))
    val list = column()
    c.addView(list)
    list.addView(skeleton(3))
    val token = pageToken
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", kind.listPath) }
        if (token != pageToken) return@launch
        list.removeAllViews()
        if (!r.ok) { list.addView(unavailable(r.message)); return@launch }
        val users = xmlElements(r, "User")
        if (users.isEmpty()) list.addView(note("No users added."))
        for (u in users) {
            val id = u.text("id") ?: continue
            val name = u.text("userName") ?: ""
            val level = u.text(kind.levelTag) ?: ""
            list.addView(listRow(R.drawable.ic_person, name, humanize(level)) { userMenu(kind, id, name, level) }.apply { setPadding(0, paddingTop, 0, paddingBottom) })
        }
        wideButton(c, "Add User", icon = R.drawable.ic_add) { userEdit(kind, null, "", "", (users.mapNotNull { it.text("id")?.toIntOrNull() }.maxOrNull() ?: 0) + 1) }
    }
}

private fun isAdmin(kind: UserKind, id: String?, level: String) = kind == RECORDER_USERS && (id == "1" || level.equals("Administrator", true))

private fun RecPageActivity.userMenu(kind: UserKind, id: String, name: String, level: String) {
    val admin = isAdmin(kind, id, level)
    sheet(name, listOfNotNull(
        Choice(if (admin) "New Password" else "Edit User", if (admin) R.drawable.ic_key else R.drawable.ic_edit) { userEdit(kind, id, name, level, 0) },
        if (admin) null else Choice("Delete User", R.drawable.ic_delete, danger = true) {
            confirmTyped("Delete $name?", "$name can no longer sign in to the recorder from any app or computer. This action cannot be undone.", "DELETE", "Delete") {
                recAction("DELETE", "${kind.listPath}/$id", okMsg = "User Deleted") { build() }
            }
        },
    ), humanize(level))
}

private fun RecPageActivity.userEdit(kind: UserKind, id: String?, name: String, level: String, newId: Int) {
    val admin = isAdmin(kind, id, level)
    val nameF = field("Username", name).apply { if (id != null) isEnabled = false }
    val pass = field("New Password", "", PASSWORD).apply { example = if (id == null || admin) "8 to 16 characters" else "Not Changed" }
    val pass2 = field("Confirm Password", "", PASSWORD)
    val lv = picker("User Level", kind.levels.map { it.second }, kind.levels.indexOfFirst { it.first.equals(level, true) })
    val warn = note("If AF Cam signs in with this user, also change the password in Settings, Recorder Connection.")
    val views = listOfNotNull(nameF, pass, pass2, lv.takeIf { !admin }, warn.takeIf { admin })
    formDialog(if (id == null) "Add User" else if (admin) "New Password" else "Edit User", if (id == null) "Add" else "Save", *views.toTypedArray()) {
        val p = pass.text.toString()
        if (nameF.text.isBlank()) { nameF.error = "Enter a username."; return@formDialog false }
        if ((id == null || admin || p.isNotEmpty()) && p.length !in 8..16) { pass.error = "Use 8 to 16 characters."; return@formDialog false }
        if (p != pass2.text.toString()) { pass2.error = "The passwords don't match."; return@formDialog false }
        val x = StringBuilder("<?xml version='1.0' encoding='UTF-8'?><User><id>${id ?: newId}</id><userName>${esc(nameF.text.toString().trim())}</userName>")
        if (p.isNotEmpty()) x.append("<password>${esc(p)}</password>")
        x.append("<${kind.levelTag}>${if (admin) "Administrator" else kind.levels[lv.index].first}</${kind.levelTag}></User>")
        if (id == null) recAction("POST", kind.listPath, x.toString(), okMsg = "User Added") { build() }
        else recAction("PUT", "${kind.listPath}/$id", x.toString(), okMsg = "Changes Saved") { build() }
        true
    }
}

// ---------------------------------------------------------------------------------------------
// Storage
// ---------------------------------------------------------------------------------------------

private val HDD_USES = listOf("RW" to "Recording", "RO" to "Read Only", "Redund" to "Backup Copy")

fun RecPageActivity.hddTab(box: LinearLayout) {
    val c = card(box, "Hard Drives")
    val list = column()
    c.addView(list)
    list.addView(skeleton(2))
    val token = pageToken
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/Storage/hdd") }
        if (token != pageToken) return@launch
        list.removeAllViews()
        if (!r.ok) { list.addView(unavailable(r.message)); return@launch }
        val hdds = xmlElements(r, "hdd")
        if (hdds.isEmpty()) list.addView(emptyState(R.drawable.ic_storage, "No Hard Drive Found", "Check that a hard drive is connected in the recorder."))
        for (h in hdds) {
            val id = h.text("id") ?: continue
            fun size(tag: String) = "%.0f GB".format((h.text(tag)?.toLongOrNull() ?: 0) / 1024.0)
            val use = h.text("property").orEmpty()
            val details = listOfNotNull("${size("freeSpace")} free of ${size("capacity")}", "Status: ${optLabel(h.text("status") ?: "Unknown")}",
                use.takeIf { it.isNotEmpty() }?.let { "Use: ${HDD_USES.firstOrNull { u -> u.first == it }?.second ?: humanize(it)}" }).joinToString("\n")
            list.addView(listRow(R.drawable.ic_storage, "Hard Drive $id", details) { hddMenu(id, use) }.apply { setPadding(0, paddingTop, 0, paddingBottom) })
        }
    }
}

private fun RecPageActivity.hddMenu(id: String, use: String) = sheet("Hard Drive $id", listOf(
    Choice("Drive Use", R.drawable.ic_settings, HDD_USES.firstOrNull { it.first == use }?.second) {
        val subs = listOf("New recordings are saved here", "Existing recordings are protected; nothing new is saved", "Holds a second copy of recordings")
        sheet("Drive Use", HDD_USES.mapIndexed { i, (key, name) -> Choice(name, sub = subs[i], on = key == use) {
            lifecycleScope.launch {
                val (d, err) = withContext(Dispatchers.IO) { Doc.load("/ISAPI/ContentMgmt/Storage/hdd/$id") }
                val x = d as? XmlDoc ?: run { inform("Drive Use Not Changed", reasonOf(err)); return@launch }
                x.root.setText("property", key)
                x.dirty = true
                val r = withContext(Dispatchers.IO) { x.save() }
                if (r.ok) { toast("Changes Saved"); build() } else failed("Drive Use Not Changed", r)
            }
        } })
    },
    Choice("Format Disk", R.drawable.ic_delete, "Erases all recordings on it", danger = true) {
        confirmTyped("Format Recorder Disk?", "This will erase all recordings of every camera on Hard Drive $id. This action cannot be undone.", "FORMAT", "Format") { formatDisk(id) }
    },
))

private fun RecPageActivity.formatDisk(id: String) {
    val progress = Progress(this, "Formatting Hard Drive $id", "Starting Format")
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/ContentMgmt/Storage/hdd/$id/format", timeoutMs = 60000) }
        if (!r.ok) { progress.done(); failed("Format Failed", r); return@launch }
        var silent = 0
        repeat(900) {
            delay(2000)
            val s = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/Storage/hdd/$id/formatStatus") }
            val p = Regex("<percent>(\\d+)").find(s.text)?.groupValues?.get(1)?.toIntOrNull()
            val running = Regex("<formating>([^<]+)").find(s.text)?.groupValues?.get(1)
            if (s.ok && ((p ?: 0) >= 100 || running == "false")) { progress.done(); toast("Disk Formatted"); build(); return@launch }
            silent = if (s.ok && p != null) 0 else silent + 1
            // Without an answer we don't know whether it finished, so say that instead of "finished".
            if (silent >= 5) {
                progress.done()
                inform("Format Not Confirmed", "The recorder accepted the format but doesn't report its progress. Check the Status of the Hard Drive in a few minutes.") { build() }
                return@launch
            }
            if (p != null) progress.set("Formatting · $p%", p)
        }
        progress.done()
        inform("Format Still Running", "The recorder hasn't finished yet. Check the Status of the Hard Drive later.")
    }
}

fun RecPageActivity.smartTab(box: LinearLayout, hdd: String) {
    formSection(box, FormSpec("Drive Status", "/ISAPI/ContentMgmt/Storage/hdd/$hdd/SMARTTest/status", readOnly = true))
    val c = card(box, "Drive Test")
    val types = listOf("short" to "Short Test", "expanded" to "Full Test", "conveyance" to "Transport Test")
    val type = picker("Test Type", types.map { it.second })
    c.addView(type)
    wideButton(c, "Start Test") {
        recAction("PUT", "/ISAPI/ContentMgmt/Storage/hdd/$hdd/SMARTTest/start",
            "<?xml version='1.0' encoding='UTF-8'?><HDDSMARTTest><testType>${types[type.index].first}</testType></HDDSMARTTest>",
            okMsg = "Drive Test Started") { build() }
    }
    formSection(box, FormSpec("Drive Health Settings", "/ISAPI/ContentMgmt/Storage/hdd/SMARTTest/config"))
}

fun RecPageActivity.badSectorTab(box: LinearLayout, hdd: String) {
    val c = card(box, "Bad Sector Scan")
    val types = listOf("metadata" to "Key Areas", "full" to "Whole Drive")
    val type = picker("Scan Type", types.map { it.second })
    c.addView(type)
    val base = "/ISAPI/ContentMgmt/Storage/hdd/$hdd/BadSectorsTest"
    wideButton(c, "Start Scan", Look.PRIMARY) {
        recAction("PUT", "$base/start", "<?xml version='1.0' encoding='UTF-8'?><BadSectorsTest><testType>${types[type.index].first}</testType></BadSectorsTest>",
            okMsg = "Scan Started") { build() }
    }
    c.addView(row(
        button("Pause") { recAction("PUT", "$base/pause", okMsg = "Scan Paused") { build() } },
        button("Resume") { recAction("PUT", "$base/resume", okMsg = "Scan Resumed") { build() } },
        button("Stop") { recAction("PUT", "$base/Stop", okMsg = "Scan Stopped") { build() } },
    ))
    formSection(box, FormSpec("Scan Status", "$base/status", readOnly = true, actions = listOf("Reload" to { a, _ -> a.build() })))
}

// ---------------------------------------------------------------------------------------------
// Events, Recorder Problems
// ---------------------------------------------------------------------------------------------

/** Recorder problems (disk full, network down, …) as (trigger id, name). */
fun exceptionTriggers(): List<Pair<String, String>> {
    val r = LocalApi.isapiRaw("GET", "/ISAPI/Event/triggers")
    val names = mapOf("diskfull" to "Hard Drive Full", "diskerror" to "Hard Drive Error", "nicbroken" to "Network Disconnected",
        "ipconflict" to "IP Address Conflict", "illaccess" to "Failed Sign In", "videomismatch" to "Video Signal Problem",
        "badvideo" to "Video Signal Problem", "recordException" to "Recording Problem",
        "ipcConflict" to "Camera IP Address Conflict", "diskNotExist" to "No Hard Drive", "poePowerException" to "PoE Power Problem",
        "hddRaidDegrade" to "Drive Group Degraded")
    return xmlElements(r, "EventTrigger").filter {
        it.child("videoInputChannelID") == null && it.child("dynVideoInputChannelID") == null && it.child("inputIOPortID") == null &&
            it.child("dynInputIOPortID") == null
    }.mapNotNull {
        val id = it.text("id") ?: return@mapNotNull null
        id to (names[it.text("eventType") ?: ""] ?: names[id] ?: humanize(it.text("eventType") ?: id))
    }
}
