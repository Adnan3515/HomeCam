package com.homecam.viewer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Decides whether video comes straight from the recorder (home Wi-Fi) or through the EZVIZ
 * cloud (mobile data / away from home), and switches automatically when the network changes.
 */
object Connection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _route = MutableStateFlow(Route.NONE)
    val route: StateFlow<Route> = _route

    private val _cameras = MutableStateFlow<List<Camera>>(emptyList())
    val cameras: StateFlow<List<Camera>> = _cameras

    private val _status = MutableStateFlow("Starting…")
    val status: StateFlow<String> = _status

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private lateinit var cm: ConnectivityManager
    private var pending: Job? = null

    /** Cameras the user hasn't hidden. */
    fun visible(): List<Camera> = Prefs.arranged(_cameras.value.filter { !Prefs.isHidden(it.index) }) { it.index }

    fun start(ctx: Context) {
        cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refreshSoon()
            override fun onLost(network: Network) = refreshSoon()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val wifiNow = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                if (wifiNow != lastWifi) refreshSoon()
            }
        })
        // Show the last known cameras at once; live video starts as soon as the connection is ready.
        if (_cameras.value.isEmpty() && !Prefs.workerMode) runCatching {
            val json = Prefs.cameraCache
            if (json.isNotEmpty()) _cameras.value = com.google.gson.Gson()
                .fromJson(json, Array<Camera>::class.java).toList()
        }
        refresh()
    }

    @Volatile private var lastWifi: Boolean? = null

    fun onWifi(): Boolean {
        if (!::cm.isInitialized) return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** Re-check after the network has settled for a moment. */
    fun refreshSoon() {
        pending?.cancel()
        pending = scope.launch { delay(1500); refreshNow() }
    }

    fun refresh() {
        pending?.cancel()
        pending = scope.launch { refreshNow() }
    }

    private var cloudJob: Job? = null

    private suspend fun refreshNow() {
        _busy.value = true
        try {
            lastWifi = onWifi()
            val route = pickRoute()
            if (route == Route.LOCAL) {
                // Recorder cameras first (fast, on the LAN); EZVIZ details (alarms, talk) are added afterwards.
                val local = withContext(Dispatchers.IO) { loadCameras(route, includeCloud = false) }
                publish(route, local)
                cloudJob?.cancel()
                if (Prefs.cloudConfigured && !Prefs.workerMode) cloudJob = scope.launch {
                    val merged = loadCameras(route, includeCloud = true)
                    if (_route.value == Route.LOCAL && merged.isNotEmpty()) publish(route, merged)
                }
            } else publish(route, withContext(Dispatchers.IO) { loadCameras(route) })
            if (route == Route.NONE && Prefs.workerMode) {
                _status.value = if (!onWifi()) "Connect to the home Wi-Fi to watch the cameras"
                    else "Recorder not reachable. ${LocalApi.lastError}"
            } else if (route == Route.NONE) {
                _status.value = when {
                    !Prefs.localConfigured && !Prefs.cloudConfigured -> "Open Settings to add your recorder and EZVIZ account"
                    Prefs.mode == ModePref.LOCAL -> "Recorder not reachable. ${LocalApi.lastError}"
                    else -> "No connection. ${CloudApi.lastError}"
                }
            }
        } catch (t: Throwable) {
            _status.value = "Error: ${t.message}"
        } finally {
            _busy.value = false
        }
    }

    private fun publish(route: Route, cams: List<Camera>) {
        _route.value = route
        _cameras.value = cams
        if (cams.isNotEmpty()) runCatching { Prefs.cameraCache = com.google.gson.Gson().toJson(cams) }
    }

    private fun pickRoute(): Route {
        // On mobile data the recorder can't be reached: don't wait for it.
        if (Prefs.workerMode) {
            // Worker phones: home Wi-Fi only, never the cloud.
            return if (onWifi() && LocalApi.reachable() && LocalApi.login() >= 0) Route.LOCAL else Route.NONE
        }
        val lan = onWifi() || Prefs.mode == ModePref.LOCAL
        val localOk = lan && Prefs.localConfigured && LocalApi.reachable() && LocalApi.login() >= 0
        val cloudOk = { Prefs.cloudConfigured && CloudApi.ensureToken() }
        return when (Prefs.mode) {
            ModePref.LOCAL -> if (localOk) Route.LOCAL else Route.NONE
            ModePref.CLOUD -> if (cloudOk()) Route.CLOUD else Route.NONE
            ModePref.AUTO -> when {
                localOk -> Route.LOCAL
                cloudOk() -> Route.CLOUD
                else -> Route.NONE
            }
        }
    }

    /**
     * EZVIZ lists every channel of the recorder (e.g. all 32), even empty ones. Keep only channels
     * that have a camera: the ones seen on the home network, or else the ones EZVIZ says are linked.
     */
    private fun onlyRealCameras(cloud: List<Camera>): List<Camera> {
        val known = Prefs.localChannels
        val nvr = Prefs.nvrCloudSerial
        val names = Prefs.localNames
        val bySerial = cloud.groupBy { it.cloudSerial }
        return bySerial.flatMap { (serial, cams) ->
            if (serial == null || cams.size <= 1) return@flatMap cams
            val keep: Set<Int>? = when {
                serial == nvr && known.isNotEmpty() -> known
                else -> CloudApi.linkedChannels(serial) ?: known.takeIf { it.isNotEmpty() && bySerial.size == 1 }
            }
            val list = if (keep == null) cams else cams.filter { it.cloudCameraNo in keep }
            // Use the recorder's camera names (e.g. "POWER ROOM") instead of EZVIZ's "IPCamera 02".
            if (serial == nvr || bySerial.size == 1) list.map { c -> names[c.cloudCameraNo]?.let { c.copy(name = it) } ?: c } else list
        }
    }

    /**
     * Builds the camera list for [route], merging both sources so each camera knows its
     * LAN channel and its EZVIZ serial (used for features only the cloud has, like alarms).
     */
    /** A worker's cameras: those the recorder lets this user watch (or, if it won't say, those in the QR code). */
    private fun workerCameras(): List<Camera> {
        val fromRecorder = runCatching {
            val r = LocalApi.isapiRaw("GET", "/ISAPI/Security/UserPermission")
            val blocks = Regex("<UserPermission\\b.*?</UserPermission>", RegexOption.DOT_MATCHES_ALL).findAll(r.text).toList()
            if (r.ok && blocks.size == 1) Workers.remoteLiveChannels(blocks[0].value) else null
        }.getOrNull()
        val channels = (fromRecorder ?: Prefs.workerChannels).sorted()
        if (fromRecorder != null && fromRecorder != Prefs.workerChannels) Prefs.workerChannels = fromRecorder
        var names = Workers.workerNames()
        if (channels.any { it !in names }) {
            // Typed codes carry no names: ask the recorder (if this login may read them).
            val got = runCatching { LocalApi.channelNames() }.getOrDefault(emptyMap())
            if (got.isNotEmpty()) {
                names = names + got.filterKeys { it !in names }
                Prefs.workerNamesJson = com.google.gson.Gson().toJson(names.mapKeys { it.key.toString() })
            }
        }
        return channels.map { id ->
            Camera(index = id, name = names[id] ?: "Camera $id", localChannel = LocalApi.sdkChannelFor(id))
        }
    }

    private fun loadCameras(route: Route, includeCloud: Boolean = true): List<Camera> {
        if (Prefs.workerMode) {
            _status.value = if (route == Route.LOCAL) "Worker · ${Prefs.workerName} · home Wi-Fi"
                else "Connect to the home Wi-Fi to watch the cameras"
            return if (route == Route.LOCAL) workerCameras() else emptyList()
        }
        val local = if (route == Route.LOCAL) LocalApi.cameras() else emptyList()
        val cloud = if (includeCloud && Prefs.cloudConfigured) runCatching { CloudApi.cameras() }.getOrElse {
            CloudApi.lastError = CloudApi.errText(it); emptyList()
        } else emptyList()

        if (route == Route.LOCAL && local.isNotEmpty()) {
            // Remember which channels have cameras (and their names) for cloud mode.
            Prefs.localChannels = local.map { it.index }.toSet()
            Prefs.localNames = local.associate { it.index to it.name }
        }
        val merged: List<Camera> = when (route) {
            Route.LOCAL -> {
                val nvrSerial = LocalApi.deviceSerial
                val cloudSerials = cloud.mapNotNull { it.cloudSerial }.distinct()
                // The recorder's EZVIZ serial (9 characters) appears inside its full serial number.
                val linked = cloudSerials.firstOrNull { nvrSerial.contains(it) }
                    ?: cloudSerials.singleOrNull()
                if (linked != null) Prefs.nvrCloudSerial = linked
                local.map { l ->
                    val c = cloud.firstOrNull { it.cloudSerial == linked && it.cloudCameraNo == l.index }
                    if (c != null) l.copy(
                        name = if (l.name.startsWith("Camera ")) c.name else l.name, cloudSerial = c.cloudSerial, cloudCameraNo = c.cloudCameraNo,
                        supportTalk = c.supportTalk, coverUrl = c.coverUrl,
                    ) else l
                }
            }
            Route.CLOUD -> onlyRealCameras(cloud)
            Route.NONE -> emptyList()
        }
        _status.value = when (route) {
            Route.LOCAL -> "Home Wi-Fi · direct to recorder ${Prefs.localIp}"
            Route.CLOUD -> if (onWifi()) "Wi-Fi · via EZVIZ cloud" else "Mobile data · via EZVIZ cloud"
            Route.NONE -> _status.value
        }
        return merged.map { cam ->
            val custom = Prefs.cameraName(cam.index)
            if (custom.isNotEmpty()) cam.copy(name = custom) else cam
        }
    }
}
