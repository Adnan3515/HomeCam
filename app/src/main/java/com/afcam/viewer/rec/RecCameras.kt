package com.afcam.viewer.rec

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.Prefs
import com.afcam.viewer.R
import com.afcam.viewer.ui.AppLock
import com.afcam.viewer.ui.Choice
import com.afcam.viewer.ui.LiveActivity
import com.afcam.viewer.ui.Look
import com.afcam.viewer.ui.Tone
import com.afcam.viewer.ui.button
import com.afcam.viewer.ui.chip
import com.afcam.viewer.ui.confirm
import com.afcam.viewer.ui.confirmTyped
import com.afcam.viewer.ui.dp
import com.afcam.viewer.ui.emptyState
import com.afcam.viewer.ui.field
import com.afcam.viewer.ui.iconButton
import com.afcam.viewer.ui.inform
import com.afcam.viewer.ui.note
import com.afcam.viewer.ui.ripple
import com.afcam.viewer.ui.row
import com.afcam.viewer.ui.sheet
import com.afcam.viewer.ui.skeleton
import com.afcam.viewer.ui.text
import com.afcam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.File

/** One camera on the recorder, as listed on the IP Cameras page. */
class CamRow(
    val id: String, val name: String, val ip: String, val port: Int, val protocol: String, val user: String,
    val online: Boolean, val status: String, val security: String, val model: String, val serial: String, val firmware: String,
) {
    val notActivated get() = security.contains("activ", true) && !security.contains("strong", true) &&
        !security.contains("weak", true) && !security.contains("risk", true)
}

private fun anyTag(e: Element?, part: String): String? {
    if (e == null) return null
    if (e.tagName.contains(part, true) && e.childElements().isEmpty()) return e.textContent.trim().takeIf { it.isNotEmpty() }
    for (c in e.childElements()) anyTag(c, part)?.let { return it }
    return null
}

private fun parse(r: LocalApi.IsapiResult): Element? =
    if (!r.ok) null else runCatching { Doc.parseXml(r.text.trim().trimStart('﻿')).documentElement }.getOrNull()

private fun loadCamRows(): Pair<List<CamRow>, String> {
    val chs = LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/InputProxy/channels")
    val sts = LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/InputProxy/channels/status")
    val root = parse(chs) ?: return emptyList<CamRow>() to chs.message
    val status = parse(sts)?.findAll("InputProxyChannelStatus")?.associateBy { it.text("id") ?: "" } ?: emptyMap()
    val rows = root.findAll("InputProxyChannel").mapNotNull { ch ->
        val id = ch.text("id") ?: return@mapNotNull null
        val src = ch.child("sourceInputPortDescriptor")
        val st = status[id]
        val online = st?.text("online") == "true"
        val detect = st?.text("chanDetectResult")
        val sec = anyTag(st, "PasswordStatus") ?: anyTag(ch, "PasswordStatus") ?: ""
        CamRow(id, ch.text("name")?.ifBlank { null } ?: "Camera $id", src?.text("ipAddress") ?: src?.text("hostName") ?: "",
            src?.text("managePortNo")?.toIntOrNull() ?: 8000, src?.text("proxyProtocol") ?: "", src?.text("userName") ?: "admin",
            online, if (online) "Online" else "Offline" + (detect?.let { " · ${humanize(it)}" } ?: ""), humanize(sec),
            anyTag(st, "model") ?: anyTag(ch, "model") ?: "", anyTag(st, "serialNumber") ?: anyTag(ch, "serialNumber") ?: "",
            anyTag(st, "firmwareVersion") ?: anyTag(ch, "firmwareVersion") ?: "")
    }
    return rows to ""
}

// ---------------------------------------------------------------------------------------------

private const val PASSWORD = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

private fun count(n: Int) = if (n == 1) "1 Camera" else "$n Cameras"

/** "These cameras didn't accept the change", with the names, in a dialog that stays until it's read. */
private fun RecPageActivity.result(bad: List<String>, ok: String, failed: String) =
    if (bad.isEmpty()) toast(ok) else inform(failed, "The change didn't work for:\n" + bad.joinToString("\n")).let { }

