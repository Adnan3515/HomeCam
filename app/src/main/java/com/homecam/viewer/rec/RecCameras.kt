package com.homecam.viewer.rec

import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.homecam.viewer.Connection
import com.homecam.viewer.LocalApi
import com.homecam.viewer.Prefs
import com.homecam.viewer.ui.AppLock
import com.homecam.viewer.ui.LiveActivity
import com.homecam.viewer.ui.ctrlButton
import com.homecam.viewer.ui.dp
import com.homecam.viewer.ui.field
import com.homecam.viewer.ui.note
import com.homecam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.File

/** One camera on the recorder, as shown in its "Added device list". */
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
        CamRow(id, ch.text("name") ?: "D$id", src?.text("ipAddress") ?: src?.text("hostName") ?: "",
            src?.text("managePortNo")?.toIntOrNull() ?: 8000, src?.text("proxyProtocol") ?: "", src?.text("userName") ?: "admin",
            online, if (online) "Online" else humanize(detect ?: "offline"), humanize(sec),
            anyTag(st, "model") ?: anyTag(ch, "model") ?: "", anyTag(st, "serialNumber") ?: anyTag(ch, "serialNumber") ?: "",
            anyTag(st, "firmwareVersion") ?: anyTag(ch, "firmwareVersion") ?: "")
    }
    return rows to ""
}

// ---------------------------------------------------------------------------------------------

