package com.homecam.viewer.rec

import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.homecam.viewer.Connection
import com.homecam.viewer.LocalApi
import com.homecam.viewer.ui.note
import com.homecam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Every recorder settings page, laid out like the recorder's own web page. */
object RecCatalog {

    // ---------- choices for the drop-downs ----------

    /** (ISAPI id, "D1 MAIN ROAD") for each camera on the recorder. */
    fun cameras(): List<Pair<Int, String>> = Connection.cameras.value.filter { it.hasLocal }
        .map { LocalApi.isapiId(it.localChannel) to "D${LocalApi.isapiId(it.localChannel)} ${it.name}" }
        .sortedBy { it.first }

    /** SDK channel for an ISAPI camera id (for pictures). */
    fun sdkChannel(id: Int): Int? = Connection.cameras.value.firstOrNull { it.hasLocal && LocalApi.isapiId(it.localChannel) == id }?.localChannel

    private fun ids(path: String, tag: String): List<String> {
        val r = LocalApi.isapiRaw("GET", path)
        if (!r.ok) return emptyList()
        return runCatching { Doc.parseXml(r.text.trim().trimStart('﻿')).documentElement.findAll(tag).mapNotNull { it.text("id") } }
            .getOrDefault(emptyList())
    }

    fun alarmOutputs(): List<String> = ids("/ISAPI/System/IO/outputs", "IOOutputPort")
    fun alarmInputs(): List<String> = ids("/ISAPI/System/IO/inputs", "IOInputPort")
    fun hdds(): List<String> = ids("/ISAPI/ContentMgmt/Storage/hdd", "hdd")

    private val camSel = Sel("cam", "Camera") { cameras().map { it.first.toString() to it.second } }
    private val streamSel = Sel("stream", "Stream") { listOf("01" to "Main stream (recording)", "02" to "Sub-stream (phone / grid)") }
    private val hddSel = Sel("hdd", "HDD") { hdds().map { it to "HDD $it" } }
    private fun numSel(key: String, label: String, n: Int, name: String) = Sel(key, label) { (1..n).map { "$it" to "$name $it" } }

    // ---------- small builders ----------

    private fun RecPageActivity.form(box: LinearLayout, spec: FormSpec) = formSection(box, spec)
    private fun cam(s: Map<String, String>) = s["cam"]!!.toInt()

    private fun tab(title: String, vararg sels: Sel, build: RecPageActivity.(LinearLayout, Map<String, String>) -> Unit) =
        Tab(title, sels.toList(), build)

    /** A per-camera event: settings (+ area), weekly plan, and linkage. */
    private fun eventTab(title: String, detection: (Int) -> String, schedule: (Int) -> String, trigger: (Int) -> String) =
        tab(title, camSel) { box, s ->
            val id = cam(s)
            formSection(box, FormSpec("Settings", detection(id), snapshotChannel = RecCatalog.sdkChannel(id), copyPath = detection))
            scheduleSection(box, FormSpec("Arming schedule", schedule(id), copyPath = schedule))
            linkageSection(box, "Linkage method", trigger(id))
        }