/** A line with a checkbox, a name, details and a status label. */
private fun RecPageActivity.cameraLine(name: String, status: String, tone: Tone, details: String, onPick: (Boolean) -> Unit, open: (() -> Unit)?) =
    LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(check("", false, onPick).apply { contentDescription = "Select $name" }, LinearLayout.LayoutParams(dp(48), -2))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            addView(text(name, R.style.Type_BodyLg))
            addView(text(details, R.style.Type_Caption, R.color.ink_muted))
            if (status.isNotEmpty()) addView(chip(status, tone, if (tone == Tone.DANGER) R.drawable.ic_offline else if (tone == Tone.WARNING) R.drawable.ic_warning else R.drawable.ic_check),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
            if (open != null) { ripple(); setOnClickListener { open() } }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (open != null) addView(iconButton(R.drawable.ic_more, "Actions For $name") { open() })
    }

fun RecPageActivity.ipCameraTab(box: LinearLayout) {
    val c = card(box, "Added Cameras")
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val selected = LinkedHashSet<String>()
    var rows: List<CamRow> = emptyList()
    fun picked() = rows.filter { it.id in selected }
    fun some(go: (List<CamRow>) -> Unit) { val p = picked(); if (p.isEmpty()) inform("No Camera Selected", "Select one or more cameras in the list first.") else go(p) }

    c.addView(note("Select cameras to change several at once, or open one camera's actions."))
    c.addView(row(
        button("Add") { ipCameraEdit(null, 0) },
        button("Remove", Look.DANGER_QUIET) { some { removeCameras(it) } },
        button("More") {
            val targets = picked().ifEmpty { rows }
            val who = if (picked().isEmpty()) "For all cameras" else "For ${count(targets.size)}"
            sheet("Camera Tools", listOf(
                Choice("Video Encoding", R.drawable.ic_live, "H.265 or H.264") { h265Switch(targets) },
                Choice("Connection Login", R.drawable.ic_key, "What the recorder uses to sign in to the cameras") { batchConfig(targets) },
                Choice("Activate Cameras", R.drawable.ic_check) { activateCameras(targets.filter { it.notActivated }.ifEmpty { targets }) },
                Choice("Swap Channels", R.drawable.ic_arrange, "Exchange the positions of two cameras") { sortChannel(rows) },
                Choice("Show Passwords", R.drawable.ic_show) { showPasswords(rows) },
                Choice("Activation Password", R.drawable.ic_lock, "For new cameras") { RecPageActivity.open(this, "System", "Security", "Camera Activation") },
                Choice("Export List", R.drawable.ic_up) { exportCameraList() },
                Choice("Import List", R.drawable.ic_down) { importCameraList() },
                Choice("Update Firmware", R.drawable.ic_update, "Only for selected cameras") { some { upgradeCameras(it) } },
            ), who)
        },
    ))
    c.addView(list)
    list.addView(skeleton())

    val token = pageToken
    lifecycleScope.launch {
        val (r, err) = withContext(Dispatchers.IO) { loadCamRows() }
        if (token != pageToken) return@launch
        rows = r
        list.removeAllViews()
        if (r.isEmpty()) list.addView(if (err.isEmpty()) emptyState(R.drawable.ic_live, "No Cameras Added", "Add a camera here, or select one found on the network below.") else unavailable(err))
        for (cam in r) {
            val details = listOf("Channel ${cam.id}", "${cam.ip}:${cam.port}", cam.model, cam.firmware).filter { it.isNotBlank() }.joinToString(" · ")
            val weak = cam.security.contains("weak", true) || cam.security.contains("risk", true)
            val status = when { !cam.online -> cam.status; cam.notActivated -> "Not Activated"; weak -> "Weak Password"; else -> "Online" }
            list.addView(cameraLine(cam.name, status, when { !cam.online -> Tone.DANGER; cam.notActivated || weak -> Tone.WARNING; else -> Tone.SUCCESS }, details,
                { on -> if (on) selected += cam.id else selected -= cam.id }) { cameraMenu(cam) })
        }
    }

    onlineDeviceList(box) { rows }
}

private fun RecPageActivity.removeCameras(p: List<CamRow>) =
    confirmTyped("Remove ${if (p.size == 1) p[0].name else count(p.size)} From Recorder?", (if (p.size > 1) p.joinToString("\n") { it.name } + "\n\n" else "") +
        "The recorder stops recording ${if (p.size == 1) "this camera" else "these cameras"}, and every app loses ${if (p.size == 1) "it" else "them"}. Existing recordings stay until they are overwritten.",
        "REMOVE", "Remove") {
        lifecycleScope.launch {
            val bad = withContext(Dispatchers.IO) { p.filter { !LocalApi.isapiRaw("DELETE", "/ISAPI/ContentMgmt/InputProxy/channels/${it.id}").ok } }
            result(bad.map { it.name }, if (p.size == 1) "Camera Removed" else "Cameras Removed", "Some Cameras Not Removed"); build(); Connection.refresh()
        }
    }

