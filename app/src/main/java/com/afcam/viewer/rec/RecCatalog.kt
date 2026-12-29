package com.afcam.viewer.rec

import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.R
import com.afcam.viewer.ui.note
import com.afcam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Every recorder settings page, laid out like the recorder's own web page. */
object RecCatalog {

    // ---------- choices for the drop-downs ----------

    /** (ISAPI id, "MAIN ROAD (Channel 1)") for each camera on the recorder. */
    fun cameras(): List<Pair<Int, String>> = Connection.cameras.value.filter { it.hasLocal }
        .map { LocalApi.isapiId(it.localChannel) to "${it.name} (Channel ${LocalApi.isapiId(it.localChannel)})" }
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
    private val streamSel = Sel("stream", "Stream") { listOf("01" to "Main Stream (HD)", "02" to "Sub Stream (SD)") }
    private val hddSel = Sel("hdd", "Hard Drive") { hdds().map { it to "Hard Drive $it" } }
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
            scheduleSection(box, FormSpec("Detection Schedule", schedule(id), copyPath = schedule))
            linkageSection(box, "Actions", trigger(id))
        }

    private fun syncTime(a: RecPageActivity, d: Doc) {
        val now = Date()
        val tz = SimpleDateFormat("XXX", Locale.US).format(now)
        val local = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(now) + tz
        d.leaves().firstOrNull { it.name == "timeMode" }?.let { d.change(it, "manual") }
        d.leaves().firstOrNull { it.name == "localTime" }?.let { d.change(it, local) }
        a.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { d.save() }
            if (!r.ok) { a.failed("Time Not Changed", r); return@launch }
            a.toast("Device Time Updated")
            a.build()
        }
    }

    private fun testButton(path: String): Pair<String, (RecPageActivity, Doc) -> Unit> = "Test" to { a, d ->
        a.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", path, d.serialize(), timeoutMs = 30000) }
            if (r.ok) a.toast("Test Passed") else a.failed("Test Failed", r)
        }
    }

    private const val PROXY = "/ISAPI/ContentMgmt/InputProxy/channels"

    // ---------- the menu ----------

    val groups: List<Group> = listOf(
        Group("System", listOf(
            Page("System Settings", R.drawable.ic_recorder, listOf(
                tab("Device Information") { box, _ ->
                    form(box, FormSpec("Device Information", "/ISAPI/System/deviceInfo", editable = setOf("deviceName", "telecontrolID")))
                },
                tab("Device Time") { box, _ ->
                    form(box, FormSpec("Device Time", "/ISAPI/System/time", actions = listOf("Use Phone Time" to ::syncTime)))
                    form(box, FormSpec("Time Server", "/ISAPI/System/time/ntpServers/1", capPath = "/ISAPI/System/time/ntpServers/capabilities"))
                },
                tab("RS-485") { box, _ -> form(box, FormSpec("RS-485", "/ISAPI/System/Serial/ports/1")) },
                tab("Monitor Output") { box, _ ->
                    form(box, FormSpec("Video Outputs", "/ISAPI/System/Video/outputs"))
                    form(box, FormSpec("On-Screen Menu", "/ISAPI/System/Video/Menu/1"))
                },
            )),
            Page("Maintenance", R.drawable.ic_settings, listOf(
                tab("Maintenance") { box, _ -> maintenanceTab(box) },
                tab("Firmware Update") { box, _ -> firmwareTab(box) },
                tab("Logs") { box, _ -> logTab(box) },
                tab("Diagnostics") { box, _ ->
                    form(box, FormSpec("Network Usage", "/ISAPI/System/Network/resourceStatistics?format=json", readOnly = true))
                    form(box, FormSpec("Debug To USB Drive", "/ISAPI/ContentMgmt/Storage/externalDevice/USB?format=json"))
                    form(box, FormSpec("Capture Packets To USB Drive", "/ISAPI/ContentMgmt/Storage/externalDevice/USB/capturePackage?format=json"))
                },
            )),
            Page("Security", R.drawable.ic_shield, listOf(
                tab("Authentication") { box, _ ->
                    form(box, FormSpec("RTSP Authentication", "/ISAPI/Security/RTSPCertificate"))
                    form(box, FormSpec("Web Authentication", "/ISAPI/Security/webCertificate"))
                },
                tab("SSH") { box, _ -> form(box, FormSpec("SSH", "/ISAPI/System/Network/ssh")) },
                tab("Camera Activation") { box, _ ->
                    box.addView(note("The password the recorder gives to new cameras it activates. Use 8 to 16 characters of at least two kinds."))
                    form(box, FormSpec("Camera Activation Password", "/ISAPI/Security/IPCActivatePasswd"))
                },
            )),
            Page("Recorder Users", R.drawable.ic_people, listOf(
                tab("Users") { box, _ ->
                    usersTab(box, RECORDER_USERS, "Users")
                    form(box, FormSpec("Password Reset Email", "/ISAPI/Security/email/parameter?format=json"))
                },
                tab("Signed In Now") { box, _ ->
                    form(box, FormSpec("Signed In Now", "/ISAPI/Security/onlineUser", readOnly = true,
                        actions = listOf("Reload" to { a, _ -> a.build() })))
                },
            )),
        )),
        Group("Network", listOf(
            Page("Basic Network", R.drawable.ic_network, listOf(
                tab("TCP/IP") { box, _ ->
                    form(box, FormSpec("Network Interface", "/ISAPI/System/Network/interfaces/1",
                        warn = "Changing the IP Address, Gateway or DHCP can disconnect the recorder from AF Cam, Hik-Connect and EZVIZ. " +
                            "After changing the IP Address, also change it in Settings, Recorder Connection."))
                },
                tab("DDNS") { box, _ -> form(box, FormSpec("DDNS", "/ISAPI/System/Network/DDNS/1", capPath = "/ISAPI/System/Network/DDNS/capabilities")) },
                tab("PPPoE") { box, _ -> form(box, FormSpec("PPPoE", "/ISAPI/System/Network/PPPoE/1")) },
                tab("Ports") { box, _ ->
                    form(box, FormSpec("Ports", "/ISAPI/Security/adminAccesses",
                        warn = "Changing the server port (8000) disconnects AF Cam until the Port is also changed in Settings, Recorder Connection."))
                },
                tab("Port Mapping") { box, _ ->
                    form(box, FormSpec("UPnP", "/ISAPI/System/Network/UPnP"))
                    form(box, FormSpec("Port Mapping Status", "/ISAPI/System/Network/UPnP/ports/status", readOnly = true))
                },
            )),
            Page("Advanced Network", R.drawable.ic_cloud, listOf(
                tab("Platform Access") { box, _ -> platformAccessTab(box) },
                tab("Email") { box, _ ->
                    form(box, FormSpec("Email", "/ISAPI/System/Network/mailing", actions = listOf(testButton("/ISAPI/System/Network/mailing/test"))))
                },
                tab("Integration") { box, _ ->
                    form(box, FormSpec("ONVIF", "/ISAPI/System/Network/Integrate"))
                    usersTab(box, ONVIF_USERS, "ONVIF Users")
                },
                tab("SNMP") { box, _ -> form(box, FormSpec("SNMP", "/ISAPI/System/Network/SNMP")) },
                tab("802.1X") { box, _ -> form(box, FormSpec("802.1X", "/ISAPI/System/Network/interfaces/1/ieee802.1x")) },
                tab("Log Server") { box, _ ->
                    form(box, FormSpec("Log Server", "/ISAPI/System/logServer", actions = listOf(testButton("/ISAPI/System/logServer/test"))))
                },
                tab("Other") { box, _ ->
                    form(box, FormSpec("Alarm Host", "/ISAPI/Event/notification/alarmCenter/1"))
                    form(box, FormSpec("Network Options", "/ISAPI/System/Network/extension"))
                },
            )),
        )),
        Group("Cameras", listOf(
            Page("IP Cameras", R.drawable.ic_live, listOf(
                tab("IP Cameras") { box, _ -> ipCameraTab(box) },
                tab("Custom Protocols", numSel("proto", "Protocol", 16, "Custom Protocol")) { box, s ->
                    form(box, FormSpec("Custom Protocol ${s["proto"]}", "/ISAPI/ContentMgmt/InputProxy/customProtocols/${s["proto"]}"))
                },
            )),
        )),
        Group("Video / Image", listOf(
            Page("Video And Audio", R.drawable.ic_playback, listOf(
                tab("Video", camSel, streamSel) { box, s ->
                    val st = s["stream"]!!
                    form(box, FormSpec("Video", "/ISAPI/ContentMgmt/StreamingProxy/channels/${cam(s)}$st",
                        copyPath = { "/ISAPI/ContentMgmt/StreamingProxy/channels/$it$st" }))
                },
                tab("Stream Information", camSel) { box, s ->
                    form(box, FormSpec("Stream Information", "/ISAPI/Streaming/channels/${cam(s)}01/dualVCA"))
                },
                tab("Channel Zero") { box, _ ->
                    form(box, FormSpec("Channel Zero", "/ISAPI/ContentMgmt/ZeroVideo/channels/1"))
                    form(box, FormSpec("Channel Zero Encoding", "/ISAPI/ContentMgmt/ZeroStreaming/channels/101"))
                },
            )),
            Page("Image", R.drawable.ic_image, listOf(
                tab("Picture", camSel) { box, s ->
                    form(box, FormSpec("Picture", "/ISAPI/ContentMgmt/ImageProxy/channels/${cam(s)}",
                        copyPath = { "/ISAPI/ContentMgmt/ImageProxy/channels/$it" }))
                },
                tab("OSD", camSel) { box, s ->
                    form(box, FormSpec("Text On Video", "$PROXY/${cam(s)}/video/overlays", copyPath = { "$PROXY/$it/video/overlays" }))
                },
                tab("Privacy Mask", camSel) { box, s ->
                    val id = cam(s)
                    form(box, FormSpec("Privacy Mask", "$PROXY/$id/video/privacyMask"))
                    form(box, FormSpec("Mask Areas", "$PROXY/$id/video/privacyMask/regions", snapshotChannel = sdkChannel(id)))
                },
            )),
        )),
        Group("Events", listOf(
            Page("Event Detection", R.drawable.ic_alarm, listOf(
                eventTab("Motion", { "$PROXY/$it/video/motionDetection" },
                    { "/ISAPI/Event/schedules/motionDetections/VMD_video$it" }, { "/ISAPI/Event/triggers/VMD-$it" }),
                eventTab("Video Tampering", { "$PROXY/$it/video/tamperDetection" },
                    { "/ISAPI/Event/schedules/tamperDetections/Tamperdetection_video$it" }, { "/ISAPI/Event/triggers/tamper-$it" }),
                eventTab("Video Loss", { "$PROXY/$it/video/videoLoss" },
                    { "/ISAPI/Event/schedules/videolosses/Videoloss_video$it" }, { "/ISAPI/Event/triggers/videoloss-$it" }),
                tab("Alarm Input", Sel("in", "Alarm Input") { alarmInputs().map { it to "Alarm Input $it" } }) { box, s ->
                    val n = s["in"]!!
                    form(box, FormSpec("Settings", "/ISAPI/System/IO/inputs/$n"))
                    scheduleSection(box, FormSpec("Detection Schedule", "/ISAPI/Event/schedules/inputs/IO-$n", alt = "/ISAPI/Event/schedules/inputs/$n"))
                    linkageSection(box, "Actions", "/ISAPI/Event/triggers/IO-$n")
                },
                tab("Alarm Output", Sel("out", "Alarm Output") { alarmOutputs().map { it to "Alarm Output $it" } }) { box, s ->
                    val n = s["out"]!!
                    form(box, FormSpec("Settings", "/ISAPI/System/IO/outputs/$n", actions = listOf(
                        "Start Alarm" to { a, _ -> a.recAction("PUT", "/ISAPI/System/IO/outputs/$n/trigger",
                            "<?xml version='1.0' encoding='UTF-8'?><IOPortData><outputState>high</outputState></IOPortData>", okMsg = "Alarm Output On") },
                        "Stop Alarm" to { a, _ -> a.recAction("PUT", "/ISAPI/System/IO/outputs/$n/trigger",
                            "<?xml version='1.0' encoding='UTF-8'?><IOPortData><outputState>low</outputState></IOPortData>", okMsg = "Alarm Output Off") },
                    )))
                    form(box, FormSpec("Status", "/ISAPI/System/IO/outputs/$n/status", readOnly = true))
                    scheduleSection(box, FormSpec("Output Schedule", "/ISAPI/Event/schedules/outputs/IO-$n", alt = "/ISAPI/Event/schedules/outputs/$n"))
                },
                tab("Recorder Problems", Sel("exc", "Problem") { exceptionTriggers() }) { box, s ->
                    linkageSection(box, "Actions", "/ISAPI/Event/triggers/${s["exc"]}")
                },
            )),
            Page("Vehicle Detection", R.drawable.ic_filter, listOf(
                tab("Vehicle Detection", camSel) { box, s ->
                    val id = cam(s)
                    form(box, FormSpec("Settings", "/ISAPI/Traffic/channels/$id/vehicleDetect", snapshotChannel = sdkChannel(id)))
                    scheduleSection(box, FormSpec("Detection Schedule", "/ISAPI/Event/schedules/vehicledetects/vehicledetection-$id"))
                    linkageSection(box, "Actions", "/ISAPI/Event/triggers/vehicledetection-$id")
                },
                tab("Picture", camSel) { box, s -> form(box, FormSpec("Picture", "/ISAPI/Traffic/channels/${cam(s)}/picParam")) },
                tab("Camera", camSel) { box, s -> form(box, FormSpec("Camera", "/ISAPI/Traffic/channels/${cam(s)}/cameraInfo")) },
            )),
            Page("Smart Detection", R.drawable.ic_person, listOf(
                tab("Behavior", camSel) { box, s ->
                    val id = cam(s)
                    form(box, FormSpec("Rules", "/ISAPI/Intelligent/channels/$id/behaviorRule/1", snapshotChannel = sdkChannel(id)))
                    scheduleSection(box, FormSpec("Detection Schedule", "/ISAPI/Intelligent/channels/$id/behaviorRule/1/schedules"))
                },
                tab("Face Capture", camSel) { box, s ->
                    val id = cam(s)
                    form(box, FormSpec("Face Capture", "/ISAPI/Intelligent/channels/$id/faceRule", snapshotChannel = sdkChannel(id)))
                },
            )),
        )),
        Group("Storage", listOf(
            Page("Recording Schedule", R.drawable.ic_calendar, listOf(
                tab("Recording Schedule", camSel) { box, s ->
                    scheduleSection(box, FormSpec("Recording Schedule", "/ISAPI/ContentMgmt/record/tracks/${cam(s)}01",
                        copyPath = { "/ISAPI/ContentMgmt/record/tracks/${it}01" }))
                },
            )),
            Page("Hard Drives", R.drawable.ic_storage, listOf(
                tab("Hard Drives") { box, _ -> hddTab(box) },
                tab("Drive Health", hddSel) { box, s -> smartTab(box, s["hdd"]!!) },
                tab("Bad Sectors", hddSel) { box, s -> badSectorTab(box, s["hdd"]!!) },
                tab("Network Drives", numSel("nas", "Network Drive", 8, "Network Drive")) { box, s ->
                    form(box, FormSpec("Network Drive ${s["nas"]}", "/ISAPI/ContentMgmt/Storage/nas/${s["nas"]}"))
                },
                tab("Cloud Storage") { box, _ ->
                    form(box, FormSpec("Cloud Storage", "/ISAPI/ContentMgmt/channels/1/cloudStorage/1",
                        capPath = "/ISAPI/ContentMgmt/channels/1/cloudStorage/1/capabilities",
                        actions = listOf(testButton("/ISAPI/ContentMgmt/channels/1/cloudStorage/test"))))
                },
            )),
            Page("Storage Options", R.drawable.ic_settings, listOf(
                tab("Holidays") { box, _ -> form(box, FormSpec("Holidays", "/ISAPI/System/Holidays")) },
                tab("Options") { box, _ ->
                    form(box, FormSpec("Sleep And Overwrite", "/ISAPI/ContentMgmt/Storage/extension"))
                    form(box, FormSpec("Storage", "/ISAPI/ContentMgmt/Storage"))
                },
            )),
        )),
    )
}