    private fun syncTime(a: RecPageActivity, d: Doc) {
        val now = Date()
        val tz = SimpleDateFormat("XXX", Locale.US).format(now)
        val local = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(now) + tz
        d.leaves().firstOrNull { it.name == "timeMode" }?.let { d.change(it, "manual") }
        d.leaves().firstOrNull { it.name == "localTime" }?.let { d.change(it, local) }
        a.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { d.save() }
            a.toast(if (r.ok) "Recorder clock set to the phone's time" else "Couldn't set the time: ${r.message}")
            a.build()
        }
    }

    private fun testButton(path: String): Pair<String, (RecPageActivity, Doc) -> Unit> = "Test" to { a, d ->
        a.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", path, d.serialize(), timeoutMs = 30000) }
            a.toast(if (r.ok) "Test OK" else "Test failed: ${r.message}")
        }
    }

    private const val PROXY = "/ISAPI/ContentMgmt/InputProxy/channels"

    // ---------- the menu ----------

    val groups: List<Group> = listOf(
        Group("System", listOf(
            Page("System settings", listOf(
                tab("Basic information") { box, _ ->
                    form(box, FormSpec(null, "/ISAPI/System/deviceInfo", editable = setOf("deviceName", "telecontrolID")))
                },
                tab("Time settings") { box, _ ->
                    form(box, FormSpec("Time", "/ISAPI/System/time", actions = listOf("Use phone time" to ::syncTime)))
                    form(box, FormSpec("NTP server", "/ISAPI/System/time/ntpServers/1", capPath = "/ISAPI/System/time/ntpServers/capabilities"))
                },
                tab("RS-485") { box, _ -> form(box, FormSpec(null, "/ISAPI/System/Serial/ports/1")) },
                tab("Menu output") { box, _ ->
                    form(box, FormSpec("Video outputs", "/ISAPI/System/Video/outputs"))
                    form(box, FormSpec("Menu", "/ISAPI/System/Video/Menu/1"))
                },
            )),
            Page("Maintenance", listOf(
                tab("Upgrade & maintenance") { box, _ -> maintenanceTab(box) },
                tab("Online upgrade") { box, _ -> onlineUpgradeTab(box) },
                tab("Log") { box, _ -> logTab(box) },
                tab("Diagnose") { box, _ ->
                    form(box, FormSpec("Debugging by USB flash drive", "/ISAPI/ContentMgmt/Storage/externalDevice/USB?format=json"))
                    form(box, FormSpec("Network resource statistics", "/ISAPI/System/Network/resourceStatistics?format=json", readOnly = true))
                    form(box, FormSpec("Capture packets to USB flash drive", "/ISAPI/ContentMgmt/Storage/externalDevice/USB/capturePackage?format=json"))
                },
            )),
            Page("Security", listOf(
                tab("Authentication") { box, _ ->
                    form(box, FormSpec("RTSP authentication", "/ISAPI/Security/RTSPCertificate"))
                    form(box, FormSpec("Web authentication", "/ISAPI/Security/webCertificate"))
                },
                tab("Security service") { box, _ -> form(box, FormSpec("SSH", "/ISAPI/System/Network/ssh")) },
                tab("Default IP camera password") { box, _ ->
                    box.addView(note("The password the recorder uses for new cameras it activates (8–16 characters, at least two kinds of characters)."))
                    form(box, FormSpec(null, "/ISAPI/Security/IPCActivatePasswd"))
                },
            )),
            Page("Camera management", listOf(
                tab("IP camera") { box, _ -> ipCameraTab(box) },
                tab("Custom protocol", numSel("proto", "Protocol", 16, "Custom protocol")) { box, s ->
                    form(box, FormSpec(null, "/ISAPI/ContentMgmt/InputProxy/customProtocols/${s["proto"]}"))
                },
            )),
            Page("User management", listOf(
                tab("User management") { box, _ ->
                    usersTab(box, RECORDER_USERS, "Users")
                    form(box, FormSpec("Password resetting email", "/ISAPI/Security/email/parameter?format=json"))
                },
                tab("Online users") { box, _ ->
                    form(box, FormSpec("Who is logged in now", "/ISAPI/Security/onlineUser", readOnly = true,
                        actions = listOf("Refresh" to { a, _ -> a.build() })))
                },
            )),
        )),
        Group("Network", listOf(
            Page("Basic", listOf(
                tab("TCP/IP") { box, _ ->
                    form(box, FormSpec("LAN 1", "/ISAPI/System/Network/interfaces/1",
                        warn = "Changing the IP address, gateway or DHCP can disconnect the recorder from this app, " +
                            "Hik-Connect and EZVIZ. If you change the IP address, update it in Settings → Recorder afterwards."))
                },
                tab("DDNS") { box, _ -> form(box, FormSpec(null, "/ISAPI/System/Network/DDNS/1", capPath = "/ISAPI/System/Network/DDNS/capabilities")) },
                tab("PPPoE") { box, _ -> form(box, FormSpec(null, "/ISAPI/System/Network/PPPoE/1")) },
                tab("Port") { box, _ ->
                    form(box, FormSpec(null, "/ISAPI/Security/adminAccesses",
                        warn = "Changing the server port (8000) disconnects this app until you change the port in Settings → Recorder too."))
                },
                tab("NAT") { box, _ ->
                    form(box, FormSpec("UPnP", "/ISAPI/System/Network/UPnP"))
                    form(box, FormSpec("Port mapping status", "/ISAPI/System/Network/UPnP/ports/status", readOnly = true))
                },
            )),
            Page("Advanced", listOf(
                tab("SNMP") { box, _ -> form(box, FormSpec(null, "/ISAPI/System/Network/SNMP")) },
                tab("Email") { box, _ ->
                    form(box, FormSpec(null, "/ISAPI/System/Network/mailing", actions = listOf(testButton("/ISAPI/System/Network/mailing/test"))))
                },
                tab("Platform access") { box, _ -> platformAccessTab(box) },
                tab("Network service") { box, _ -> form(box, FormSpec("HTTP / HTTPS / RTSP", "/ISAPI/Security/adminAccesses")) },
                tab("802.1x") { box, _ -> form(box, FormSpec(null, "/ISAPI/System/Network/interfaces/1/ieee802.1x")) },
                tab("Other") { box, _ ->
                    form(box, FormSpec("Alarm host", "/ISAPI/Event/notification/alarmCenter/1"))
                    form(box, FormSpec("More network options", "/ISAPI/System/Network/extension"))
                },
                tab("Integration protocol") { box, _ ->
                    form(box, FormSpec("ONVIF / ISAPI", "/ISAPI/System/Network/Integrate"))
                    usersTab(box, ONVIF_USERS, "ONVIF users")
                },
                tab("Log server") { box, _ ->
                    form(box, FormSpec(null, "/ISAPI/System/logServer", actions = listOf(testButton("/ISAPI/System/logServer/test"))))
                },
            )),
        )),
        Group("Video / audio", listOf(
            Page("Video / audio", listOf(
                tab("Video", camSel, streamSel) { box, s ->
                    val st = s["stream"]!!
                    form(box, FormSpec(null, "/ISAPI/ContentMgmt/StreamingProxy/channels/${cam(s)}$st",
                        copyPath = { "/ISAPI/ContentMgmt/StreamingProxy/channels/$it$st" }))
                },
                tab("Display info. on stream", camSel) { box, s ->
                    form(box, FormSpec(null, "/ISAPI/Streaming/channels/${cam(s)}01/dualVCA"))
                },
                tab("Channel-zero") { box, _ ->
                    form(box, FormSpec("Channel-zero", "/ISAPI/ContentMgmt/ZeroVideo/channels/1"))
                    form(box, FormSpec("Channel-zero encoding", "/ISAPI/ContentMgmt/ZeroStreaming/channels/101"))
                },
            )),
        )),
        Group("Image", listOf(
            Page("Image", listOf(
                tab("Display settings", camSel) { box, s ->
                    form(box, FormSpec(null, "/ISAPI/ContentMgmt/ImageProxy/channels/${cam(s)}",
                        copyPath = { "/ISAPI/ContentMgmt/ImageProxy/channels/$it" }))
                },
                tab("OSD settings", camSel) { box, s ->
                    form(box, FormSpec(null, "$PROXY/${cam(s)}/video/overlays", copyPath = { "$PROXY/$it/video/overlays" }))
                },
                tab("Privacy mask", camSel) { box, s ->
                    val id = cam(s)
                    form(box, FormSpec("Privacy mask", "$PROXY/$id/video/privacyMask"))
                    form(box, FormSpec("Mask areas", "$PROXY/$id/video/privacyMask/regions", snapshotChannel = sdkChannel(id)))
                },
            )),
        )),
        Group("Event", listOf(
            Page("Event", listOf(
                eventTab("Motion", { "$PROXY/$it/video/motionDetection" },
                    { "/ISAPI/Event/schedules/motionDetections/VMD_video$it" }, { "/ISAPI/Event/triggers/VMD-$it" }),
                eventTab("Video tampering", { "$PROXY/$it/video/tamperDetection" },
                    { "/ISAPI/Event/schedules/tamperDetections/Tamperdetection_video$it" }, { "/ISAPI/Event/triggers/tamper-$it" }),
                eventTab("Video loss", { "$PROXY/$it/video/videoLoss" },
                    { "/ISAPI/Event/schedules/videolosses/Videoloss_video$it" }, { "/ISAPI/Event/triggers/videoloss-$it" }),
                tab("Alarm input", Sel("in", "Alarm input") { alarmInputs().map { it to "A<-$it" } }) { box, s ->
                    val n = s["in"]!!
                    form(box, FormSpec("Settings", "/ISAPI/System/IO/inputs/$n"))
                    scheduleSection(box, FormSpec("Arming schedule", "/ISAPI/Event/schedules/inputs/IO-$n", alt = "/ISAPI/Event/schedules/inputs/$n"))
                    linkageSection(box, "Linkage method", "/ISAPI/Event/triggers/IO-$n")
                },
                tab("Alarm output", Sel("out", "Alarm output") { alarmOutputs().map { it to "A->$it" } }) { box, s ->
                    val n = s["out"]!!
                    form(box, FormSpec("Settings", "/ISAPI/System/IO/outputs/$n", actions = listOf(
                        "Manual alarm" to { a, _ -> a.recAction("PUT", "/ISAPI/System/IO/outputs/$n/trigger",
                            "<?xml version='1.0' encoding='UTF-8'?><IOPortData><outputState>high</outputState></IOPortData>", okMsg = "Alarm output ON") },
                        "Clear alarm" to { a, _ -> a.recAction("PUT", "/ISAPI/System/IO/outputs/$n/trigger",
                            "<?xml version='1.0' encoding='UTF-8'?><IOPortData><outputState>low</outputState></IOPortData>", okMsg = "Alarm output OFF") },
                    )))
                    form(box, FormSpec("Status", "/ISAPI/System/IO/outputs/$n/status", readOnly = true))
                    scheduleSection(box, FormSpec("Arming schedule", "/ISAPI/Event/schedules/outputs/IO-$n", alt = "/ISAPI/Event/schedules/outputs/$n"))
                },
                tab("Exception", Sel("exc", "Exception type") { exceptionTriggers() }) { box, s ->
                    linkageSection(box, "Linkage", "/ISAPI/Event/triggers/${s["exc"]}")
                },
            )),
        )),
        Group("Storage", listOf(
            Page("Record schedule", listOf(
                tab("Record schedule", camSel) { box, s ->
                    scheduleSection(box, FormSpec("Record schedule & advanced", "/ISAPI/ContentMgmt/record/tracks/${cam(s)}01",
                        copyPath = { "/ISAPI/ContentMgmt/record/tracks/${it}01" }))
                },
            )),
            Page("Storage management", listOf(
                tab("HDD management") { box, _ -> hddTab(box) },
                tab("Net HDD", numSel("nas", "Net HDD", 8, "Net HDD")) { box, s ->
                    form(box, FormSpec(null, "/ISAPI/ContentMgmt/Storage/nas/${s["nas"]}"))
                },
                tab("S.M.A.R.T.", hddSel) { box, s -> smartTab(box, s["hdd"]!!) },
                tab("Bad sector detection", hddSel) { box, s -> badSectorTab(box, s["hdd"]!!) },
                tab("Cloud storage") { box, _ ->
                    form(box, FormSpec(null, "/ISAPI/ContentMgmt/channels/1/cloudStorage/1",
                        capPath = "/ISAPI/ContentMgmt/channels/1/cloudStorage/1/capabilities",
                        actions = listOf(testButton("/ISAPI/ContentMgmt/channels/1/cloudStorage/test"))))
                },
            )),
            Page("Advanced", listOf(
                tab("Holiday") { box, _ -> form(box, FormSpec(null, "/ISAPI/System/Holidays")) },
                tab("Other") { box, _ ->
                    form(box, FormSpec("HDD sleeping / overwriting", "/ISAPI/ContentMgmt/Storage/extension"))
                    form(box, FormSpec("Storage", "/ISAPI/ContentMgmt/Storage"))
                },
            )),
        )),
        Group("Vehicle detection", listOf(
            Page("Vehicle detection", listOf(
                tab("Vehicle detection", camSel) { box, s ->
                    val id = cam(s)
                    form(box, FormSpec("Settings", "/ISAPI/Traffic/channels/$id/vehicleDetect", snapshotChannel = sdkChannel(id)))
                    scheduleSection(box, FormSpec("Arming schedule", "/ISAPI/Event/schedules/vehicledetects/vehicledetection-$id"))
                    linkageSection(box, "Linkage method", "/ISAPI/Event/triggers/vehicledetection-$id")
                },
                tab("Picture", camSel) { box, s -> form(box, FormSpec(null, "/ISAPI/Traffic/channels/${cam(s)}/picParam")) },
                tab("Camera", camSel) { box, s -> form(box, FormSpec(null, "/ISAPI/Traffic/channels/${cam(s)}/cameraInfo")) },
            )),
        )),
        Group("VCA", listOf(
            Page("VCA", listOf(
                tab("Behavior analysis", camSel) { box, s ->
                    val id = cam(s)
                    form(box, FormSpec("Rules", "/ISAPI/Intelligent/channels/$id/behaviorRule/1", snapshotChannel = sdkChannel(id)))
                    scheduleSection(box, FormSpec("Schedule", "/ISAPI/Intelligent/channels/$id/behaviorRule/1/schedules"))
                },
                tab("Face capture", camSel) { box, s ->
                    val id = cam(s)
                    form(box, FormSpec("Face capture rule", "/ISAPI/Intelligent/channels/$id/faceRule", snapshotChannel = sdkChannel(id)))
                },
            )),
        )),
    )
}