private fun RecPageActivity.cameraMenu(cam: CamRow) = sheet(cam.name, listOf(
    Choice("Open Live View", R.drawable.ic_live) {
        val c = Connection.cameras.value.firstOrNull { it.hasLocal && LocalApi.isapiId(it.localChannel).toString() == cam.id }
        if (c == null) inform("Video Unavailable", "This camera isn't connected to AF Cam yet. Reload Home and try again.") else startActivity(LiveActivity.intent(this, c))
    },
    Choice("Edit Camera", R.drawable.ic_edit, "Name, address and login on the recorder") { ipCameraEdit(cam.id, 0) },
    Choice("Camera Network", R.drawable.ic_network, "The camera's own IP Address") { withCameraLogin(cam) { u, p -> changeCameraIp(cam, u, p) } },
    Choice("Camera Password", R.drawable.ic_key, "The camera's own password") { withCameraLogin(cam) { u, p -> changeCameraPassword(cam, u, p) } },
    Choice("Activate Camera", R.drawable.ic_check) { activateCameras(listOf(cam)) },
    Choice("Update Firmware", R.drawable.ic_update) { upgradeCameras(listOf(cam)) },
    Choice("Remove From Recorder", R.drawable.ic_delete, danger = true) { removeCameras(listOf(cam)) },
), listOf("Channel ${cam.id}", if (cam.protocol == "HIKVISION") "Hikvision" else cam.protocol, cam.serial).filter { it.isNotBlank() }.joinToString(" · "))

/**
 * Asks for a camera's own login (empty password = try the one saved in the app, then the recorder's),
 * checks it with the camera, and calls [then] with a working (user, password).
 */
private fun RecPageActivity.withCameraLogin(cam: CamRow, then: (String, String) -> Unit) {
    val user = field("Camera Username", cam.user.ifEmpty { "admin" })
    val pass = field("Camera Password", "", PASSWORD)
    formDialog("Sign In To ${cam.name}", "Sign In", user, pass, note("Leave the password empty to use the saved camera password or the recorder's password.")) {
        val u = user.text.toString().trim()
        if (u.isEmpty()) { user.error = "Enter the camera's username."; return@formDialog false }
        val typed = pass.text.toString()
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val tries = if (typed.isNotEmpty()) listOf(typed) else listOf(Prefs.cameraPassword(cam.ip), Prefs.localPassword).filter { it.isNotEmpty() }.distinct()
                var err = "No saved password. Enter the camera's password."
                for (p in tries.take(2)) {
                    val e = LocalApi.checkCameraLogin(cam.ip, cam.port, u, p)
                    if (e == null) return@withContext Triple(true, p, "")
                    err = e
                }
                Triple(false, "", err)
            }
            if (ok.first) { Prefs.setCameraPassword(cam.ip, ok.second); then(u, ok.second) }
            else inform("Camera Sign In Failed", reasonOf(ok.third))
        }
        true
    }
}

private fun isIp(s: String) = Regex("(25[0-5]|2[0-4]\\d|1?\\d?\\d)(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}").matches(s)

