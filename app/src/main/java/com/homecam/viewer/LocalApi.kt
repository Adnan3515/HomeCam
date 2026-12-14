package com.homecam.viewer

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.ezviz.hcnetsdk.EZSADPDeviceInfo
import com.hikvision.netsdk.HCNetSDK
import com.hikvision.netsdk.NET_DVR_DEVICEINFO_V30
import com.hikvision.netsdk.NET_DVR_FILECOND
import com.hikvision.netsdk.NET_DVR_FINDDATA_V30
import com.hikvision.netsdk.NET_DVR_IPDEVINFO_V31
import com.hikvision.netsdk.NET_DVR_IPPARACFG_V40
import com.hikvision.netsdk.NET_DVR_PICCFG_V30
import com.hikvision.netsdk.NET_DVR_RECORD_V30
import com.hikvision.netsdk.NET_DVR_RECORD_V40
import com.hikvision.netsdk.NET_DVR_TIME
import com.hikvision.netsdk.PTZCommand
import com.videogo.openapi.EZHCNetDeviceSDK
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Calendar

/**
 * Direct access to the Hikvision recorder on the home network (what Hik-Connect does on
 * Wi-Fi), through Hikvision's HCNetSDK bundled in the EZVIZ SDK. Everything here blocks:
 * call it off the main thread.
 */
object LocalApi {
    private const val TAG = "LocalApi"

    private var sdkReady = false
    private var userId = -1
    private var loginKey = ""
    private var info: NET_DVR_DEVICEINFO_V30? = null
    var lastError = ""
        private set

    /** Serial number reported by the recorder, e.g. "DS-7604NI-K1...J12345678". */
    var deviceSerial: String = ""
        private set

    @Synchronized
    private fun ensureSdk(): HCNetSDK {
        val sdk = HCNetSDK.getInstance()
        if (!sdkReady) {
            sdk.NET_DVR_Init()
            sdk.NET_DVR_SetConnectTime(4000)
            sdk.NET_DVR_SetReconnect(5000, true)
            sdkReady = true
        }
        return sdk
    }

    /** Quick check that the recorder answers on its SDK port. */
    fun reachable(timeoutMs: Int = 1500): Boolean {
        if (!Prefs.localConfigured) return false
        return runCatching {
            Socket().use { it.connect(InetSocketAddress(Prefs.localIp, Prefs.localPort), timeoutMs) }
            true
        }.getOrDefault(false)
    }

    /** Logs in (or reuses the current session). Returns the SDK user id, or -1. */
    @Synchronized
    fun login(): Int {
        val key = "${Prefs.localIp}:${Prefs.localPort}:${Prefs.localUser}:${Prefs.localPassword}"
        if (userId >= 0 && key == loginKey) return userId
        logout()
        val sdk = ensureSdk()
        val dev = NET_DVR_DEVICEINFO_V30()
        val id = sdk.NET_DVR_Login_V30(Prefs.localIp, Prefs.localPort, Prefs.localUser, Prefs.localPassword, dev)
        if (id < 0) {
            val err = sdk.NET_DVR_GetLastError()
            lastError = loginError(err)
            Log.w(TAG, "login failed: $err")
            return -1
        }
        userId = id
        loginKey = key
        info = dev
        deviceSerial = dev.sSerialNumber?.let { String(it).trim { c -> c <= ' ' } } ?: ""
        lastError = ""
        return id
    }

    @Synchronized
    fun logout() {
        if (userId >= 0) runCatching { HCNetSDK.getInstance().NET_DVR_Logout_V30(userId) }
        userId = -1
        loginKey = ""
        info = null
    }

    private fun loginError(code: Int) = when (code) {
        1 -> "Wrong username or password"
        7 -> "Cannot connect to the recorder (check IP / port)"
        153 -> "This user is locked after too many wrong passwords. Wait 30 minutes."
        else -> "Recorder login failed (error $code)"
    }

    /** Camera channels on the recorder. */
    fun cameras(): List<Camera> {
        if (login() < 0) return emptyList()
        val d = info ?: return emptyList()
        val out = mutableListOf<Camera>()
        val analog = d.byChanNum.toInt() and 0xff
        val startA = d.byStartChan.toInt() and 0xff
        val ip = (d.byIPChanNum and 0xff) + (d.byHighDChanNum.toInt() and 0xff) * 256
        val startD = (d.byStartDChan.toInt() and 0xff).let { if (it == 0) 33 else it }
        var index = 1
        for (i in 0 until analog) {
            out += Camera(index = index, name = "Camera $index", localChannel = startA + i, supportPtz = true)
            index++
        }
        // Ask the NVR which IP channels actually have a camera attached (a 32-channel NVR
        // usually has many empty ones), and whether each is online.
        val cfg = runCatching {
            NET_DVR_IPPARACFG_V40().takeIf { ensureSdk().NET_DVR_GetDVRConfig(userId, 1062, 0, it) }
        }.getOrNull()
        // Names and blocked state of every channel in ONE request (instead of two per camera).
        val proxy = proxyChannels()
        for (i in 0 until ip) {
            val chanNo = i + 1
            var online = true
            var blocked = false
            if (cfg != null && i < cfg.struIPChanInfo.size) {
                val ci = cfg.struIPChanInfo[i]
                val ipid = ci.byIPID.toInt() and 0xff
                if (ipid == 0) continue
                online = (ci.byEnable.toInt() and 0xff) != 0
                cfg.struIPDevInfo.getOrNull(ipid - 1)?.let { dev ->
                    rememberDevice(startD + i, dev, (ci.byChannel.toInt() and 0xff).coerceAtLeast(1))
                }
                blocked = proxy?.get(chanNo)?.second?.let { it == BLOCK_PORT } ?: (isBlocked(startD + i) == true)
            }
            out += Camera(
                index = analog + chanNo,
                name = proxy?.get(chanNo)?.first?.takeIf { it.isNotEmpty() } ?: channelName(startD + i) ?: "Camera $chanNo",
                localChannel = startD + i,
                cloudOnline = online || blocked,
                supportPtz = true,
                blocked = blocked,
            )
        }
        return out
    }