fun RecPageActivity.ipCameraTab(box: LinearLayout) {
    val c = card(box, "Added device list")
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val selected = LinkedHashSet<String>()
    var rows: List<CamRow> = emptyList()
    fun picked() = rows.filter { it.id in selected }

    val bar1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val bar2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun btn(bar: LinearLayout, t: String, f: () -> Unit) =
        bar.addView(ctrlButton(t) { f() }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(4) })
    btn(bar1, "Custom add") { ipCameraEdit(null, 0) }
    btn(bar1, "Delete") {
        val p = picked()
        if (p.isEmpty()) { toast("Tick the cameras to delete first"); return@btn }
        confirmDanger("Delete ${p.size} camera(s)?", p.joinToString("\n") { "D${it.id} ${it.name}" } +
            "\n\nThey stop recording and disappear from all apps. Existing recordings stay.", "DELETE") {
            lifecycleScope.launch {
                val bad = withContext(Dispatchers.IO) { p.filter { !LocalApi.isapiRaw("DELETE", "/ISAPI/ContentMgmt/InputProxy/channels/${it.id}").ok } }
                toast(if (bad.isEmpty()) "Deleted" else "Not deleted: ${bad.joinToString { it.name }}"); build()
            }
        }
    }
    btn(bar1, "Show password") { showPasswords(rows) }
    btn(bar2, "Edit IP") {
        val p = picked()
        if (p.size != 1) { toast("Tick exactly one camera"); return@btn }
        advancedSettings(p[0], 0)
    }
    btn(bar2, "Sort channel") { sortChannel(rows) }
    btn(bar2, "More…") {
        val items = arrayOf("H.265 auto switch configuration", "Upgrade camera firmware", "Export camera list", "Import camera list",
            "Protocol (custom protocols)", "Camera activation password settings", "Batch configuration", "Activate cameras")
        AlertDialog.Builder(this).setItems(items) { _, w ->
            val targets = picked().ifEmpty { rows }
            when (w) {
                0 -> h265Switch(targets)
                1 -> upgradeCameras(picked())
                2 -> exportCameraList()
                3 -> importCameraList()
                4 -> info2("Protocol", "Open the “Custom protocol” tab at the top of this page.")
                5 -> RecPageActivity.open(this, 0, RecCatalog.groups[0].pages.indexOfFirst { it.title == "Security" }.let { if (it < 0) 2 else it }).also {
                    toast("Open the “Default IP camera password” tab")
                }
                6 -> batchConfig(targets)
                7 -> activateCameras(targets.filter { it.notActivated }.ifEmpty { targets })
            }
        }.show()
    }
    c.addView(bar1); c.addView(bar2)
    c.addView(note("Tick cameras for Delete / Edit IP / More. Tap a camera for its own options."))
    c.addView(list)

    val token = pageToken
    lifecycleScope.launch {
        val (r, err) = withContext(Dispatchers.IO) { loadCamRows() }
        if (token != pageToken) return@launch
        rows = r
        if (r.isEmpty()) list.addView(note("No IP cameras found ($err)."))
        for (cam in r) {
            val line = LinearLayout(this@ipCameraTab).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            line.addView(CheckBox(this@ipCameraTab).apply {
                setOnCheckedChangeListener { _, on -> if (on) selected += cam.id else selected -= cam.id }
            })
            line.addView(TextView(this@ipCameraTab).apply {
                text = "D${cam.id}  ${cam.name}   ${if (cam.online) "●" else "○"} ${cam.status}\n" +
                    "${cam.ip}:${cam.port}  ·  ${cam.protocol}" + (if (cam.security.isNotBlank()) "  ·  ${cam.security}" else "") +
                    listOf(cam.model, cam.serial, cam.firmware).filter { it.isNotBlank() }.joinToString("  ·  ").let { if (it.isEmpty()) "" else "\n$it" }
                setTextColor(if (cam.online) 0xFFEEEEEE.toInt() else 0xFFFF8A80.toInt())
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener { cameraMenu(cam) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            list.addView(line)
        }
    }

    onlineDeviceList(box) { rows }
}

private fun RecPageActivity.info2(t: String, m: String) = AlertDialog.Builder(this).setTitle(t).setMessage(m).setPositiveButton("OK", null).show()

private fun RecPageActivity.cameraMenu(cam: CamRow) {
    val items = arrayOf("Live view", "Modify", "Delete", "Advanced settings – network (camera IP)",
        "Advanced settings – camera password", "Upgrade camera firmware", "Activate")
    AlertDialog.Builder(this).setTitle("D${cam.id} ${cam.name}").setItems(items) { _, w ->
        when (w) {
            0 -> {
                val c = Connection.cameras.value.firstOrNull { it.hasLocal && LocalApi.isapiId(it.localChannel).toString() == cam.id }
                if (c == null) toast("This camera isn't available for live view") else startActivity(LiveActivity.intent(this, c))
            }
            1 -> ipCameraEdit(cam.id, 0)
            2 -> confirmDanger("Delete D${cam.id} ${cam.name}?", "The camera stops recording and disappears from all apps. Existing recordings stay.", "DELETE") {
                recAction("DELETE", "/ISAPI/ContentMgmt/InputProxy/channels/${cam.id}", okMsg = "Camera removed") { build() }
            }
            3 -> advancedSettings(cam, 0)
            4 -> advancedSettings(cam, 1)
            5 -> upgradeCameras(listOf(cam))
            6 -> activateCameras(listOf(cam))
        }
    }.show()
}

/**
 * Asks for a camera's own login (empty password = try the one saved in the app, then the recorder's),
 * checks it with the camera, and calls [then] with a working (user, password).
 */
private fun RecPageActivity.withCameraLogin(cam: CamRow, then: (String, String) -> Unit) {
    val user = field("Camera user name", cam.user.ifEmpty { "admin" })
    val pass = field("Camera password (empty = try saved / recorder's)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
    val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0); addView(user); addView(pass) }
    AlertDialog.Builder(this).setTitle("Log in to ${cam.name} (${cam.ip})").setView(form)
        .setPositiveButton("OK") { _, _ ->
            val u = user.text.toString().trim()
            val typed = pass.text.toString()
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    val tries = if (typed.isNotEmpty()) listOf(typed) else listOf(Prefs.cameraPassword(cam.ip), Prefs.localPassword).filter { it.isNotEmpty() }.distinct()
                    var err = "No password to try"
                    for (p in tries.take(2)) {
                        val e = LocalApi.checkCameraLogin(cam.ip, cam.port, u, p)
                        if (e == null) return@withContext Triple(true, p, "")
                        err = e
                    }
                    Triple(false, "", err)
                }
                if (ok.first) { Prefs.setCameraPassword(cam.ip, ok.second); then(u, ok.second) }
                else info2("Can't log in to the camera", ok.third)
            }
        }.setNegativeButton("Cancel", null).show()
}

/** Network (camera's own IP) or camera password, like the recorder's "Advanced settings". */
private fun RecPageActivity.advancedSettings(cam: CamRow, tab: Int) {
    withCameraLogin(cam) { user, pass ->
        if (tab == 0) changeCameraIp(cam, user, pass) else changeCameraPassword(cam, user, pass)
    }
}