private fun RecPageActivity.changeCameraIp(cam: CamRow, user: String, pass: String) {
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.cameraIsapi(cam.ip, cam.port, user, pass, "GET", "/ISAPI/System/Network/interfaces/1") }
        val root = parse(r) ?: run { failed("Camera Network Not Available", r); return@launch }
        val ipEl = root.find("IPAddress")
        val ip = field("IP Address", ipEl?.text("ipAddress") ?: cam.ip)
        val mask = field("Subnet Mask", ipEl?.text("subnetMask") ?: "255.255.255.0")
        val gw = field("Gateway", ipEl?.find("DefaultGateway")?.text("ipAddress") ?: "")
        val port = field("Port", cam.port.toString(), InputType.TYPE_CLASS_NUMBER)
        formDialog("Camera Network", "Change", ip, mask, gw, port) {
            val newIp = ip.text.toString().trim()
            if (!isIp(newIp)) { ip.error = "Enter a valid IP Address, for example 192.168.1.64."; return@formDialog false }
            confirm("Change Camera IP Address?", "${cam.name} changes from ${cam.ip} to $newIp, and the recorder connects to the new address. Its video stops for about a minute. " +
                "Make sure no other device uses $newIp.", "Change") {
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) {
                        if (newIp != cam.ip || mask.text.toString() != (ipEl?.text("subnetMask") ?: "")) {
                            val a = root.find("IPAddress") ?: return@withContext "The camera's answer couldn't be read."
                            a.setText("ipAddress", newIp); a.setText("subnetMask", mask.text.toString().trim())
                            if (gw.text.isNotBlank()) (a.find("DefaultGateway") ?: a.add("DefaultGateway")).setText("ipAddress", gw.text.toString().trim())
                            a.child("addressingType")?.textContent = "static"
                            val x = XmlDoc("/ISAPI/System/Network/interfaces/1", root.ownerDocument)
                            val put = LocalApi.cameraIsapi(cam.ip, cam.port, user, pass, "PUT", "/ISAPI/System/Network/interfaces/1", String(x.serialize()))
                            if (!put.ok) return@withContext reasonOf(put.message)
                            Prefs.setCameraPassword(newIp, pass)
                        }
                        updateRecorderEntry(cam.id, cam.name) { s ->
                            s.setText("ipAddress", newIp); s.setText("managePortNo", port.text.toString().trim())
                            setPassword(s, pass)
                        }
                    }
                    if (err == null) { toast("Camera Network Changed"); build() } else inform("Camera Network Not Changed", err)
                }
            }
            true
        }
    }
}

private fun setPassword(s: Element, pass: String) {
    val pw = s.child("password") ?: s.ownerDocument.createElement("password").also { el ->
        val after = s.child("userName")?.nextSibling
        if (after != null) s.insertBefore(el, after) else s.appendChild(el)
    }
    pw.textContent = pass
}

/** Changes the recorder's entry for a camera. Null on success, else the reason. */
private fun updateRecorderEntry(id: String, name: String?, edit: (Element) -> Unit): String? {
    val (d, err) = Doc.load("/ISAPI/ContentMgmt/InputProxy/channels/$id")
    val x = d as? XmlDoc ?: return reasonOf(err)
    val s = x.root.child("sourceInputPortDescriptor") ?: return "The recorder's answer couldn't be read."
    // Always send the name back: without it the recorder resets it to "IPCamera 0x".
    val keep = name?.takeIf { it.isNotBlank() && it != "Camera $id" } ?: x.root.text("name")
    if (!keep.isNullOrBlank()) {
        val n = x.root.child("name") ?: x.doc.createElement("name").also { el ->
            val after = x.root.child("id")?.nextSibling
            if (after != null) x.root.insertBefore(el, after) else x.root.appendChild(el)
        }
        n.textContent = keep
    }
    edit(s)
    x.dirty = true
    val r = x.save()
    return if (r.ok) null else reasonOf(r.message)
}

private fun RecPageActivity.changeCameraPassword(cam: CamRow, user: String, current: String) {
    val p1 = field("New Password", "", PASSWORD).apply { example = "8 to 16 characters" }
    val p2 = field("Confirm Password", "", PASSWORD)
    formDialog("Camera Password", "Save", note("${cam.name}: use at least two kinds of characters. The recorder is updated with the new password too."), p1, p2) {
        val np = p1.text.toString()
        if (np.length !in 8..16) { p1.error = "Use 8 to 16 characters."; return@formDialog false }
        if (np != p2.text.toString()) { p2.error = "The passwords don't match."; return@formDialog false }
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                val users = parse(LocalApi.cameraIsapi(cam.ip, cam.port, user, current, "GET", "/ISAPI/Security/users"))
                val uid = users?.findAll("User")?.firstOrNull { it.text("userName") == user }?.text("id") ?: "1"
                fun body(withLogin: Boolean) = "<?xml version='1.0' encoding='UTF-8'?><User><id>$uid</id><userName>${xesc(user)}</userName>" +
                    "<password>${xesc(np)}</password>" + (if (withLogin) "<loginPassword>${xesc(current)}</loginPassword>" else "") + "</User>"
                var r = LocalApi.cameraIsapi(cam.ip, cam.port, user, current, "PUT", "/ISAPI/Security/users/$uid", body(true))
                if (!r.ok) r = LocalApi.cameraIsapi(cam.ip, cam.port, user, current, "PUT", "/ISAPI/Security/users/$uid", body(false))
                if (!r.ok) return@withContext "The camera's password was not changed. " + reasonOf(r.message)
                Prefs.setCameraPassword(cam.ip, np)
                updateRecorderEntry(cam.id, cam.name) { s -> s.setText("userName", user); setPassword(s, np) }
                    ?.let { "The camera has the new password, but the recorder doesn't yet. $it Use Edit Camera to enter the new password." }
            }
            if (err == null) { toast("Camera Password Changed"); build() } else inform("Camera Password", err)
        }
        true
    }
}

