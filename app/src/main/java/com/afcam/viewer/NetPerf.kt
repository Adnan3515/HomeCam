package com.afcam.viewer

import android.content.Context
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Measures how well the network in use carries video, and tells the players how to use it best. It never chooses
 * or changes the network. It works only while a video is open (or its settings page is shown).
 *
 * Packet loss can't be read through the Hikvision and EZVIZ SDKs; its effect, pictures standing still, is measured.
 */
object NetPerf {
    data class Snapshot(
        val profile: Profile = Profile.HIGH,
        /** Data arriving now, and the most seen lately, in kbit/s. */
        val kbps: Int = 0, val bestKbps: Int = 0,
        val latencyMs: Int? = null,
        val playing: Int = 0, val hd: Boolean? = null, val fps: Int = 0,
        /** The last video: time until its first picture, and how often and how long it stood still. */
        val startMs: Long = 0, val freezes: Int = 0, val frozenMs: Long = 0,
        val buffering: Boolean = false, val playback: Boolean = false,
    )
    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val players = LinkedHashSet<CamPlayer>()
    private var job: Job? = null
    private var pages = 0
    private var wifiLock: WifiManager.WifiLock? = null
    private lateinit var app: Context

    /** Small camera windows start in order, as many at once as the network carries well. */
    val gate = StartGate { profile.tilesAtOnce }
    private val backoff = HashMap<Boolean, HdBackoff>()
    private fun hd(route: Route) = backoff.getOrPut(route == Route.LOCAL) { HdBackoff() }

    private fun now() = SystemClock.elapsedRealtime()
    fun init(ctx: Context) { app = ctx.applicationContext }

    val profile get() = if (Prefs.dataSaver) Profile.LOW else _state.value.profile
    val watching get() = players.isNotEmpty()
    /** A video is open: work that isn't needed now waits, so the video gets the whole network. */
    val holdBackground get() = watching && Prefs.pauseBackground

    // ---- quality ----

    /** Quality a large video starts with. */
    fun startHd(route: Route): Boolean = when {
        !Prefs.preferHd || Prefs.dataSaver -> false
        !Prefs.autoQuality -> true
        else -> profile == Profile.HIGH && (route == Route.LOCAL || _state.value.latencyMs != null) && hd(route).allowed(now())
    }
    fun mayGoUp(route: Route) = Prefs.preferHd && !Prefs.dataSaver && profile != Profile.LOW && hd(route).allowed(now())
    fun hdFailed(route: Route) = hd(route).failed(now())
    fun hdProven(route: Route) = hd(route).proven()

    // ---- what the players report (main thread) ----

    private val freezes = ArrayDeque<Pair<Long, Long>>()

    fun opened(p: CamPlayer) { if (players.add(p)) run() }
    fun closed(p: CamPlayer) { if (players.remove(p) && players.isEmpty()) { lock(false); _state.value = _state.value.copy(kbps = 0, playing = 0, fps = 0, buffering = false) } }
    fun started(ms: Long) { _state.value = _state.value.copy(startMs = ms, freezes = 0, frozenMs = 0); Log.i("NetPerf", "first picture after $ms ms, ${_state.value.profile}") }
    fun froze(ms: Long) {
        freezes += now() to ms
        _state.value = _state.value.let { it.copy(freezes = it.freezes + 1, frozenMs = it.frozenMs + ms) }
    }
    /** Another network, or another way to the recorder: old measurements say nothing about it. */
    fun networkChanged() { scope.launch { freezes.clear(); backoff.clear(); _state.value = Snapshot(playing = _state.value.playing) } }

    /** The settings page wants fresh numbers while it is open. */
    fun page(open: Boolean) { pages += if (open) 1 else -1; if (open) run() }

    private fun run() {
        if (job?.isActive == true) return
        job = scope.launch {
            var rx = TrafficStats.getUidRxBytes(android.os.Process.myUid()); var at = now(); var n = 0
            val recent = ArrayDeque<Int>()
            while (isActive && (players.isNotEmpty() || pages > 0)) {
                lock(players.isNotEmpty())
                if (n++ % 20 == 0) launch { val l = latency(); _state.value = _state.value.copy(latencyMs = l) }
                delay(1000)
                val r = TrafficStats.getUidRxBytes(android.os.Process.myUid()); val t = now()
                val kbps = if (r < rx || rx < 0) 0 else ((r - rx) * 8 / (t - at).coerceAtLeast(1)).toInt()
                rx = r; at = t
                recent += kbps; if (recent.size > 60) recent.removeFirst()
                while (freezes.isNotEmpty() && t - freezes.first().first > 60_000) freezes.removeFirst()
                val run = players.filter { it.state == CamPlayer.State.PLAYING }
                val k = players.size.coerceAtLeast(1)          // several cameras stopping together count once
                val s = _state.value
                _state.value = s.copy(
                    profile = if (players.isEmpty()) s.profile else ProfileRule.pick(s.latencyMs, freezes.sumOf { it.second } / k, freezes.size / k, Connection.route.value == Route.LOCAL),
                    kbps = kbps, bestKbps = recent.max(), playing = run.size, hd = run.firstOrNull()?.isHd ?: s.hd,
                    fps = run.sumOf { it.takeFps() } / run.size.coerceAtLeast(1), buffering = run.any { it.buffering }, playback = run.any { it.isPlayback },
                )
            }
            lock(false)
        }
    }

    /** Time to reach the recorder (home network) or the EZVIZ server (cloud), in ms. */
    private suspend fun latency(): Int? = withContext(Dispatchers.IO) {
        when (Connection.route.value) {
            Route.LOCAL -> LocalApi.latency()
            Route.CLOUD -> runCatching {
                val host = java.net.URI(Prefs.apiDomain).host
                val a = InetSocketAddress(host, 443)           // the name is looked up before the clock starts
                val t = now(); Socket().use { it.connect(a, 4000) }; (now() - t).toInt()
            }.getOrNull()
            Route.NONE -> null
        }
    }

    /** While watching over Wi-Fi, the phone's Wi-Fi power saving is off: it adds delay and gaps, most of all with a weak signal. */
    private fun lock(on: Boolean) {
        if (!::app.isInitialized) return
        if (on && Connection.onWifi()) {
            if (wifiLock == null) wifiLock = runCatching {
                @Suppress("DEPRECATION")
                (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(
                    if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "afcam-video").apply { setReferenceCounted(false) }
            }.getOrNull()
            runCatching { wifiLock?.let { if (!it.isHeld) it.acquire() } }
        } else runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
    }
}

/** Recording lists that were already asked for, so dates and cameras can be changed without waiting again. In memory only. */
object Records {
    private class Entry(val at: Long, val list: Any)
    private val map = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    private const val OLD_DAY_MS = 30 * 60_000L
    private const val TODAY_MS = 45_000L

    fun clear() = map.clear()

    /** The answer for [key] if it is recent enough, or else a new one from [load] (kept unless null = failed). */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: String, growing: Boolean, load: () -> T?): T? {
        map[key]?.let { if (SystemClock.elapsedRealtime() - it.at < (if (growing) TODAY_MS else OLD_DAY_MS)) return it.list as T }
        return load()?.also { if (map.size > 400) map.clear(); map[key] = Entry(SystemClock.elapsedRealtime(), it) }
    }
}