private fun RecPageActivity.changeCameraIp(cam: CamRow, user: String, pass: String) {
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.cameraIsapi(cam.ip, cam.port, user, pass, "GET", "/ISAPI/System/Network/interfaces/1") }
        val root = parse(r) ?: run { info2("Couldn't read the camera's network settings", r.message); return@launch }
        val ipEl = root.find("IPAddress")
        val ip = field("Channel address (camera IP)", ipEl?.text("ipAddress") ?: cam.ip)
        val mask = field("Subnet mask", ipEl?.text("subnetMask") ?: "255.255.255.0")
        val gw = field("Gateway", ipEl?.find("DefaultGateway")?.text("ipAddress") ?: "")
        val port = field("Management port (on the recorder)", cam.port.toString(), InputType.TYPE_CLASS_NUMBER)
        val form = LinearLayout(this@changeCameraIp).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0)
            addView(ip); addView(mask); addView(gw); addView(port)
        }
        AlertDialog.Builder(this@changeCameraIp).setTitle("Network – D${cam.id} ${cam.name}").setView(form)
            .setPositiveButton("Apply") { _, _ ->
                val newIp = ip.text.toString().trim()
                AlertDialog.Builder(this@changeCameraIp).setTitle("Change camera IP?")
                    .setMessage("The camera's own address changes to $newIp, and the recorder is pointed at the new address. " +
                        "Make sure no other device uses $newIp.")
                    .setPositiveButton("Apply") { _, _ ->
                        lifecycleScope.launch {
                            val err = withContext(Dispatchers.IO) {
                                if (newIp != cam.ip || mask.text.toString() != (ipEl?.text("subnetMask") ?: "")) {
                                    val a = root.find("IPAddress") ?: return@withContext "Unexpected camera answer"
                                    a.setText("ipAddress", newIp); a.setText("subnetMask", mask.text.toString().trim())
                                    if (gw.text.isNotBlank()) (a.find("DefaultGateway") ?: a.add("DefaultGateway")).setText("ipAddress", gw.text.toString().trim())
                                    a.child("addressingType")?.textContent = "static"
                                    val x = XmlDoc("/ISAPI/System/Network/interfaces/1", root.ownerDocument)
                                    val put = LocalApi.cameraIsapi(cam.ip, cam.port, user, pass, "PUT", "/ISAPI/System/Network/interfaces/1", String(x.serialize()))
                                    if (!put.ok) return@withContext "The camera refused: ${put.message}"
                                    Prefs.setCameraPassword(newIp, pass)
                                }
                                updateRecorderEntry(cam.id, cam.name) { s ->
                                    s.setText("ipAddress", newIp); s.setText("managePortNo", port.text.toString().trim())
                                    setPassword(s, pass)
                                }
                            }
                            if (err == null) { toast("Saved – the camera may take a minute to come back"); build() } else info2("Not changed", err)
                        }
                    }.setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
    }
}

private fun setPassword(s: Element, pass: String) {
    val pw = s.child("password") ?: s.ownerDocument.createElement("password").also { el ->
        val after = s.child("userName")?.nextSibling
        if (after != null) s.insertBefore(el, after) else s.appendChild(el)
    }
    pw.textContent = pass
}

/** Changes the recorder's entry for a camera. Null on success, else an error. */
private fun updateRecorderEntry(id: String, name: String?, edit: (Element) -> Unit): String? {
    val (d, err) = Doc.load("/ISAPI/ContentMgmt/InputProxy/channels/$id")
    val x = d as? XmlDoc ?: return "Couldn't read the recorder's entry ($err)"
    val s = x.root.child("sourceInputPortDescriptor") ?: return "Unexpected recorder answer"
    // Always send the name back: without it the recorder resets it to "IPCamera 0x".
    val keep = name?.takeIf { it.isNotBlank() && it != "D$id" } ?: x.root.text("name")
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
    return if (r.ok) null else "The recorder refused: ${r.message}"
}

