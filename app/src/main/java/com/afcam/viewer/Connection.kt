package com.afcam.viewer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
 * cloud (mobile data / away from home), and follows when the phone really changes to another network.
 *
 * The network itself is never chosen for its speed. While the phone is on the home Wi-Fi, the recorder is reached
 * over it, however slow it is, also when Android prefers mobile data because that Wi-Fi has no or bad internet.
 */
object Connection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _route = MutableStateFlow(Route.NONE)
    val route: StateFlow<Route> = _route

    private val _cameras = MutableStateFlow<List<Camera>>(emptyList())
    val cameras: StateFlow<List<Camera>> = _cameras

    private val _status = MutableStateFlow("Checking The Available Connection.")
    val status: StateFlow<String> = _status

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private lateinit var cm: ConnectivityManager
    private lateinit var app: android.app.Application
    private var pending: Job? = null

    /** Cameras the user hasn't hidden. */
    fun visible(): List<Camera> = Prefs.arranged(_cameras.value.filter { !Prefs.isHidden(it.index) }) { it.index }

    fun start(ctx: Context) {
        app = ctx.applicationContext as android.app.Application
        cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = networkIs(network, caps)
            override fun onLost(network: Network) { current = null; networkGone() }
        })
        // Wi-Fi also when it isn't the phone's main connection.
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        val new = wifi != network; wifi = network
                        if (new && _route.value != Route.LOCAL && cm.activeNetwork != network) refreshSoon()
                    }
                    override fun onLost(network: Network) {
                        if (wifi != network) return
                        wifi = null
                        if (cm.boundNetworkForProcess == network) cm.bindProcessToNetwork(null)
                        networkGone()
                    }
                })
        }
        // Show the last known cameras at once; live video starts as soon as the connection is ready.
        if (_cameras.value.isEmpty() && !Prefs.workerMode) runCatching {
            val json = Prefs.cameraCache
            if (json.isNotEmpty()) _cameras.value = com.google.gson.Gson()
                .fromJson(json, Array<Camera>::class.java).toList()
        }
        refresh()
        startWorkerRecheck()
        startRetrying()
    }

    /** The Wi-Fi the phone is connected to, even if Android uses mobile data for the internet. */
    @Volatile private var wifi: Network? = null
    @Volatile private var current: Network? = null
    /** The network a route was last looked for on. */
    @Volatile private var checked: Network? = null

    private val _restored = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** The network is back after an interruption: waiting cameras may start at once. */
    val restored: kotlinx.coroutines.flow.SharedFlow<Unit> = _restored

    private fun networkIs(network: Network, caps: NetworkCapabilities) {
        current = network
        val wifiNow = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        // Android reports every change of the signal here; only another network, or a return, matters.
        if (network == checked && wifiNow == lastWifi) {
            if (interrupted) { pending?.cancel(); backAgain() }
        } else if (checked != null) { checked = network; lastWifi = wifiNow; NetPerf.networkChanged(); refreshSoon() }
    }

    @Volatile private var interrupted = false
    private fun backAgain() { if (interrupted) { interrupted = false; _restored.tryEmit(Unit) } }

    /**
     * Short interruptions are common with weak Wi-Fi: the route is kept for a while, so the same cameras continue when
     * the same network comes back. Only then is it looked for again.
     */
    private fun networkGone() {
        interrupted = true
        pending?.cancel()
        pending = scope.launch { delay(8_000); refreshNow() }
    }

    /** The network that [route] needs is there (it may still be slow). */
    fun networkUp(route: Route) = if (!::cm.isInitialized) true else if (route == Route.LOCAL) onWifi() || (Prefs.mode == ModePref.LOCAL && !Prefs.workerMode) else online()

    /** Without a connection: tries again by itself while the app is open, less often the longer it takes. */
    private fun startRetrying() = scope.launch {
        var wait = 5_000L
        while (true) {
            delay(wait)
            val open = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            if (_route.value != Route.NONE || !(Prefs.localConfigured || Prefs.cloudConfigured)) { wait = 5_000L; continue }
            if (open && !_busy.value && pending?.isActive != true && !LocalApi.loginRejected) { refresh(); wait = (wait * 3 / 2).coerceAtMost(30_000L) }
        }
    }

    /** The recorder's address belongs to the Wi-Fi this phone is on, so this is the home network. */
    private fun atHome(): Boolean = runCatching {
        val net = wifi ?: cm.activeNetwork ?: return false
        if (cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return false
        cm.getLinkProperties(net)?.linkAddresses.orEmpty().any { sameSubnet(Prefs.localIp, it.address.address, it.prefixLength) }
    }.getOrDefault(false)

    /** Sends this app's traffic over the home Wi-Fi while Android uses mobile data for everything else. Never past a VPN. */
    private fun holdWifi(): Boolean {
        val w = wifi ?: return false
        val main = cm.getNetworkCapabilities(current ?: return false) ?: return false
        if (!main.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || main.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || !atHome()) return false
        return cm.bindProcessToNetwork(w)
    }

    private const val WIFI_FIRST = "Connect this phone to the home Wi-Fi to view the cameras."
    private const val UNREACHABLE = "Recorder Unavailable. Check That This Phone Is On The Home Wi-Fi."
    private fun online() = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    @Volatile private var lastWifi: Boolean? = null

    fun onWifi(): Boolean {
        if (!::cm.isInitialized) return false
        if (wifi != null) return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** Re-check after the network has settled for a moment. */
    fun refreshSoon() {
        pending?.cancel()
        pending = scope.launch { delay(400); refreshNow() }
    }

    fun refresh() {
        pending?.cancel()
        pending = scope.launch { refreshNow() }
    }

    private var cloudJob: Job? = null

    private suspend fun refreshNow() {
        _busy.value = true
        try {
            checked = current ?: cm.activeNetwork
            lastWifi = cm.getNetworkCapabilities(checked)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val route = pickRoute()
            val before = _route.value
            if (before != Route.NONE && route != before) NetPerf.networkChanged()
            // Video starts now, with the cameras known from last time; the list is brought up to date meanwhile.
            if (route != Route.NONE && route != before && !Prefs.workerMode) known(route).takeIf { it.isNotEmpty() }?.let { publish(route, it, early = true) }
            if (route == Route.LOCAL) {
                val local = withContext(Dispatchers.IO) { loadLocal() }
                publish(route, if (local.isEmpty() && !Prefs.workerMode) known(route) else local)
                // EZVIZ details (alarms, talk) change rarely, and the video doesn't need them.
                val due = local.any { !it.hasCloud } || System.currentTimeMillis() - cloudAt > 6 * 3_600_000L
                if (due && Prefs.cloudConfigured && !Prefs.workerMode && cloudJob?.isActive != true) cloudJob = scope.launch {
                    delay(4_000)
                    val end = System.currentTimeMillis() + 60_000
                    while (NetPerf.holdBackground && NetPerf.profile == Profile.LOW && System.currentTimeMillis() < end) delay(2_000)
                    val cloud = loadCloud()
                    if (cloud.isNotEmpty()) cloudAt = System.currentTimeMillis()
                    if (_route.value == Route.LOCAL && cloud.isNotEmpty()) publish(route, mergeCloud(_cameras.value, cloud))
                }
            } else if (route == Route.CLOUD) {
                Prefs.nvrCloudSerial.takeIf { it.isNotEmpty() }?.let { s -> scope.launch { runCatching { CloudApi.sdk.startP2PPreconnect(s) } } }
                val cloud = withContext(Dispatchers.IO) { loadCloud() }
                // No answer this time: keep the cameras that are already showing.
                if (cloud.isNotEmpty() || _cameras.value.none { it.hasCloud }) publish(route, if (Prefs.workerMode) cloud else named(onlyRealCameras(cloud)))
                _status.value = if (onWifi()) "Connected through EZVIZ over Wi-Fi." else "Connected through EZVIZ over mobile data."
            } else publish(route, emptyList())
            if (route != Route.NONE) backAgain()
            if (route == Route.NONE && Prefs.workerMode) {
                _status.value = if (LocalApi.loginRejected) "Worker Access Revoked. Ask The Owner For A New Code."
                    else if (WorkerCloud.grant != null && !WorkerCloud.valid()) "Mobile Access Expired. Connect to the home Wi-Fi while the owner has AF Cam open."
                    else if (WorkerCloud.grant != null && !online()) "Phone Is Offline. Turn On Wi-Fi Or Mobile Data."
                    else if (!onWifi()) WIFI_FIRST
                    else UNREACHABLE
            } else if (route == Route.NONE) {
                _status.value = when {
                    !Prefs.localConfigured && !Prefs.cloudConfigured -> "Recorder Not Set Up. Add It In Settings."
                    onWifi() && atHome() && Prefs.mode == ModePref.AUTO && Prefs.localConfigured && !LocalApi.loginRejected ->
                        "Recorder Unavailable On This Wi-Fi. Trying Again." + if (Prefs.cloudConfigured) " AF Cam stays on the home network. To use EZVIZ instead, choose Cloud Connection." else ""
                    !online() -> "Phone Is Offline. Turn On Wi-Fi Or Mobile Data."
                    Prefs.localConfigured && LocalApi.loginRejected && (onWifi() || Prefs.mode == ModePref.LOCAL) -> "Recorder Login Failed. Check The Username And Password."
                    Prefs.mode == ModePref.LOCAL -> UNREACHABLE
                    !Prefs.cloudConfigured -> "$UNREACHABLE Cloud Connection is not set up."
                    else -> CloudApi.lastError.ifEmpty { "Cloud Connection Failed. Check Your EZVIZ Setup." }
                }
            }
        } catch (t: Throwable) {
            _status.value = "Connection Failed. Try Again."
        } finally {
            _busy.value = false
        }
    }

    private var cloudAt = 0L

    /** [early] = the list of last time, shown until the current one is there. */
    private fun publish(route: Route, cams: List<Camera>, early: Boolean = false) {
        // The list first: whoever sees the new route must find cameras that belong to it.
        _cameras.value = cams
        _route.value = route
        if (route != Route.NONE) Prefs.lastConnected = System.currentTimeMillis()
        if (cams.isNotEmpty() && !early) runCatching {
            val json = com.google.gson.Gson().toJson(cams)
            Prefs.cameraCache = json
            if (!Prefs.workerMode) Prefs.saveCameraList(route, json)
        }
    }

    private fun known(route: Route): List<Camera> = runCatching {
        com.google.gson.Gson().fromJson(Prefs.cameraList(route), Array<Camera>::class.java).toList()
            .filter { if (route == Route.LOCAL) it.hasLocal else it.hasCloud }
    }.getOrDefault(emptyList())

    /** Logged in, with a session the recorder still knows. */
    private fun freshLogin(): Boolean { LocalApi.renewDeadSession(); return LocalApi.login() >= 0 }

    private fun pickRoute(): Route {
        // On mobile data the recorder can't be reached: don't wait for it.
        val lan = onWifi() || (Prefs.mode == ModePref.LOCAL && !Prefs.workerMode)
        val home = lan && atHome()
        val held = home && holdWifi()
        if (!held && cm.boundNetworkForProcess != null) cm.bindProcessToNetwork(null)
        // A weak signal needs more time, not another route. Elsewhere one short try is enough.
        val waits = if (home || _route.value == Route.LOCAL) listOf(1_500, 3_000, 5_000) else listOf(1_500)
        val localOk = lan && Prefs.localConfigured && waits.any { LocalApi.reachable(it) } && freshLogin()
        if (held && !localOk) cm.bindProcessToNetwork(null)
        // Worker phones: the home Wi-Fi, and elsewhere only with Mobile Access. Not after the recorder refused the login.
        if (Prefs.workerMode) return when {
            onWifi() && localOk -> Route.LOCAL
            home || LocalApi.loginRejected || !WorkerCloud.valid() || !online() -> Route.NONE
            else -> { CloudApi.initSdk(app); if (CloudApi.ensureToken()) Route.CLOUD else Route.NONE }
        }
        val cloudOk = { Prefs.cloudConfigured && CloudApi.ensureToken() }
        return when (Prefs.mode) {
            ModePref.LOCAL -> if (localOk) Route.LOCAL else Route.NONE
            ModePref.CLOUD -> if (cloudOk()) Route.CLOUD else Route.NONE
            ModePref.AUTO -> when {
                localOk -> Route.LOCAL
                // At home the recorder only doesn't answer: say so, don't quietly go through the internet.
                home && Prefs.localConfigured && !LocalApi.loginRejected -> Route.NONE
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

    /** What the recorder allows this worker right now: (live channels, playback channels); null = it won't say. */
    private fun workerPermissions(): Pair<Set<Int>, Set<Int>>? = runCatching {
        fun mine(xml: String) = Regex("<UserPermission\\b.*?</UserPermission>", RegexOption.DOT_MATCHES_ALL).findAll(xml).toList().singleOrNull()?.value
        val doc = LocalApi.isapiRaw("GET", "/ISAPI/Security/UserPermission").takeIf { it.ok }?.let { mine(it.text) } ?: return null
        val live = Workers.remoteLiveChannels(doc) ?: return null
        live to (Workers.remotePlaybackChannels(doc) ?: emptySet())
    }.getOrNull()

    /**
     * Worker phones: asks the recorder again what this worker may see, so a camera or playback the owner took
     * away stops while the app is open. Returns the channels whose playback is still allowed.
     */
    fun recheckWorker(): Set<Int> {
        if (!Prefs.workerMode) return emptySet()
        if (_route.value == Route.CLOUD) { if (!WorkerCloud.valid()) refresh(); return Prefs.workerPlayChannels }
        LocalApi.renewDeadSession()
        if (!onWifi() || LocalApi.login() < 0) {
            if (LocalApi.loginRejected) Prefs.workerPlayChannels = emptySet()
            if (_route.value != Route.NONE) refresh()
            return Prefs.workerPlayChannels
        }
        val cams = workerCameras()
        if (_route.value == Route.LOCAL && cams != _cameras.value) publish(Route.LOCAL, cams)
        return Prefs.workerPlayChannels
    }

    private fun startWorkerRecheck() {
        scope.launch(Dispatchers.IO) {
            while (true) {
                delay(30_000)
                val open = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                if (Prefs.workerMode && open && _route.value != Route.NONE) runCatching { recheckWorker() }
            }
        }
    }

    /** A worker's cameras: those the recorder lets this user watch (or, if it won't say, those in the QR code). */
    private fun workerCameras(): List<Camera> {
        val allowed = workerPermissions()
        val fromRecorder = allowed?.first
        val channels = (fromRecorder ?: Prefs.workerChannels).sorted()
        if (fromRecorder != null && fromRecorder != Prefs.workerChannels) Prefs.workerChannels = fromRecorder
        // Playback: from the same document, or else by asking the recorder for each camera.
        val before = Prefs.workerPlayChannels
        val play = allowed?.second ?: channels.filter { LocalApi.mayPlayBack(LocalApi.sdkChannelFor(it)) ?: (it in before) }.toSet()
        if (play != before) Prefs.workerPlayChannels = play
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

    /** The recorder's cameras, with the EZVIZ details known from before. */
    private fun loadLocal(): List<Camera> {
        if (Prefs.workerMode) { _status.value = "Connected Directly"; return workerCameras() }
        val local = LocalApi.cameras()
        if (local.isNotEmpty()) {
            // Remember which channels have cameras (and their names) for cloud mode.
            Prefs.localChannels = local.map { it.index }.toSet()
            Prefs.localNames = local.associate { it.index to it.name }
        }
        val old = known(Route.LOCAL).associateBy { it.index }
        _status.value = "Connected directly to the recorder at ${Prefs.localIp}."
        return named(local.map { l -> old[l.index]?.takeIf { it.hasCloud }?.let { l.with(it) } ?: l })
    }

    private fun loadCloud(): List<Camera> = if (Prefs.workerMode) WorkerCloud.cameras() else runCatching { CloudApi.cameras() }.getOrElse { CloudApi.lastError = CloudApi.errText(it); emptyList() }

    private fun Camera.with(c: Camera) = copy(
        name = if (name.startsWith("Camera ")) c.name else name, cloudSerial = c.cloudSerial, cloudCameraNo = c.cloudCameraNo,
        supportTalk = c.supportTalk, coverUrl = c.coverUrl,
    )

    private fun mergeCloud(local: List<Camera>, cloud: List<Camera>): List<Camera> {
        val serials = cloud.mapNotNull { it.cloudSerial }.distinct()
        // The recorder's EZVIZ serial (9 characters) appears inside its full serial number.
        val linked = serials.firstOrNull { LocalApi.deviceSerial.contains(it) } ?: serials.singleOrNull()
        if (linked != null) Prefs.nvrCloudSerial = linked
        return named(local.map { l -> cloud.firstOrNull { it.cloudSerial == linked && it.cloudCameraNo == l.index }?.let { l.with(it) } ?: l })
    }

    private fun named(cams: List<Camera>) = cams.map { cam ->
        val custom = Prefs.cameraName(cam.index)
        if (custom.isNotEmpty()) cam.copy(name = custom) else cam
    }
}