private fun xesc(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

private fun RecPageActivity.showPasswords(rows: List<CamRow>) {
    val show = {
        val lines = rows.joinToString("\n") { r -> "${r.name}: " + Prefs.cameraPassword(r.ip).ifEmpty { "Not Saved" } }
        inform("Camera Passwords", "$lines\n\nThe recorder doesn't share camera passwords, so only passwords entered in AF Cam appear here.")
    }
    if (AppLock.unavailableReason(this) == null) AppLock.prompt(this, "Show Camera Passwords", onSuccess = { show() }) else show()
}

private fun RecPageActivity.pickCameras(title: String, action: String, rows: List<CamRow>, then: (List<CamRow>) -> Unit) {
    if (rows.isEmpty()) { inform("No Cameras Found", "Add a camera first."); return }
    val on = BooleanArray(rows.size) { true }
    val none = text("Select at least one camera.", R.style.Type_BodySm, R.color.danger).apply { visibility = View.GONE }
    formDialog(title, action, *rows.mapIndexed { i, r -> check(r.name, true) { on[i] = it; none.visibility = View.GONE } }.toTypedArray(), none) {
        val list = rows.filterIndexed { i, _ -> on[i] }
        if (list.isEmpty()) none.visibility = View.VISIBLE else then(list)
        list.isNotEmpty()
    }
}

private fun RecPageActivity.h265Switch(rows: List<CamRow>) {
    fun use(codec: String) = pickCameras("Use $codec", "Change", rows) { cams ->
        lifecycleScope.launch {
            val bad = withContext(Dispatchers.IO) {
                cams.filter { cam ->
                    val (d, _) = Doc.load("/ISAPI/ContentMgmt/StreamingProxy/channels/${cam.id}01")
                    val leaf = d?.leaves()?.firstOrNull { it.name == "videoCodecType" } ?: return@filter true
                    d.change(leaf, codec); !d.save().ok
                }
            }
            result(bad.map { it.name }, "Video Encoding Changed", "Some Cameras Not Changed")
        }
    }
    sheet("Video Encoding", listOf(
        Choice("H.265", sub = "Smaller recordings, more days of storage") { use("H.265") },
        Choice("H.264", sub = "Works with older devices") { use("H.264") },
    ), "For the main stream, which the recorder saves.")
}

private fun RecPageActivity.upgradeCameras(rows: List<CamRow>) = pickFile { uri ->
    val models = rows.map { it.model }.filter { it.isNotBlank() }.distinct().joinToString()
    confirmTyped("Update Camera Firmware?", "The file is installed on:\n${rows.joinToString("\n") { it.name }}\n\nUse only the official firmware file for ${models.ifEmpty { "these camera models" }}. " +
        "A wrong file can stop a camera from working. This action cannot be undone.", "UPDATE", "Update") {
        withCameraLogin(rows[0]) { user, pass ->
            val progress = Progress(this, "Updating Cameras", "Reading File")
            lifecycleScope.launch {
                val results = withContext(Dispatchers.IO) {
                    val f = File(cacheDir, "camera-firmware.dav")
                    runCatching { contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } } }
                        .onFailure { return@withContext listOf("The firmware file couldn't be read.") }
                    try {
                        rows.map { cam ->
                            val p = Prefs.cameraPassword(cam.ip).ifEmpty { pass }
                            val e = LocalApi.upgradeCamera(cam.ip, cam.port, user, p, f.absolutePath) { pr ->
                                runOnUiThread { progress.set("${cam.name} · $pr%", pr) }
                            }
                            "${cam.name}: ${e?.let { reasonOf(it) } ?: "Updated, restarting"}"
                        }
                    } finally { f.delete() }
                }
                progress.done()
                inform("Camera Firmware", results.joinToString("\n"))
            }
        }
    }
}