private fun RecPageActivity.changeCameraPassword(cam: CamRow, user: String, current: String) {
    val p1 = field("New password (8–16, two kinds of characters)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
    val p2 = field("Confirm", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
    val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0); addView(p1); addView(p2) }
    AlertDialog.Builder(this).setTitle("Camera password – ${cam.name}").setView(form)
        .setPositiveButton("Apply") { _, _ ->
            val np = p1.text.toString()
            if (np != p2.text.toString()) { toast("The passwords don't match"); return@setPositiveButton }
            if (np.length < 8) { toast("Use at least 8 characters"); return@setPositiveButton }
            lifecycleScope.launch {
                val err = withContext(Dispatchers.IO) {
                    val users = parse(LocalApi.cameraIsapi(cam.ip, cam.port, user, current, "GET", "/ISAPI/Security/users"))
                    val uid = users?.findAll("User")?.firstOrNull { it.text("userName") == user }?.text("id") ?: "1"
                    fun body(withLogin: Boolean) = "<?xml version='1.0' encoding='UTF-8'?><User><id>$uid</id><userName>${xesc(user)}</userName>" +
                        "<password>${xesc(np)}</password>" + (if (withLogin) "<loginPassword>${xesc(current)}</loginPassword>" else "") + "</User>"
                    var r = LocalApi.cameraIsapi(cam.ip, cam.port, user, current, "PUT", "/ISAPI/Security/users/$uid", body(true))
                    if (!r.ok) r = LocalApi.cameraIsapi(cam.ip, cam.port, user, current, "PUT", "/ISAPI/Security/users/$uid", body(false))
                    if (!r.ok) return@withContext "The camera refused: ${r.message}"
                    Prefs.setCameraPassword(cam.ip, np)
                    updateRecorderEntry(cam.id, cam.name) { s -> s.setText("userName", user); setPassword(s, np) }
                        ?.let { "The camera's password changed, but the recorder wasn't updated: $it. Use Modify to enter the new password." }
                }
                if (err == null) { toast("Camera password changed"); build() } else info2("Camera password", err)
            }
        }.setNegativeButton("Cancel", null).show()
}

private fun xesc(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

private fun RecPageActivity.showPasswords(rows: List<CamRow>) {
    val show = {
        val lines = rows.joinToString("\n") { r ->
            "D${r.id} ${r.name}: " + (Prefs.cameraPassword(r.ip).ifEmpty { "not known to this app" })
        }
        info2("Camera passwords", "$lines\n\nThe recorder never sends camera passwords to apps, so only passwords you entered in HomeCam can be shown.")
    }
    if (AppLock.unavailableReason(this) == null) AppLock.prompt(this, "Show camera passwords", onSuccess = { show() }) else show()
}

private fun RecPageActivity.pickCameras(title: String, rows: List<CamRow>, then: (List<CamRow>) -> Unit) {
    if (rows.isEmpty()) { toast("No cameras"); return }
    val checked = BooleanArray(rows.size) { true }
    AlertDialog.Builder(this).setTitle(title)
        .setMultiChoiceItems(rows.map { "D${it.id} ${it.name}" }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
        .setPositiveButton("OK") { _, _ -> rows.filterIndexed { i, _ -> checked[i] }.takeIf { it.isNotEmpty() }?.let(then) }
        .setNegativeButton("Cancel", null).show()
}

private fun RecPageActivity.h265Switch(rows: List<CamRow>) {
    val codecs = listOf("H.265", "H.264")
    AlertDialog.Builder(this).setTitle("Video encoding for the main stream").setItems(codecs.toTypedArray()) { _, w ->
        pickCameras("Switch to ${codecs[w]}", rows) { cams ->
            lifecycleScope.launch {
                val bad = withContext(Dispatchers.IO) {
                    cams.filter { cam ->
                        val (d, _) = Doc.load("/ISAPI/ContentMgmt/StreamingProxy/channels/${cam.id}01")
                        val leaf = d?.leaves()?.firstOrNull { it.name == "videoCodecType" } ?: return@filter true
                        d.change(leaf, codecs[w]); !d.save().ok
                    }
                }
                toast(if (bad.isEmpty()) "Switched ${cams.size} camera(s) to ${codecs[w]}" else "Not changed: ${bad.joinToString { it.name }}")
            }
        }
    }.show()
}

private fun RecPageActivity.upgradeCameras(rows: List<CamRow>) {
    if (rows.isEmpty()) { toast("Tick the cameras to upgrade first"); return }
    pickFile { uri ->
        confirmDanger("Upgrade ${rows.size} camera(s)?", "Only use the official firmware file for these camera models " +
            "(${rows.map { it.model }.filter { it.isNotBlank() }.distinct().joinToString().ifEmpty { "check the model" }}). " +
            "A wrong file can stop a camera working.", "UPGRADE") {
            withCameraLogin(rows[0]) { user, pass ->
                val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
                val text = note("Starting…")
                val dlg = AlertDialog.Builder(this).setTitle("Upgrading cameras")
                    .setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), 0); addView(text); addView(bar) })
                    .setCancelable(false).show()
                lifecycleScope.launch {
                    val results = withContext(Dispatchers.IO) {
                        val f = File(cacheDir, "camera-firmware.dav")
                        runCatching { contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } } }
                            .onFailure { return@withContext listOf("Couldn't read the file") }
                        try {
                            rows.map { cam ->
                                val p = Prefs.cameraPassword(cam.ip).ifEmpty { pass }
                                val e = LocalApi.upgradeCamera(cam.ip, cam.port, user, p, f.absolutePath) { pr ->
                                    runOnUiThread { bar.progress = pr; text.text = "${cam.name}: $pr%" }
                                }
                                "${cam.name}: ${e ?: "upgraded, restarting"}"
                            }
                        } finally { f.delete() }
                    }
                    dlg.dismiss()
                    info2("Camera upgrade", results.joinToString("\n"))
                }
            }
        }
    }
}

