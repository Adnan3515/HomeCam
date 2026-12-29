package com.afcam.viewer

import android.app.Application
import android.util.Log
import com.google.gson.JsonParser
import com.videogo.exception.BaseException
import com.videogo.openapi.EZConstants
import com.videogo.openapi.EZGlobalSDK
import com.videogo.openapi.bean.EZCloudRecordFile
import com.videogo.openapi.bean.EZDeviceRecordFile
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * EZVIZ cloud access (what the EZVIZ app does over mobile data), using the official
 * EZVIZ Open Platform SDK for overseas accounts.
 */
object CloudApi {
    private const val TAG = "CloudApi"
    private const val AUTH_URL = "https://openauth.ezvizlife.com"
    /** Used when no AppKey is set, so the player still works for LAN-only use. */
    private const val PLACEHOLDER_KEY = "00000000000000000000000000000000"

    private var initedKey: String? = null
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    val sdk: EZGlobalSDK get() = EZGlobalSDK.getInstance()

    /** (Re)initialises the SDK when the AppKey changes. Safe to call repeatedly. */
    @Synchronized
    fun initSdk(app: Application) {
        val key = Prefs.appKey.ifEmpty { PLACEHOLDER_KEY }
        if (key == initedKey) return
        if (initedKey != null) runCatching { EZGlobalSDK.finiLib() }
        EZGlobalSDK.showSDKLog(BuildConfig.DEBUG)
        EZGlobalSDK.enableP2P(true)
        val ok = EZGlobalSDK.initLib(app, key)
        Log.i(TAG, "initLib ok=$ok sdk=${EZGlobalSDK.getVersion()}")
        initedKey = key
        if (Prefs.apiDomain.isNotEmpty()) runCatching { sdk.setServerUrl(Prefs.apiDomain, AUTH_URL) }
        if (Prefs.accessToken.isNotEmpty()) sdk.setAccessToken(Prefs.accessToken)
    }

    /**
     * Makes sure the SDK has a valid access token. Uses AppKey + AppSecret when present,
     * otherwise the token saved from the EZVIZ sign-in page. Blocking: call off the main thread.
     */
    @Synchronized
    fun ensureToken(): Boolean {
        if (Prefs.workerMode) {
            // A worker's pass comes from the owner; there is nothing here to get another one with.
            if (!WorkerCloud.valid()) { lastError = "Mobile Access Expired. Open AF Cam on the home Wi-Fi to renew it."; return false }
            runCatching { sdk.setServerUrl(Prefs.apiDomain, AUTH_URL) }
            sdk.setAccessToken(Prefs.accessToken)
            return true
        }
        if (Prefs.appKey.isEmpty()) return false
        val now = System.currentTimeMillis()
        if (Prefs.accessToken.isNotEmpty() && Prefs.tokenExpiry > now + 3_600_000) {
            sdk.setAccessToken(Prefs.accessToken)
            return true
        }
        if (Prefs.appSecret.isEmpty()) {
            // Signed in through the EZVIZ login page: the SDK keeps its own token.
            val t = runCatching { sdk.ezAccessToken }.getOrNull()
            if (t != null && !t.accessToken.isNullOrEmpty()) {
                Prefs.accessToken = t.accessToken
                Prefs.tokenExpiry = if (t.expire > now) t.expire else now + 6L * 24 * 3_600_000
                return true
            }
            return Prefs.accessToken.isNotEmpty()
        }
        return fetchToken()
    }

    /** API servers per region. An AppKey only exists in the region it was created in. */
    val REGION_HOSTS = listOf(
        "https://isgpopen.ezvizlife.com",   // Singapore / Asia / Middle East
        "https://ieuopen.ezvizlife.com",    // Europe
        "https://iindiaopen.ezvizlife.com", // India
        "https://iusopen.ezvizlife.com",    // North America
        "https://isaopen.ezvizlife.com",    // South America
        "https://ivnopen.ezvizlife.com",    // Vietnam
        "https://open.ezvizlife.com",       // global
    )