private fun RecPageActivity.exportCameraList() {
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/InputProxy/ipcConfig", outSize = 8 * 1024 * 1024, timeoutMs = 30000) }
        if (!r.ok || r.body.isEmpty()) { failed("Export Failed", r); return@launch }
        createFile("ip-cameras.xls") { uri ->
            runCatching { contentResolver.openOutputStream(uri)!!.use { it.write(r.body) } }
                .onSuccess { toast("Camera List Exported") }
                .onFailure { inform("Export Failed", "The file couldn't be saved on this phone. Choose another folder.") }
        }
    }
}

private fun RecPageActivity.importCameraList() {
    pickFile { uri ->
        val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        if (bytes == null || bytes.isEmpty()) { inform("File Not Readable", "Choose a camera list exported from this recorder."); return@pickFile }
        confirmTyped("Import Camera List?", "The recorder's list of cameras is replaced with the one in this file. Cameras that aren't in the file stop recording. This action cannot be undone.", "IMPORT", "Import") {
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/ContentMgmt/InputProxy/ipcConfig", bytes, timeoutMs = 60000) }
                if (r.ok) { toast("Camera List Imported"); build(); Connection.refresh() } else failed("Import Failed", r)
            }
        }
    }
}

private fun RecPageActivity.batchConfig(rows: List<CamRow>) = pickCameras("Connection Login", "Next", rows) { cams ->
    val user = field("Username", "").apply { example = "Not Changed" }
    val pass = field("Password", "", PASSWORD).apply { example = "Not Changed" }
    val tr = picker("Transfer", listOf("Not Changed", "Automatic", "TCP", "UDP"))
    formDialog("Login For ${count(cams.size)}", "Save",
        note("This is the login the recorder uses for these cameras. It doesn't change the cameras' own passwords."), user, pass, tr) {
        lifecycleScope.launch {
            val bad = withContext(Dispatchers.IO) {
                cams.filter { cam ->
                    updateRecorderEntry(cam.id, cam.name) { s ->
                        if (user.text.isNotBlank()) s.setText("userName", user.text.toString().trim())
                        if (pass.text.isNotEmpty()) setPassword(s, pass.text.toString())
                        if (tr.index > 0) s.setText("streamType", listOf("", "auto", "tcp", "udp")[tr.index])
                    } != null
                }
            }
            result(bad.map { it.name }, "Changes Saved", "Some Cameras Not Changed"); build()
        }
        true
    }
}

private fun RecPageActivity.activateCameras(rows: List<CamRow>) = pickCameras("Activate Cameras", "Next", rows) { cams ->
    fun go(mode: String, pw: String? = null) = lifecycleScope.launch {
        val bad = withContext(Dispatchers.IO) {
            cams.filter { cam ->
                val x = "<?xml version='1.0' encoding='UTF-8'?><VideoSourceActivation><userName>admin</userName>" +
                    "<passwordType>$mode</passwordType>" + (if (pw != null) "<password>${xesc(pw)}</password>" else "") +
                    "<ActivationDevice><mode>channel</mode><channel><dynVideoInputChannelID>${cam.id}</dynVideoInputChannelID></channel></ActivationDevice></VideoSourceActivation>"
                !LocalApi.isapiRaw("PUT", "/ISAPI/ContentMgmt/InputProxy/channels/activate", x.toByteArray()).ok
            }
        }
        result(bad.map { it.name }, "Activation Sent", "Some Cameras Not Activated"); build()
    }
    sheet("Password For Cameras", listOf(
        Choice("Activation Password", R.drawable.ic_lock, "The one set in System, Security") { go("IPCActivatePasswd") },
        Choice("Recorder Password", R.drawable.ic_recorder, "The recorder's admin password") { go("default") },
        Choice("New Password", R.drawable.ic_key) {
            val p = field("New Password", "", PASSWORD).apply { example = "8 to 16 characters" }
            formDialog("Activate ${count(cams.size)}", "Activate", p) {
                if (p.text.length !in 8..16) p.error = "Use 8 to 16 characters." else go("selfDefine", p.text.toString())
                p.text.length in 8..16
            }
        },
    ))
}