private fun RecPageActivity.exportCameraList() {
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/ContentMgmt/InputProxy/ipcConfig", outSize = 8 * 1024 * 1024, timeoutMs = 30000) }
        if (!r.ok || r.body.isEmpty()) { info2("Export failed", r.message.ifEmpty { "no data" }); return@launch }
        createFile("ip-cameras.xls") { uri ->
            runCatching { contentResolver.openOutputStream(uri)?.use { it.write(r.body) } }
                .onSuccess { toast("Camera list exported") }.onFailure { toast("Couldn't save the file") }
        }
    }
}

private fun RecPageActivity.importCameraList() {
    pickFile { uri ->
        val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        if (bytes == null || bytes.isEmpty()) { toast("Couldn't read that file"); return@pickFile }
        confirmDanger("Import camera list?", "The recorder's IP camera list is replaced with the one in this file.", "IMPORT") {
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/ContentMgmt/InputProxy/ipcConfig", bytes, timeoutMs = 60000) }
                if (r.ok) { toast("Camera list imported"); build() } else info2("Import failed", r.message)
            }
        }
    }
}

private fun RecPageActivity.batchConfig(rows: List<CamRow>) {
    pickCameras("Batch configuration – cameras", rows) { cams ->
        val user = field("User name (empty = keep)", "")
        val pass = field("Password the recorder uses (empty = keep)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val tr = Spinner(this).apply {
            adapter = ArrayAdapter(this@batchConfig, android.R.layout.simple_spinner_dropdown_item, listOf("Keep transfer protocol", "Auto", "TCP", "UDP"))
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0)
            addView(note("Changes what the recorder uses to connect to these cameras. It does NOT change the cameras' own passwords " +
                "(use Advanced settings – camera password for that).")); addView(user); addView(pass); addView(tr)
        }
        AlertDialog.Builder(this).setTitle("Batch configuration (${cams.size})").setView(form)
            .setPositiveButton("Apply") { _, _ ->
                lifecycleScope.launch {
                    val bad = withContext(Dispatchers.IO) {
                        cams.filter { cam ->
                            updateRecorderEntry(cam.id, cam.name) { s ->
                                if (user.text.isNotBlank()) s.setText("userName", user.text.toString().trim())
                                if (pass.text.isNotEmpty()) setPassword(s, pass.text.toString())
                                if (tr.selectedItemPosition > 0) s.setText("streamType", listOf("", "auto", "tcp", "udp")[tr.selectedItemPosition])
                            } != null
                        }
                    }
                    toast(if (bad.isEmpty()) "Applied to ${cams.size} camera(s)" else "Not changed: ${bad.joinToString { it.name }}"); build()
                }
            }.setNegativeButton("Cancel", null).show()
    }
}