    /**
     * POST /api/lapp/token/get. Tries the last working region first, then every region,
     * so the user doesn't need to know which one their account is in.
     */
    fun fetchToken(): Boolean {
        val hosts = (listOf(Prefs.apiDomain) + REGION_HOSTS).filter { it.isNotEmpty() }.distinct()
        var notFoundEverywhere = true
        for (host in hosts) {
            val body = FormBody.Builder()
                .add("appKey", Prefs.appKey)
                .add("appSecret", Prefs.appSecret)
                .build()
            val req = Request.Builder().url("$host/api/lapp/token/get").post(body).build()
            val json = runCatching {
                http.newCall(req).execute().use { JsonParser.parseString(it.body()?.string().orEmpty()).asJsonObject }
            }.getOrNull() ?: continue
            val code = json.get("code")?.asString
            if (code == "10017") continue          // AppKey not in this region – try the next one
            notFoundEverywhere = false
            if (code != "200") {
                lastError = when (code) {
                    "10030" -> "Cloud Connection Failed. The AppKey And Secret Do Not Match."
                    else -> "Cloud Connection Failed. EZVIZ answered with code $code."
                }
                Log.w(TAG, lastError)
                return false
            }
            val data = json.getAsJsonObject("data")
            Prefs.accessToken = data.get("accessToken").asString
            Prefs.tokenExpiry = data.get("expireTime")?.asLong ?: (System.currentTimeMillis() + 6L * 24 * 3_600_000)
            val domain = data.get("areaDomain")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotEmpty() } ?: host
            Prefs.apiDomain = domain
            runCatching { sdk.setServerUrl(domain, AUTH_URL) }
            sdk.setAccessToken(Prefs.accessToken)
            lastError = ""
            return true
        }
        lastError = if (notFoundEverywhere) "Cloud Connection Failed. Check That The AppKey Is Complete."
            else "Cloud Unavailable. Check The Internet Connection."
        return false
    }

    var lastError: String = ""

    fun signOut() {
        runCatching { sdk.logout() }
        Prefs.accessToken = ""
        Prefs.tokenExpiry = 0
    }

    /** All cameras in the EZVIZ account. Blocking. */
    fun cameras(): List<Camera> {
        if (!ensureToken()) return emptyList()
        val out = mutableListOf<Camera>()
        val devices = sdk.getDeviceList(0, 50)
        for (d in devices) {
            val cams = d.cameraInfoList ?: emptyList()
            for (c in cams) {
                runCatching { c.videoLevel?.videoLevel }.getOrNull()?.let { CamPlayer.levelIs(d.deviceSerial, c.cameraNo, it) }
                out += Camera(
                    index = c.cameraNo,
                    name = c.cameraName ?: "${d.deviceName} ${c.cameraNo}",
                    cloudSerial = d.deviceSerial,
                    cloudCameraNo = c.cameraNo,
                    cloudOnline = d.status == 1,
                    supportPtz = d.isSupportPTZ,
                    supportTalk = d.isSupportTalk() != EZConstants.EZTalkbackCapability.EZTalkbackNoSupport,
                    coverUrl = c.cameraCover,
                )
            }
        }
        lastDevices = devices.map { it.deviceSerial to (it.deviceName ?: it.deviceSerial) }
        return out
    }

    /**
     * Channels of a recorder that have a camera attached, from the EZVIZ open API
     * (relatedIpc / online). Null if EZVIZ didn't say.
     */
    fun linkedChannels(serial: String): Set<Int>? = runCatching {
        if (!ensureToken() || Prefs.apiDomain.isEmpty()) return null
        val body = FormBody.Builder().add("accessToken", Prefs.accessToken).add("deviceSerial", serial).build()
        val req = Request.Builder().url("${Prefs.apiDomain}/api/lapp/device/camera/list").post(body).build()
        val json = http.newCall(req).execute().use { JsonParser.parseString(it.body()?.string().orEmpty()).asJsonObject }
        if (json.get("code")?.asString != "200") return null
        val arr = json.getAsJsonArray("data") ?: return null
        val out = mutableSetOf<Int>()
        var hasFlag = false
        for (e in arr) {
            val o = e.asJsonObject
            val no = o.get("channelNo")?.asInt ?: continue
            val related = o.get("relatedIpc")?.takeIf { !it.isJsonNull }?.asBoolean
            if (related != null) hasFlag = true
            val online = o.get("status")?.takeIf { !it.isJsonNull }?.asInt == 1
            if (related == true || online) out += no
        }
        if (out.isEmpty() && !hasFlag) null else out
    }.getOrNull()

    /** serial -> name for the devices seen in the last [cameras] call. */
    var lastDevices: List<Pair<String, String>> = emptyList()

    /** Set when EZVIZ said this account has no cloud recordings; asked again after a while. */
    private val noCloudFiles = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Recordings on the recorder, then those in EZVIZ's cloud storage. The SDK can't answer both at the same time. */
    fun searchRecords(serial: String, cameraNo: Int, start: Calendar, end: Calendar): List<RecordSegment> {
        ensureToken()
        val out = mutableListOf<RecordSegment>()
        val device = runCatching { sdk.searchRecordFileFromDevice(serial, cameraNo, start, end) }.onFailure { Log.w(TAG, "device record search", it) }
        device.getOrNull()?.forEach { f: EZDeviceRecordFile -> out += RecordSegment(f.startTime, f.stopTime, f, "Recorder") }
        // Most recorders save nothing in the cloud: after an empty answer, that second question waits for half an hour.
        val now = System.currentTimeMillis()
        if (out.isEmpty() || now - (noCloudFiles[serial] ?: 0L) > 30 * 60_000L) {
            val cloud = runCatching { sdk.searchRecordFileFromCloud(serial, cameraNo, start, end) }
            cloud.getOrNull()?.forEach { f: EZCloudRecordFile -> out += RecordSegment(f.startTime, f.stopTime, f, "Cloud") }
            if (cloud.isSuccess && cloud.getOrNull().isNullOrEmpty()) noCloudFiles[serial] = now else if (cloud.isSuccess) noCloudFiles.remove(serial)
            if (out.isEmpty()) device.exceptionOrNull()?.let { throw it }          // not the same as "nothing recorded"
        }
        return out.sortedBy { it.start.timeInMillis }
    }

    fun ptz(serial: String, cameraNo: Int, cmd: EZConstants.EZPTZCommand, start: Boolean) {
        val action = if (start) EZConstants.EZPTZAction.EZPTZActionSTART else EZConstants.EZPTZAction.EZPTZActionSTOP
        sdk.controlPTZ(serial, cameraNo, cmd, action, EZConstants.PTZ_SPEED_DEFAULT)
    }

    fun setArmed(serial: String, armed: Boolean): Boolean = sdk.setDefence(
        serial,
        if (armed) EZConstants.EZDefenceStatus.EZDefence_IPC_OPEN else EZConstants.EZDefenceStatus.EZDefence_IPC_CLOSE
    )

    fun isArmed(serial: String): Boolean? = runCatching { sdk.getDeviceInfo(serial).defence != 0 }.getOrNull()

    fun alarms(page: Int, size: Int): List<AlarmEvent> {
        if (!ensureToken()) return emptyList()
        val end = Calendar.getInstance()
        val start = (end.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -6) }
        return sdk.getAlarmList("", page, size, start, end).map {
            AlarmEvent(
                id = it.alarmId,
                name = it.alarmName ?: "Alarm",
                deviceSerial = it.deviceSerial,
                cameraNo = it.cameraNo,
                time = it.alarmStartTime ?: "",
                picUrl = it.alarmPicUrl,
                encrypted = it.isEncrypt == 1 || it.crypt > 0,
                read = it.isRead == 1,
            )
        }
    }

    fun markRead(ids: List<String>) {
        runCatching { sdk.setAlarmStatus(ids, EZConstants.EZAlarmStatus.EZAlarmStatusRead) }
    }

    /** Downloads (and, if needed, decrypts) an alarm picture. Blocking. */
    fun alarmPicture(ev: AlarmEvent): ByteArray? {
        val url = ev.picUrl ?: return null
        val bytes = http.newCall(Request.Builder().url(url).build()).execute().use { it.body()?.bytes() } ?: return null
        if (!ev.encrypted) return bytes
        val code = Prefs.codeFor(ev.deviceSerial)
        if (code.isEmpty()) return null
        return runCatching { sdk.decryptData(bytes, code) }.getOrNull()
    }

    fun storageStatus(serial: String): String = runCatching {
        sdk.getStorageStatus(serial).joinToString("\n") {
            "Hard Drive ${it.index}: ${it.name ?: ""} ${statusText(it.status)}"
        }
    }.getOrElse { "Unavailable (${errText(it)})" }

    private fun statusText(s: Int) = when (s) {
        0 -> "Normal"; 1 -> "Not Formatted"; 2 -> "Formatting"; else -> "Needs Attention"
    }

    fun errText(t: Throwable): String = when (t) {
        is BaseException -> "error ${t.errorCode}" + (t.message?.let { " – $it" } ?: "")
        else -> t.message ?: t.javaClass.simpleName
    }
}