    /** ISAPI channel id -> (name, manage port) for all IP cameras, or null if the recorder didn't answer. */
    private fun proxyChannels(): Map<Int, Pair<String, Int?>>? {
        val (ok, xml) = isapi("GET /ISAPI/ContentMgmt/InputProxy/channels")
        if (!ok || !xml.contains("<InputProxyChannel")) return null
        val out = mutableMapOf<Int, Pair<String, Int?>>()
        Regex("<InputProxyChannel\\b.*?</InputProxyChannel>", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { m ->
            val b = m.value
            val id = Regex("<id>(\\d+)</id>").find(b)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            val name = Regex("<name>([^<]*)</name>").find(b)?.groupValues?.get(1)?.let(::xmlUnescape) ?: ""
            out[id] = name to portTag.find(b)?.groupValues?.get(1)?.toIntOrNull()
        }
        return out
    }

    private fun xmlUnescape(v: String) = v.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")

    // ---------------- Direct camera access & blocking ----------------

    /** How to reach the IP camera behind a recorder channel directly (kept in memory only). */
    private class CamDevice(val ip: String, val port: Int, val user: String, val pass: String, val channel: Int)
    private val devices = mutableMapOf<Int, CamDevice>()
    private val directLogins = mutableMapOf<String, Int>()

    private fun ByteArray?.str() = this?.let { b ->
        val n = b.indexOfFirst { it == 0.toByte() }.let { if (it < 0) b.size else it }
        String(b, 0, n, Charsets.UTF_8).trim()
    } ?: ""

    private fun rememberDevice(channel: Int, dev: NET_DVR_IPDEVINFO_V31, devChannel: Int) {
        val ip = dev.struIP?.sIpV4.str()
        if (ip.isEmpty()) return
        devices[channel] = CamDevice(ip, dev.wDVRPort.takeIf { it > 0 } ?: 8000, dev.sUserName.str(), dev.sPassword.str(), devChannel)
    }

    /**
     * Where to get live video for a camera on the LAN: from the recorder normally, or straight
     * from the camera when it is blocked on the recorder. Returns (userId, channel) or null.
     */
    @Synchronized
    fun liveTarget(cam: Camera): Pair<Int, Int>? {
        if (!cam.blocked) return login().takeIf { it >= 0 }?.let { it to cam.localChannel }
        val known = devices[cam.localChannel] ?: run { lastError = "Camera address unknown"; return null }
        val dev = if (known.port == BLOCK_PORT)
            CamDevice(known.ip, Prefs.blockedOriginalPort(isapiChannel(cam.localChannel)) ?: 8000, known.user, known.pass, known.channel)
            else known
        directLogins[dev.ip]?.let { return it to dev.channel }
        val sdk = ensureSdk()
        // Cameras added to the recorder usually share its password; try the stored one first.
        val tries = listOf(dev.user.ifEmpty { "admin" } to dev.pass, Prefs.localUser to Prefs.localPassword)
            .filter { it.second.isNotEmpty() }.distinct()
        for ((u, p) in tries) {
            val id = sdk.NET_DVR_Login_V30(dev.ip, dev.port, u, p, NET_DVR_DEVICEINFO_V30())
            if (id >= 0) { directLogins[dev.ip] = id; return id to dev.channel }
        }
        lastError = "Couldn't log in to the camera directly (${dev.ip}). It may use a different password."
        return null
    }

    /** Camera names by ISAPI id (1 = D1), from the recorder; empty if this login may not read them. */
    fun channelNames(): Map<Int, String> {
        proxyChannels()?.mapValues { it.value.first }?.filterValues { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.let { return it }
        val ids = Prefs.workerChannels.ifEmpty { (1..32).toSet() }
        return ids.mapNotNull { id -> channelName(sdkChannelFor(id))?.let { id to it } }.toMap()
    }

    /** SDK channel number for ISAPI camera id [id] (1 = D1). */
    fun sdkChannelFor(id: Int): Int {
        login()
        val startD = (info?.byStartDChan?.toInt() ?: 33).let { (it and 0xff).takeIf { v -> v != 0 } ?: 33 }
        return startD + id - 1
    }

    /** ISAPI channel number (1 = first IP camera) for a recorder channel. */
    private fun isapiChannel(channel: Int): Int {
        val startD = (info?.byStartDChan?.toInt() ?: 33).let { (it and 0xff).takeIf { v -> v != 0 } ?: 33 }
        return channel - startD + 1
    }

    /** Port the recorder is pointed at while a camera is blocked (nothing listens there). */
    private const val BLOCK_PORT = 8999
    private val portTag = Regex("<managePortNo[^>]*>(\\d+)</managePortNo>")

    /** True if the camera is blocked (recorder pointed at the dead port). Null if unknown. */
    fun isBlocked(channel: Int): Boolean? {
        val (ok, xml) = isapi("GET /ISAPI/ContentMgmt/InputProxy/channels/${isapiChannel(channel)}")
        if (!ok) return null
        return portTag.find(xml)?.groupValues?.get(1)?.toIntOrNull() == BLOCK_PORT
    }

    /** Finds a username/password that opens the camera itself. Proves we can restore it later. */
    private fun cameraLogin(ip: String, port: Int, storedUser: String, storedPass: String): Pair<String, String>? {
        val sdk = ensureSdk()
        // Saved camera password first (entered by the user), then the recorder's. At most 3 tries,
        // to stay well under the camera's wrong-password lockout.
        val tries = listOf(storedUser.ifEmpty { "admin" } to Prefs.cameraPassword(ip), storedUser.ifEmpty { "admin" } to storedPass,
            "admin" to Prefs.localPassword).filter { it.second.isNotEmpty() }.distinct().take(3)
        for ((u, p) in tries) {
            val id = sdk.NET_DVR_Login_V30(ip, port, u, p, NET_DVR_DEVICEINFO_V30())
            if (id >= 0) { sdk.NET_DVR_Logout_V30(id); return u to p }
            lastLoginErr = sdk.NET_DVR_GetLastError()
            Log.w("Block", "camera $ip login attempt failed: error $lastLoginErr")
        }
        return null
    }

    private var lastLoginErr = 0

    /** Set when blocking failed only because the camera's own password is needed. */
    var needsCameraPassword: String? = null
        private set

    private fun xmlEscape(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    /**
     * Blocks / unblocks one camera for every viewer of the recorder. Blocking points the recorder at
     * an unused port for this camera, so the recorder loses it: other phones and the EZVIZ /
     * Hik-Connect apps see it as offline, and it isn't recorded. This app keeps viewing it directly.
     * Unblocking restores the original port. Only this camera's entry changes, and only after the
     * camera's own password has been confirmed, so it can always be restored.
     */
    @Synchronized
    fun setBlocked(cam: Camera, block: Boolean): Boolean {
        if (login() < 0) return false
        val n = isapiChannel(cam.localChannel)
        val path = "/ISAPI/ContentMgmt/InputProxy/channels/$n"
        val (got, xml) = isapi("GET $path")
        if (!got) { lastError = "Couldn't read this camera's settings ($xml)"; Log.w("Block", lastError); return false }
        val ip = Regex("<ipAddress>([^<]+)</ipAddress>").find(xml)?.groupValues?.get(1)
        val user = Regex("<userName>([^<]*)</userName>").find(xml)?.groupValues?.get(1) ?: "admin"
        val portMatch = portTag.find(xml)
        val currentPort = portMatch?.groupValues?.get(1)?.toIntOrNull()
        if (ip == null || portMatch == null || currentPort == null) { lastError = "This camera can't be blocked"; return false }
        if ((currentPort == BLOCK_PORT) == block) return true   // already in the wanted state

        val realPort = if (block) currentPort else Prefs.blockedOriginalPort(n) ?: 8000
        val dev = devices[cam.localChannel]
        needsCameraPassword = null
        val creds = cameraLogin(ip, realPort, user, dev?.pass ?: "") ?: run {
            lastError = when (lastLoginErr) {
                1 -> "This camera has its own password (different from the recorder's). Enter it to continue. Nothing was changed."
                7 -> "The phone can't reach the camera at $ip:$realPort directly. Nothing was changed."
                153 -> "The camera is temporarily locked after wrong passwords. Wait 30 minutes. Nothing was changed."
                else -> "Couldn't log in to the camera (error $lastLoginErr). Nothing was changed."
            }
            if (lastLoginErr == 1) needsCameraPassword = ip
            Log.w("Block", lastError)
            return false
        }
        val newPort = if (block) BLOCK_PORT else realPort
        var newXml = xml.replaceRange(portMatch.range, "<managePortNo>$newPort</managePortNo>")
        // The recorder needs the camera password with any change; it never sends it back to us.
        newXml = newXml.replaceFirst(Regex("<userName>[^<]*</userName>"),
            "<userName>${xmlEscape(creds.first)}</userName><password>${xmlEscape(creds.second)}</password>")
        if (block) Prefs.setBlockedOriginalPort(n, currentPort)
        val (ok, resp) = isapi("PUT $path", newXml)
        if (!ok) { lastError = "The recorder refused the change ($resp). Nothing was changed."; Log.w("Block", lastError); return false }
        if (isBlocked(cam.localChannel) != block) {
            lastError = "The recorder didn't keep the change."; return false
        }
        if (!block) {
            Prefs.setBlockedOriginalPort(n, null)
            directLogins.remove(ip)?.let { ensureSdk().NET_DVR_Logout_V30(it) }
        }
        devices[cam.localChannel]?.let { devices[cam.localChannel] = CamDevice(it.ip, realPort, creds.first, creds.second, it.channel) }
        Log.i("Block", "channel ${cam.localChannel} blocked=$block")
        return true
    }

    // ---------------- ISAPI over the SDK port ----------------

    /** Sends an ISAPI request (e.g. "GET /ISAPI/...") through the SDK connection. Returns (ok, body). */
    fun isapi(request: String, body: String? = null): Pair<Boolean, String> {
        if (login() < 0) return false to LocalApi.lastError
        val sdk = ensureSdk()
        val url = request.toByteArray()
        val input = com.hikvision.netsdk.NET_DVR_XML_CONFIG_INPUT().apply {
            lpRequestUrl = url; dwRequestUrlLen = url.size
            if (body != null) { val b = body.toByteArray(); lpInBuffer = b; dwInBufferSize = b.size }
            dwRecvTimeOut = 8000
        }
        val output = com.hikvision.netsdk.NET_DVR_XML_CONFIG_OUTPUT().apply {
            lpOutBuffer = ByteArray(256 * 1024); dwOutBufferSize = lpOutBuffer.size
            lpStatusBuffer = ByteArray(8 * 1024); dwStatusSize = lpStatusBuffer.size
        }
        val ok = sdk.NET_DVR_STDXMLConfig(userId, input, output)
        val status = String(output.lpStatusBuffer).trim { it <= ' ' || it == '\u0000' }
        val out = if (ok) String(output.lpOutBuffer, 0, output.dwReturnedXMLSize.coerceIn(0, output.lpOutBuffer.size))
            else status.ifEmpty { "error ${sdk.NET_DVR_GetLastError()}" }
        // A PUT can "succeed" at the SDK level while the recorder's reply says it refused.
        if (ok && !request.startsWith("GET")) {
            val code = Regex("<statusCode>(\\d+)</statusCode>").find(status + out)?.groupValues?.get(1)
            val sub = Regex("<subStatusCode>([^<]+)</subStatusCode>").find(status + out)?.groupValues?.get(1)
            Log.w("ISAPI", "$request -> code=$code sub=$sub")
            if (code != null && code != "1") return false to "recorder said ${sub ?: "status $code"}"
        }
        return ok to out
    }

    /** Result of a raw ISAPI call. [code] is the recorder's statusCode (1 = OK, 7 = reboot needed). */
    class IsapiResult(val ok: Boolean, val body: ByteArray, val code: Int?, val message: String) {
        val text get() = String(body, Charsets.UTF_8)
        val rebootNeeded get() = code == 7
    }

    /** Any ISAPI request through the SDK connection, with an optional binary body and a large reply buffer. */
    fun isapiRaw(method: String, path: String, body: ByteArray? = null, outSize: Int = 1024 * 1024, timeoutMs: Int = 15000): IsapiResult {
        if (login() < 0) return IsapiResult(false, ByteArray(0), null, lastError)
        val sdk = ensureSdk()
        val url = "$method $path".toByteArray()
        val input = com.hikvision.netsdk.NET_DVR_XML_CONFIG_INPUT().apply {
            lpRequestUrl = url; dwRequestUrlLen = url.size
            if (body != null) { lpInBuffer = body; dwInBufferSize = body.size }
            dwRecvTimeOut = timeoutMs
        }
        val output = com.hikvision.netsdk.NET_DVR_XML_CONFIG_OUTPUT().apply {
            lpOutBuffer = ByteArray(outSize); dwOutBufferSize = outSize
            lpStatusBuffer = ByteArray(16 * 1024); dwStatusSize = lpStatusBuffer.size
        }
        val ok = sdk.NET_DVR_STDXMLConfig(userId, input, output)
        val status = String(output.lpStatusBuffer).trim { it <= ' ' || it == '\u0000' }
        val n = output.dwReturnedXMLSize.coerceIn(0, outSize)
        val out = if (ok) output.lpOutBuffer.copyOf(n) else ByteArray(0)
        val head = status + (if (n in 1..4096) String(out, Charsets.UTF_8) else "")
        val code = Regex("<statusCode>(\\d+)</statusCode>").find(head)?.groupValues?.get(1)?.toIntOrNull()
        val sub = Regex("<subStatusCode>([^<]+)</subStatusCode>").find(head)?.groupValues?.get(1)
        val err = if (ok) "" else (sub ?: "error ${sdk.NET_DVR_GetLastError()}")
        if (method != "GET") Log.i("ISAPI", "$method ${path.substringBefore('?')} -> ok=$ok code=$code sub=$sub")
        val good = ok && (code == null || code == 1 || code == 7)
        return IsapiResult(good, out, code, if (good) "" else (if (ok) (sub ?: "status $code") else err))
    }

    // ---------------- ISAPI over the recorder's web port (HTTP + digest login) ----------------

    @Volatile private var httpPort = 0

    /** The recorder's web (HTTP) port, read once through the SDK; 80 if unknown. */
    private fun webPort(): Int {
        if (httpPort > 0) return httpPort
        val (ok, xml) = isapi("GET /ISAPI/Security/adminAccesses")
        val port = if (ok) Regex("<protocol>\\s*HTTP\\s*</protocol>\\s*<portNo>(\\d+)</portNo>", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.get(1)?.toIntOrNull() else null
        httpPort = port ?: 80
        return httpPort
    }

    private fun md5(s: String) = java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    /** One raw HTTP/1.1 exchange on the home network. Returns (status, headers, body). */
    private fun httpOnce(method: String, path: String, body: ByteArray?, auth: String?): Triple<Int, Map<String, String>, ByteArray> {
        Socket().use { sock ->
            sock.connect(InetSocketAddress(Prefs.localIp, webPort()), 4000)
            sock.soTimeout = 15000
            val head = StringBuilder("$method $path HTTP/1.1\r\nHost: ${Prefs.localIp}\r\nConnection: close\r\n")
            if (auth != null) head.append("Authorization: $auth\r\n")
            if (body != null) head.append("Content-Type: application/xml; charset=UTF-8\r\nContent-Length: ${body.size}\r\n")
            head.append("\r\n")
            val out = sock.getOutputStream()
            out.write(head.toString().toByteArray()); if (body != null) out.write(body); out.flush()
            val raw = sock.getInputStream().readBytes()
            val split = (0 until raw.size - 3).firstOrNull { raw[it] == '\r'.code.toByte() && raw[it + 1] == '\n'.code.toByte() &&
                raw[it + 2] == '\r'.code.toByte() && raw[it + 3] == '\n'.code.toByte() } ?: return Triple(0, emptyMap(), ByteArray(0))
            val lines = String(raw, 0, split, Charsets.ISO_8859_1).split("\r\n")
            val status = lines.first().split(" ").getOrNull(1)?.toIntOrNull() ?: 0
            val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
            var data = raw.copyOfRange(split + 4, raw.size)
            if (headers["transfer-encoding"]?.contains("chunked", true) == true) {
                val o = java.io.ByteArrayOutputStream(); var i = 0
                while (i < data.size) {
                    val e = (i until data.size - 1).firstOrNull { data[it] == '\r'.code.toByte() && data[it + 1] == '\n'.code.toByte() } ?: break
                    val n = String(data, i, e - i).trim().substringBefore(';').toIntOrNull(16) ?: break
                    if (n == 0) break
                    o.write(data, e + 2, minOf(n, data.size - e - 2)); i = e + 2 + n + 2
                }
                data = o.toByteArray()
            }
            return Triple(status, headers, data)
        }
    }

    /**
     * ISAPI through the recorder's web port with the saved admin login (HTTP digest), like its web page.
     * Used for changes the SDK connection refuses (users and their permissions).
     */
    fun httpIsapi(method: String, path: String, body: ByteArray? = null): IsapiResult = runCatching {
        var (status, headers, data) = httpOnce(method, path, body, null)
        if (status == 401) {
            val ch = headers["www-authenticate"] ?: ""
            fun p(k: String) = Regex("$k=\"([^\"]*)\"").find(ch)?.groupValues?.get(1) ?: ""
            val realm = p("realm"); val nonce = p("nonce"); val opaque = p("opaque")
            val qop = if (ch.contains("qop")) "auth" else ""
            val cnonce = md5(System.nanoTime().toString()).take(16); val nc = "00000001"
            val ha1 = md5("${Prefs.localUser}:$realm:${Prefs.localPassword}"); val ha2 = md5("$method:$path")
            val resp = if (qop.isNotEmpty()) md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2") else md5("$ha1:$nonce:$ha2")
            val auth = StringBuilder("Digest username=\"${Prefs.localUser}\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$path\", algorithm=MD5, response=\"$resp\"")
            if (qop.isNotEmpty()) auth.append(", qop=$qop, nc=$nc, cnonce=\"$cnonce\"")
            if (opaque.isNotEmpty()) auth.append(", opaque=\"$opaque\"")
            val r = httpOnce(method, path, body, auth.toString()); status = r.first; data = r.third
        }
        val text = String(data, Charsets.UTF_8)
        val code = Regex("<statusCode>(\\d+)</statusCode>").find(text)?.groupValues?.get(1)?.toIntOrNull()
        val sub = Regex("<subStatusCode>([^<]+)</subStatusCode>").find(text)?.groupValues?.get(1)
        Log.i("ISAPI", "HTTP $method ${path.substringBefore('?')} -> $status code=$code sub=$sub")
        val good = status in 200..299 && (code == null || code == 1 || code == 7)
        val msg = when {
            good -> ""
            status == 401 -> "the recorder refused the admin login"
            sub != null -> sub
            else -> "HTTP $status"
        }
        IsapiResult(good, data, code, msg)
    }.getOrElse { IsapiResult(false, ByteArray(0), null, "web port: ${it.javaClass.simpleName}") }

    /** Logs in to one camera directly. Returns its SDK user id, or -1 with [lastError] set. */
    private fun cameraSession(ip: String, port: Int, user: String, pass: String): Int {
        val sdk = ensureSdk()
        val id = sdk.NET_DVR_Login_V30(ip, port, user, pass, NET_DVR_DEVICEINFO_V30())
        if (id < 0) {
            val err = sdk.NET_DVR_GetLastError()
            lastError = when (err) {
                1 -> "Wrong camera password"
                7 -> "Can't reach the camera at $ip:$port"
                153 -> "The camera is locked after wrong passwords - wait 30 minutes"
                else -> "Couldn't log in to the camera (error $err)"
            }
        }
        return id
    }

    /** An ISAPI request sent straight to one camera (not through the recorder). */
    fun cameraIsapi(ip: String, port: Int, user: String, pass: String, method: String, path: String, body: String? = null): IsapiResult {
        val uid = synchronized(this) { cameraSession(ip, port, user, pass) }
        if (uid < 0) return IsapiResult(false, ByteArray(0), null, lastError)
        val sdk = ensureSdk()
        try {
            val url = "$method $path".toByteArray()
            val input = com.hikvision.netsdk.NET_DVR_XML_CONFIG_INPUT().apply {
                lpRequestUrl = url; dwRequestUrlLen = url.size
                if (body != null) { val b = body.toByteArray(); lpInBuffer = b; dwInBufferSize = b.size }
                dwRecvTimeOut = 15000
            }
            val output = com.hikvision.netsdk.NET_DVR_XML_CONFIG_OUTPUT().apply {
                lpOutBuffer = ByteArray(512 * 1024); dwOutBufferSize = lpOutBuffer.size
                lpStatusBuffer = ByteArray(16 * 1024); dwStatusSize = lpStatusBuffer.size
            }
            val ok = sdk.NET_DVR_STDXMLConfig(uid, input, output)
            val status = String(output.lpStatusBuffer).trim { it <= ' ' || it == '\u0000' }
            val n = output.dwReturnedXMLSize.coerceIn(0, output.lpOutBuffer.size)
            val out = if (ok) output.lpOutBuffer.copyOf(n) else ByteArray(0)
            val head = status + (if (n in 1..4096) String(out, Charsets.UTF_8) else "")
            val code = Regex("<statusCode>(\\d+)</statusCode>").find(head)?.groupValues?.get(1)?.toIntOrNull()
            val sub = Regex("<subStatusCode>([^<]+)</subStatusCode>").find(head)?.groupValues?.get(1)
            if (method != "GET") Log.i("ISAPI", "camera $method ${path.substringBefore('?')} -> ok=$ok code=$code sub=$sub")
            val good = ok && (code == null || code == 1 || code == 7)
            return IsapiResult(good, out, code, if (good) "" else (sub ?: if (ok) "status $code" else "error ${sdk.NET_DVR_GetLastError()}"))
        } finally {
            sdk.NET_DVR_Logout_V30(uid)
        }
    }

    /** Checks a camera login without changing anything. Null when it works, else the reason. */
    fun checkCameraLogin(ip: String, port: Int, user: String, pass: String): String? {
        val uid = synchronized(this) { cameraSession(ip, port, user, pass) }
        if (uid < 0) return lastError
        ensureSdk().NET_DVR_Logout_V30(uid)
        return null
    }

    /** Uploads a firmware file to one camera. Null on success, or an error message. */
    fun upgradeCamera(ip: String, port: Int, user: String, pass: String, path: String, progress: (Int) -> Unit): String? {
        val uid = synchronized(this) { cameraSession(ip, port, user, pass) }
        if (uid < 0) return lastError
        val sdk = ensureSdk()
        try {
            val h = sdk.NET_DVR_Upgrade(uid, path)
            if (h < 0) return "The camera refused the upgrade (error ${sdk.NET_DVR_GetLastError()})"
            try {
                val deadline = System.currentTimeMillis() + 15 * 60_000L
                while (System.currentTimeMillis() < deadline) {
                    Thread.sleep(1500)
                    progress(sdk.NET_DVR_GetUpgradeProgress(h).coerceIn(0, 100))
                    when (sdk.NET_DVR_GetUpgradeState(h)) {
                        1 -> { sdk.NET_DVR_RebootDVR(uid); return null }
                        3 -> return "Upgrade failed"
                        4 -> return "Network problem during the upgrade"
                        5 -> return "This firmware file is for a different camera model or language"
                    }
                }
                return "The upgrade is taking very long"
            } finally { sdk.NET_DVR_CloseUpgradeHandle(h) }
        } finally { sdk.NET_DVR_Logout_V30(uid) }
    }

    /** ISAPI id (1 = first IP camera) for an SDK channel number. */
    fun isapiId(channel: Int): Int = isapiChannel(channel)

    /** A JPEG snapshot of a camera taken by the recorder, or null. */
    fun snapshot(channel: Int): ByteArray? {
        if (login() < 0) return null
        val sdk = ensureSdk()
        val buf = ByteArray(3 * 1024 * 1024)
        val ret = com.hikvision.netsdk.INT_PTR()
        for (size in listOf(0xff, 2, 0)) {
            val para = com.hikvision.netsdk.NET_DVR_JPEGPARA().apply { wPicSize = size; wPicQuality = 1 }
            if (sdk.NET_DVR_CaptureJPEGPicture_NEW(userId, channel, para, buf, buf.size, ret) && ret.iValue > 0)
                return buf.copyOf(ret.iValue)
        }
        return null
    }

    /** Uploads a firmware file to the recorder. Returns null on success, or an error message. */
    fun upgradeFirmware(path: String, progress: (Int) -> Unit): String? {
        if (login() < 0) return lastError
        val sdk = ensureSdk()
        val h = sdk.NET_DVR_Upgrade(userId, path)
        if (h < 0) return "The recorder refused the upgrade (error ${sdk.NET_DVR_GetLastError()})"
        try {
            val deadline = System.currentTimeMillis() + 20 * 60_000L
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(1500)
                progress(sdk.NET_DVR_GetUpgradeProgress(h).coerceIn(0, 100))
                when (sdk.NET_DVR_GetUpgradeState(h)) {
                    1 -> return null
                    2 -> continue
                    3 -> return "Upgrade failed"
                    4 -> return "Network problem during the upgrade - check the recorder's screen"
                    5 -> return "This firmware file is for a different model or language version - nothing was changed"
                }
            }
            return "The upgrade is taking very long - check the recorder's screen"
        } finally {
            sdk.NET_DVR_CloseUpgradeHandle(h)
        }
    }

    // ---------------- Storage ----------------

    /** Days the recorder keeps this camera's recordings (0 = until the disk is full). Null if unknown. */
    fun retentionDays(channel: Int): Int? {
        if (login() < 0) return null
        val v40 = NET_DVR_RECORD_V40()
        return if (ensureSdk().NET_DVR_GetDVRConfig(userId, 1008, channel, v40)) v40.dwRecorderDuration else null
    }

    /**
     * Sets how many days of recordings the recorder keeps for [channel]; older recordings of this
     * camera are deleted automatically by the recorder. 0 = keep until the disk is full.
     */
    fun setRetentionDays(channel: Int, days: Int): Boolean {
        if (login() < 0) return false
        val sdk = ensureSdk()
        val v40 = NET_DVR_RECORD_V40()
        if (!sdk.NET_DVR_GetDVRConfig(userId, 1008, channel, v40)) {
            lastError = "Couldn't read recording settings (error ${sdk.NET_DVR_GetLastError()})"; return false
        }
        v40.dwRecorderDuration = days
        if (!sdk.NET_DVR_SetDVRConfig(userId, 1009, channel, v40)) {
            lastError = "Recorder refused the change (error ${sdk.NET_DVR_GetLastError()})"; return false
        }
        return retentionDays(channel) == days
    }

    /** The camera's expiry in hours, from the record track's Duration (P{d}DT{h}H); 0 = never, null = unknown. */
    fun expiryHours(channel: Int): Int? {
        val (ok, xml) = isapi("GET /ISAPI/ContentMgmt/record/tracks/${isapiId(channel)}01")
        if (!ok) return null
        val m = Regex("<Duration>\\s*P(\\d+)D(?:T(\\d+)H)?").find(xml) ?: return null
        return m.groupValues[1].toInt() * 24 + (m.groupValues[2].toIntOrNull() ?: 0)
    }

    /**
     * Tries to make the recorder keep only [hours] hours of this camera (its web page only offers whole days,
     * but the setting itself is stored as days + hours). Returns true only if the recorder kept the value.
     */
    fun setExpiryHours(channel: Int, hours: Int): Boolean {
        val path = "/ISAPI/ContentMgmt/record/tracks/${isapiId(channel)}01"
        val (ok, xml) = isapi("GET $path")
        if (!ok || !xml.contains("<Duration>")) { lastError = "Couldn't read the recording settings"; return false }
        val body = xml.replace(Regex("<Duration>[^<]*</Duration>"), "<Duration>P${hours / 24}DT${hours % 24}H</Duration>")
        val (put, msg) = isapi("PUT $path", body)
        if (!put) { lastError = msg; return false }
        return expiryHours(channel) == hours
    }

    fun diskCount(): Int = info?.byDiskNum?.toInt()?.and(0xff) ?: 0

    /**
     * Formats ALL hard disks in the recorder – erases every recording of every camera.
     * Reports progress (0–100) through [progress]. Blocking. Returns null on success or an error.
     */
    fun formatAllDisks(progress: (Int) -> Unit): String? {
        if (login() < 0) return LocalApi.lastError
        val sdk = ensureSdk()
        val h = sdk.NET_DVR_FormatDisk(userId, 0xff)
        if (h < 0) return "Recorder refused to format (error ${sdk.NET_DVR_GetLastError()})"
        try {
            val cur = com.hikvision.netsdk.INT_PTR(); val pos = com.hikvision.netsdk.INT_PTR(); val st = com.hikvision.netsdk.INT_PTR()
            val deadline = System.currentTimeMillis() + 30 * 60_000L
            while (System.currentTimeMillis() < deadline) {
                if (!sdk.NET_DVR_GetFormatProgress(h, cur, pos, st)) return "Lost contact while formatting (error ${sdk.NET_DVR_GetLastError()})"
                progress(pos.iValue.coerceIn(0, 100))
                when (st.iValue) {
                    1 -> return null                         // done
                    2 -> return "The recorder reported a disk error while formatting"
                    3 -> return "Network problem while formatting – check the recorder's screen"
                }
                Thread.sleep(1000)
            }
            return "Formatting is taking very long – check the recorder's screen"
        } finally {
            sdk.NET_DVR_CloseFormatHandle(h)
        }
    }

    /** The name set on the recorder for a channel (shown in its on-screen display). */
    private fun channelName(channel: Int): String? = runCatching {
        val pic = NET_DVR_PICCFG_V30()
        if (!ensureSdk().NET_DVR_GetDVRConfig(userId, 1002, channel, pic)) return null
        val raw = pic.sChanName ?: return null
        val len = raw.indexOfFirst { it == 0.toByte() }.let { if (it < 0) raw.size else it }
        String(raw, 0, len, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun currentUserId() = userId

    /** Recording segments for [channel] between [start] and [end]. */
    fun searchRecords(channel: Int, start: Calendar, end: Calendar): List<RecordSegment> {
        if (login() < 0) return emptyList()
        val sdk = ensureSdk()
        val cond = NET_DVR_FILECOND().apply {
            lChannel = channel
            dwFileType = 0xff   // all recording types
            dwIsLocked = 0xff
            dwUseCardNo = 0
            struStartTime = start.toDvr()
            struStopTime = end.toDvr()
        }
        val handle = sdk.NET_DVR_FindFile_V30(userId, cond)
        if (handle < 0) {
            lastError = "Search failed (error ${sdk.NET_DVR_GetLastError()})"
            return emptyList()
        }
        val out = mutableListOf<RecordSegment>()
        try {
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                val data = NET_DVR_FINDDATA_V30()
                when (sdk.NET_DVR_FindNextFile_V30(handle, data)) {
                    1000 -> out += RecordSegment(
                        data.struStartTime.toCal(), data.struStopTime.toCal(), null,
                        fileType(data.byFileType.toInt() and 0xff)
                    )
                    1002 -> Thread.sleep(50)         // still searching
                    else -> break                    // 1001 none, 1003 no more, 1004 error
                }
            }
        } finally {
            sdk.NET_DVR_FindClose_V30(handle)
        }
        return out.sortedBy { it.start.timeInMillis }
    }

    /** Total length (ms) of all recordings of [channel] still on the disk, or null if the search failed. */
    fun recordedMs(channel: Int): Long? = recordedInfo(channel)?.first

    /**
     * What is left for [channel]: total length (ms), the earliest file END time and the latest file END time
     * (0 if none). The recorder removes a file only when its end is older than the expiry time.
     */
    fun recordedInfo(channel: Int): Triple<Long, Long, Long>? {
        val start = Calendar.getInstance().apply { set(2000, 0, 1, 0, 0, 0) }
        lastError = ""
        val segs = searchRecords(channel, start, Calendar.getInstance())
        if (segs.isEmpty() && lastError.startsWith("Search failed")) return null
        // Clips can overlap (e.g. motion inside continuous), so merge them before adding up.
        var total = 0L; var curS = -1L; var curE = -1L
        for (sg in segs.sortedBy { it.start.timeInMillis }) {
            val s = sg.start.timeInMillis; val e = sg.end.timeInMillis
            if (curE < 0 || s > curE) { if (curE > curS) total += curE - curS; curS = s; curE = e }
            else if (e > curE) curE = e
        }
        if (curE > curS) total += curE - curS
        return Triple(
            total,
            segs.minOfOrNull { it.end.timeInMillis } ?: 0L,
            segs.maxOfOrNull { it.end.timeInMillis } ?: 0L,
        )
    }

    private fun fileType(t: Int) = when (t) {
        0 -> "Continuous"; 1 -> "Motion"; 2 -> "Alarm"; 3 -> "Alarm | Motion"
        4 -> "Alarm & Motion"; 5 -> "Command"; 6 -> "Manual"; else -> "Event"
    }

    /** Pan/tilt/zoom. [dir] is one of "up","down","left","right","zoom_in","zoom_out". */
    fun ptz(channel: Int, dir: String, start: Boolean): Boolean {
        if (login() < 0) return false
        val cmd = when (dir) {
            "up" -> PTZCommand.TILT_UP
            "down" -> PTZCommand.TILT_DOWN
            "left" -> PTZCommand.PAN_LEFT
            "right" -> PTZCommand.PAN_RIGHT
            "zoom_in" -> PTZCommand.ZOOM_IN
            "zoom_out" -> PTZCommand.ZOOM_OUT
            "focus_near" -> PTZCommand.FOCUS_NEAR
            "focus_far" -> PTZCommand.FOCUS_FAR
            else -> return false
        }
        return ensureSdk().NET_DVR_PTZControl_Other(userId, channel, cmd, if (start) 0 else 1)
    }

    /**
     * Whether the recorder is set to record [channel] (its recording schedule is enabled).
     * Returns null if it can't be read.
     */
    fun isRecordingEnabled(channel: Int): Boolean? {
        if (login() < 0) return null
        val sdk = ensureSdk()
        val v40 = NET_DVR_RECORD_V40()
        if (sdk.NET_DVR_GetDVRConfig(userId, 1008, channel, v40)) return v40.dwRecord != 0
        val v30 = NET_DVR_RECORD_V30()
        if (sdk.NET_DVR_GetDVRConfig(userId, 1004, channel, v30)) return v30.dwRecord != 0
        lastError = "Couldn't read recording setting (error ${sdk.NET_DVR_GetLastError()})"
        return null
    }

    /**
     * Turns recording for [channel] on or off on the recorder. Only the on/off flag changes;
     * the recording schedule (continuous / motion, times) is kept. Returns true when the
     * recorder confirms the new state.
     */
    fun setRecordingEnabled(channel: Int, on: Boolean): Boolean {
        if (login() < 0) return false
        val sdk = ensureSdk()
        val flag = if (on) 1 else 0
        val v40 = NET_DVR_RECORD_V40()
        val ok = if (sdk.NET_DVR_GetDVRConfig(userId, 1008, channel, v40)) {
            v40.dwRecord = flag
            sdk.NET_DVR_SetDVRConfig(userId, 1009, channel, v40)
        } else {
            val v30 = NET_DVR_RECORD_V30()
            sdk.NET_DVR_GetDVRConfig(userId, 1004, channel, v30) &&
                run { v30.dwRecord = flag; sdk.NET_DVR_SetDVRConfig(userId, 1005, channel, v30) }
        }
        if (!ok) {
            val err = sdk.NET_DVR_GetLastError()
            lastError = when (err) {
                23 -> "This recorder doesn't allow changing recording this way"
                else -> "Recorder refused the change (error $err)"
            }
            return false
        }
        return isRecordingEnabled(channel) == on
    }

    fun reboot(): Boolean = login() >= 0 && ensureSdk().NET_DVR_RebootDVR(userId)

    fun describe(): String {
        val d = info ?: return "Not connected"
        val ip = (d.byIPChanNum and 0xff) + (d.byHighDChanNum.toInt() and 0xff) * 256
        return "Serial: $deviceSerial\nAnalog channels: ${d.byChanNum.toInt() and 0xff}\n" +
            "IP channels: $ip\nDisks: ${d.byDiskNum.toInt() and 0xff}"
    }

    /**
     * Finds Hikvision / EZVIZ devices on the Wi-Fi network (SADP broadcast, like the SADP tool).
     */
    fun scan(ctx: Context, millis: Long = 4000): List<EZSADPDeviceInfo> {
        ensureSdk()
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("homecam-sadp").apply { setReferenceCounted(false); acquire() }
        val found = linkedMapOf<String, EZSADPDeviceInfo>()
        try {
            val api = EZHCNetDeviceSDK.getInstance()
            api.startLocalSearch { dev -> synchronized(found) { found[dev.deviceSerial ?: dev.localIp] = dev } }
            Thread.sleep(millis)
            api.stopLocalSearch()
        } catch (t: Throwable) {
            Log.w(TAG, "scan", t)
        } finally {
            lock.release()
        }
        return synchronized(found) { found.values.toList() }
    }

    private fun Calendar.toDvr() = NET_DVR_TIME().also {
        it.dwYear = get(Calendar.YEAR); it.dwMonth = get(Calendar.MONTH) + 1; it.dwDay = get(Calendar.DAY_OF_MONTH)
        it.dwHour = get(Calendar.HOUR_OF_DAY); it.dwMinute = get(Calendar.MINUTE); it.dwSecond = get(Calendar.SECOND)
    }

    private fun NET_DVR_TIME.toCal(): Calendar = Calendar.getInstance().apply {
        set(dwYear, dwMonth - 1, dwDay, dwHour, dwMinute, dwSecond); set(Calendar.MILLISECOND, 0)
    }
}