private fun RecPageActivity.sortChannel(rows: List<CamRow>) {
    if (rows.size < 2) { inform("Two Cameras Needed", "Swapping needs at least two cameras on the recorder."); return }
    val labels = rows.map { "${it.name} (Channel ${it.id})" }
    val a = picker("First Camera", labels)
    val b = picker("Second Camera", labels, 1)
    val pass = field("Camera Password", "", PASSWORD)
    formDialog("Swap Channels", "Swap", note("The two cameras exchange their positions on the recorder. Older recordings stay with the channel they were made on."), a, b, pass,
        note("Leave the password empty to use the saved camera passwords or the recorder's password.")) {
        val x = rows[a.index]; val y = rows[b.index]
        if (x.id == y.id) { toast("Select Two Different Cameras"); return@formDialog false }
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                fun pw(c: CamRow): String? {
                    val tries = listOf(pass.text.toString(), Prefs.cameraPassword(c.ip), Prefs.localPassword).filter { it.isNotEmpty() }.distinct().take(2)
                    return tries.firstOrNull { LocalApi.checkCameraLogin(c.ip, c.port, c.user, it) == null }
                }
                val px = pw(x) ?: return@withContext "The password for ${x.name} isn't right."
                val py = pw(y) ?: return@withContext "The password for ${y.name} isn't right."
                fun point(id: String, c: CamRow, p: String, port: Int) = updateRecorderEntry(id, c.name) { s ->
                    s.setText("ipAddress", c.ip); s.setText("managePortNo", port.toString()); s.setText("userName", c.user)
                    s.setText("proxyProtocol", c.protocol.ifEmpty { "HIKVISION" }); setPassword(s, p)
                }
                fun rename(id: String, name: String) {
                    val (d, _) = Doc.load("/ISAPI/ContentMgmt/InputProxy/channels/$id")
                    val xd = d as? XmlDoc ?: return
                    xd.root.setText("name", name); xd.dirty = true; xd.save()
                }
                // 1) park Y on a temporary port, 2) X's slot -> Y, 3) Y's slot -> X.
                point(y.id, y, py, 8999)?.let { return@withContext it }
                point(x.id, y, py, y.port)?.let { point(y.id, y, py, y.port); return@withContext it }
                point(y.id, x, px, x.port)?.let { return@withContext it }
                rename(x.id, y.name); rename(y.id, x.name)
                Prefs.setCameraPassword(x.ip, px); Prefs.setCameraPassword(y.ip, py)
                null
            }
            if (err == null) { toast("Channels Swapped"); build(); Connection.refresh() } else inform("Channels Not Swapped", err)
        }
        true
    }
}

// ---------------------------------------------------------------------------------------------
// Cameras found on the network that aren't on the recorder yet
// ---------------------------------------------------------------------------------------------

private class Found(val ip: String, val port: String, val protocol: String, val model: String, val serial: String,
                    val firmware: String, val mac: String, val user: String, val pass: String, val activated: String)