private fun RecPageActivity.activateCameras(rows: List<CamRow>) {
    pickCameras("Activate cameras", rows) { cams ->
        val modes = listOf("IPCActivatePasswd" to "Use the camera activation password (System → Security)",
            "default" to "Use the recorder's admin password", "selfDefine" to "Type a new password")
        AlertDialog.Builder(this).setTitle("Activation password").setItems(modes.map { it.second }.toTypedArray()) { _, w ->
            val go = { pw: String? ->
                lifecycleScope.launch {
                    val bad = withContext(Dispatchers.IO) {
                        cams.filter { cam ->
                            val x = "<?xml version='1.0' encoding='UTF-8'?><VideoSourceActivation><userName>admin</userName>" +
                                "<passwordType>${modes[w].first}</passwordType>" + (if (pw != null) "<password>${xesc(pw)}</password>" else "") +
                                "<ActivationDevice><mode>channel</mode><channel><dynVideoInputChannelID>${cam.id}</dynVideoInputChannelID></channel></ActivationDevice></VideoSourceActivation>"
                            !LocalApi.isapiRaw("PUT", "/ISAPI/ContentMgmt/InputProxy/channels/activate", x.toByteArray()).ok
                        }
                    }
                    toast(if (bad.isEmpty()) "Activation sent" else "Not activated: ${bad.joinToString { it.name }}"); build()
                }
            }
            if (modes[w].first == "selfDefine") {
                val p = field("New camera password (8–16)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                AlertDialog.Builder(this).setTitle("Password").setView(p).setPositiveButton("Activate") { _, _ ->
                    if (p.text.length < 8) toast("At least 8 characters") else go(p.text.toString())
                }.setNegativeButton("Cancel", null).show()
            } else go(null)
        }.show()
    }
}

private fun RecPageActivity.sortChannel(rows: List<CamRow>) {
    if (rows.size < 2) { toast("Need at least two cameras"); return }
    val labels = rows.map { "D${it.id} ${it.name}" }
    val a = Spinner(this).apply { adapter = ArrayAdapter(this@sortChannel, android.R.layout.simple_spinner_dropdown_item, labels) }
    val b = Spinner(this).apply { adapter = ArrayAdapter(this@sortChannel, android.R.layout.simple_spinner_dropdown_item, labels); setSelection(1) }
    val pass = field("Camera password (empty = saved / recorder's)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
    val form = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0)
        addView(note("Swap the positions of two cameras. The recorder needs each camera's password to reconnect it."))
        addView(a); addView(b); addView(pass)
    }
    AlertDialog.Builder(this).setTitle("Sort channel").setView(form).setPositiveButton("Swap") { _, _ ->
        val x = rows[a.selectedItemPosition]; val y = rows[b.selectedItemPosition]
        if (x.id == y.id) { toast("Choose two different cameras"); return@setPositiveButton }
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                fun pw(c: CamRow): String? {
                    val tries = listOf(pass.text.toString(), Prefs.cameraPassword(c.ip), Prefs.localPassword).filter { it.isNotEmpty() }.distinct().take(2)
                    return tries.firstOrNull { LocalApi.checkCameraLogin(c.ip, c.port, c.user, it) == null }
                }
                val px = pw(x) ?: return@withContext "Wrong password for ${x.name}"
                val py = pw(y) ?: return@withContext "Wrong password for ${y.name}"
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
            if (err == null) { toast("Swapped"); build(); Connection.refresh() } else info2("Not swapped", err)
        }
    }.setNegativeButton("Cancel", null).show()
}

// ---------------------------------------------------------------------------------------------
// Online device list (cameras found on the network, not yet added)
// ---------------------------------------------------------------------------------------------

private class Found(val ip: String, val port: String, val protocol: String, val model: String, val serial: String,
                    val firmware: String, val mac: String, val user: String, val pass: String, val activated: String)