private fun RecPageActivity.onlineDeviceList(box: LinearLayout, added: () -> List<CamRow>) {
    val c = card(box, "Found On Network")
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val found = ArrayList<Found>()
    val sel = LinkedHashSet<Int>()

    fun refresh() {
        list.removeAllViews(); found.clear(); sel.clear()
        list.addView(skeleton(2))
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/InputProxy/search", timeoutMs = 30000) }
            list.removeAllViews()
            val root = parse(r)
            val items = root?.findAll("VideoSourceDescriptor").orEmpty()
            val addedIps = added().map { it.ip }.toSet()
            for (e in items) {
                val ip = e.text("ipAddress") ?: e.text("hostName") ?: continue
                if (ip in addedIps) continue
                found += Found(ip, e.text("managePortNo") ?: "8000", e.text("proxyProtocol") ?: "HIKVISION",
                    anyTag(e, "model") ?: anyTag(e, "deviceType") ?: "", e.text("serialNumber") ?: "", e.text("firmwareVersion") ?: "",
                    e.text("macAddress") ?: "", e.text("userName") ?: "admin", e.text("password") ?: "", anyTag(e, "activ") ?: "")
            }
            if (!r.ok) list.addView(unavailable(r.message))
            else if (found.isEmpty()) list.addView(note("No other cameras were found on the network."))
            found.forEachIndexed { i, f ->
                val inactive = f.activated.isNotBlank() && (f.activated.equals("false", true) || f.activated.contains("not", true) || f.activated.contains("inactiv", true))
                list.addView(cameraLine(f.model.ifEmpty { f.ip }, if (inactive) "Not Activated" else "", Tone.WARNING,
                    listOf("${f.ip}:${f.port}", f.firmware, f.mac).filter { it.isNotBlank() }.joinToString(" · "), { on -> if (on) sel += i else sel -= i }, null))
            }
        }
    }

    fun addDevices(devs: List<Found>) {
        val pass = field("Camera Password", "", PASSWORD).apply { example = "Recorder's default password" }
        formDialog("Add ${count(devs.size)}", "Add", note("All of them must have the same password. Leave it empty to use the recorder's default password."), pass) {
            lifecycleScope.launch {
                val bad = withContext(Dispatchers.IO) {
                    devs.filter { f ->
                        val p = pass.text.toString().ifEmpty { f.pass }
                        val x = "<?xml version='1.0' encoding='utf-8'?><InputProxyChannel><id>0</id><quickAdd>true</quickAdd><sourceInputPortDescriptor>" +
                            "<proxyProtocol>${xesc(f.protocol)}</proxyProtocol><addressingFormatType>ipaddress</addressingFormatType>" +
                            "<ipAddress>${xesc(f.ip)}</ipAddress><managePortNo>${xesc(f.port)}</managePortNo><srcInputPort>1</srcInputPort>" +
                            "<userName>${xesc(f.user)}</userName><password>${xesc(p)}</password></sourceInputPortDescriptor></InputProxyChannel>"
                        !LocalApi.isapiRaw("POST", "/ISAPI/ContentMgmt/InputProxy/channels", x.toByteArray()).ok
                    }
                }
                result(bad.map { it.ip }, if (devs.size == 1) "Camera Added" else "Cameras Added", "Some Cameras Not Added"); build(); Connection.refresh()
            }
            true
        }
    }

    fun editIp(d: Found) {
        val tmp = CamRow("", d.ip, d.ip, d.port.toIntOrNull() ?: 8000, d.protocol, d.user, true, "", "", d.model, d.serial, d.firmware)
        withCameraLogin(tmp) { user, pass ->
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { LocalApi.cameraIsapi(tmp.ip, tmp.port, user, pass, "GET", "/ISAPI/System/Network/interfaces/1") }
                val root = parse(r)
                val a = root?.find("IPAddress") ?: run { failed("Camera Network Not Available", r); return@launch }
                val ip = field("IP Address", a.text("ipAddress") ?: tmp.ip)
                val mask = field("Subnet Mask", a.text("subnetMask") ?: "255.255.255.0")
                val gw = field("Gateway", a.find("DefaultGateway")?.text("ipAddress") ?: "")
                formDialog("Camera Network", "Change", note("Make sure no other device uses the new address."), ip, mask, gw) {
                    if (!isIp(ip.text.toString().trim())) { ip.error = "Enter a valid IP Address, for example 192.168.1.64."; return@formDialog false }
                    a.setText("ipAddress", ip.text.toString().trim()); a.setText("subnetMask", mask.text.toString().trim())
                    if (gw.text.isNotBlank()) (a.find("DefaultGateway") ?: a.add("DefaultGateway")).setText("ipAddress", gw.text.toString().trim())
                    a.child("addressingType")?.textContent = "static"
                    lifecycleScope.launch {
                        val put = withContext(Dispatchers.IO) {
                            LocalApi.cameraIsapi(tmp.ip, tmp.port, user, pass, "PUT", "/ISAPI/System/Network/interfaces/1",
                                String(XmlDoc("", root.ownerDocument).serialize()))
                        }
                        if (put.ok) inform("IP Address Changed", "Reload this list in about a minute.") { refresh() } else failed("IP Address Not Changed", put)
                    }
                    true
                }
            }
        }
    }

    fun chosen() = found.filterIndexed { i, _ -> i in sel }
    c.addView(row(
        button("Add") {
            val devs = chosen().ifEmpty { found.toList() }
            if (devs.isEmpty()) inform("No Camera Found", "Connect a camera to the same network, then reload.") else addDevices(devs)
        },
        button("Edit IP") {
            val f = chosen()
            if (f.size != 1) inform("Select One Camera", "Select exactly one camera in this list to change its IP Address.") else editIp(f[0])
        },
        button("Reload") { refresh() },
    ))
    c.addView(list)
    refresh()
}