private fun RecPageActivity.onlineDeviceList(box: LinearLayout, added: () -> List<CamRow>) {
    val c = card(box, "Online device list")
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val found = ArrayList<Found>()
    val sel = LinkedHashSet<Int>()
    val bar1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val bar2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun btn(bar: LinearLayout, t: String, f: () -> Unit) =
        bar.addView(ctrlButton(t) { f() }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(4) })

    fun refresh() {
        list.removeAllViews(); found.clear(); sel.clear()
        list.addView(note("Searching the network…"))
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
            if (found.isEmpty()) list.addView(note(if (r.ok) "No new cameras found." else "Search failed (${r.message})."))
            found.forEachIndexed { i, f ->
                list.addView(LinearLayout(this@onlineDeviceList).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(CheckBox(this@onlineDeviceList).apply { setOnCheckedChangeListener { _, on -> if (on) sel += i else sel -= i } })
                    addView(TextView(this@onlineDeviceList).apply {
                        text = "${f.ip}:${f.port}  ·  ${f.protocol}" + (if (f.activated.isNotBlank()) "  ·  ${humanize(f.activated)}" else "") +
                            "\n" + listOf(f.model, f.serial, f.firmware, f.mac).filter { it.isNotBlank() }.joinToString("  ·  ")
                        setTextColor(0xFFEEEEEE.toInt())
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                })
            }
        }
    }

    fun addDevices(devs: List<Found>) {
        if (devs.isEmpty()) { toast("Tick cameras first"); return }
        val pass = field("Camera password (empty = recorder's default)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        AlertDialog.Builder(this).setTitle("Add ${devs.size} camera(s)").setView(pass).setPositiveButton("Add") { _, _ ->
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
                toast(if (bad.isEmpty()) "Added" else "Not added: ${bad.joinToString { it.ip }}"); build(); Connection.refresh()
            }
        }.setNegativeButton("Cancel", null).show()
    }

    btn(bar1, "Add") { addDevices(found.filterIndexed { i, _ -> i in sel }) }
    btn(bar1, "Add all") { addDevices(found.toList()) }
    btn(bar1, "Refresh") { refresh() }
    btn(bar2, "Activate all") {
        val cams = added().filter { it.notActivated }
        if (cams.isEmpty()) info2("Activate", "All added cameras are already activated. To activate a camera that isn't added yet, add it first.")
        else activateCameras(cams)
    }
    btn(bar2, "Edit IP") {
        val f = found.filterIndexed { i, _ -> i in sel }
        if (f.size != 1) { toast("Tick exactly one camera"); return@btn }
        val d = f[0]
        val tmp = CamRow("", d.ip, d.ip, d.port.toIntOrNull() ?: 8000, d.protocol, d.user, true, "", "", d.model, d.serial, d.firmware)
        withCameraLogin(tmp) { user, pass ->
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { LocalApi.cameraIsapi(tmp.ip, tmp.port, user, pass, "GET", "/ISAPI/System/Network/interfaces/1") }
                val root = parse(r) ?: run { info2("Couldn't read the camera", r.message); return@launch }
                val a = root.find("IPAddress") ?: run { info2("Unexpected camera answer", ""); return@launch }
                val ip = field("New IP address", a.text("ipAddress") ?: tmp.ip)
                val mask = field("Subnet mask", a.text("subnetMask") ?: "255.255.255.0")
                val gw = field("Gateway", a.find("DefaultGateway")?.text("ipAddress") ?: "")
                AlertDialog.Builder(this@onlineDeviceList).setTitle("Edit IP – ${tmp.ip}")
                    .setView(LinearLayout(this@onlineDeviceList).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0); addView(ip); addView(mask); addView(gw) })
                    .setPositiveButton("Apply") { _, _ ->
                        a.setText("ipAddress", ip.text.toString().trim()); a.setText("subnetMask", mask.text.toString().trim())
                        if (gw.text.isNotBlank()) (a.find("DefaultGateway") ?: a.add("DefaultGateway")).setText("ipAddress", gw.text.toString().trim())
                        a.child("addressingType")?.textContent = "static"
                        lifecycleScope.launch {
                            val put = withContext(Dispatchers.IO) {
                                LocalApi.cameraIsapi(tmp.ip, tmp.port, user, pass, "PUT", "/ISAPI/System/Network/interfaces/1",
                                    String(XmlDoc("", root.ownerDocument).serialize()))
                            }
                            if (put.ok) { toast("IP changed – refresh in a minute"); refresh() } else info2("Not changed", put.message)
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }
    c.addView(bar1); c.addView(bar2); c.addView(list)
    refresh()
}
