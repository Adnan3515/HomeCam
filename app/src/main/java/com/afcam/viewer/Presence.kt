package com.afcam.viewer

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/**
 * Who is using AF Cam. There is no server: while a worker's app is open on the home Wi-Fi it sends a small
 * encrypted message ([PresenceCodec]) every 10 seconds, and the owner's app listens while it is open.
 * Nothing runs when the app is closed.
 */
object Presence {
    /** What the owner's phone knows about one worker's phone. Times are on the owner's clock. */
    data class Seen(
        val lastSeen: Long = 0, val lastActive: Long = 0, val state: String = "", val activity: String = "",
        val device: String = "", val os: String = "", val app: String = "", val ip: String = "", val ts: Long = 0,
    )

    private const val TAG = "Presence"
    private const val PORT = 47654
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context
    private var job: Job? = null
    @Volatile private var socket: DatagramSocket? = null
    private val session = java.util.UUID.randomUUID().toString().take(8)

    private val _seen = MutableStateFlow<Map<String, Seen>>(emptyMap())
    /** Worker login -> last message. */
    val seen: StateFlow<Map<String, Seen>> = _seen

    @Volatile private var lastTouch = SystemClock.elapsedRealtime()
    /** What is on the screen, e.g. "Live view: GATE". Only sent from worker phones. */
    @Volatile var activity = "Home"

    fun touched() { lastTouch = SystemClock.elapsedRealtime() }

    /** The last touch on this phone, as wall-clock time. */
    fun lastTouchTime() = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - lastTouch)

    val device: String get() = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
    val os: String get() = "Android ${Build.VERSION.RELEASE}"

    fun start(ctx: Context) {
        app = ctx.applicationContext
        _seen.value = runCatching {
            gson.fromJson<Map<String, Seen>>(Prefs.presenceJson, object : TypeToken<Map<String, Seen>>() {}.type)
        }.getOrNull() ?: emptyMap()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { touched(); restart() }
            override fun onStop(owner: LifecycleOwner) {
                val worker = Prefs.workerMode
                halt()
                if (worker) scope.launch { send("bg") }
            }
        })
    }

    private fun halt() {
        job?.cancel(); job = null
        socket?.close(); socket = null
    }

    /** Starts the right side for this phone: sending (worker) or listening (owner). */
    fun restart() {
        halt()
        job = scope.launch { if (Prefs.workerMode) sendLoop() else listenLoop() }
    }

    /** The worker setup is being removed from this phone: tell the owner, while the login is still known. */
    fun signOut() {
        halt()
        if (!Prefs.workerMode) return
        val t = Thread { send("bye") }
        t.start(); runCatching { t.join(800) }
    }

    // ---- worker's phone ----

    private suspend fun sendLoop() {
        while (kotlin.coroutines.coroutineContext.isActive) {
            if (Connection.route.value == Route.LOCAL) send("on")
            delay(PresenceRule.BEAT_MS)
        }
    }

    private fun send(state: String) {
        val user = Prefs.localUser; val pass = Prefs.localPassword
        if (user.isEmpty() || pass.isEmpty() || !Connection.onWifi()) return
        runCatching {
            val beat = PresenceCodec.Beat(
                System.currentTimeMillis(), session, state, ((SystemClock.elapsedRealtime() - lastTouch) / 1000).toInt(),
                activity, device, os, BuildConfig.VERSION_NAME, Prefs.workerCloudVersion, if (Prefs.workerCloudVersion.isEmpty()) 0 else Prefs.tokenExpiry,
            )
            val data = PresenceCodec.encode(user, pass, beat)
            DatagramSocket().use { s ->
                s.broadcast = true
                for (a in broadcastAddresses()) runCatching { s.send(DatagramPacket(data, data.size, a, PORT)) }
                if (state == "on") answers(s, user, pass, beat.ts)
            }
        }.onFailure { Log.w(TAG, "send: ${it.javaClass.simpleName}") }
    }

    /** The owner's phone or PC may answer with a change of Mobile Access ([WorkerCloud]). Both may be open. */
    private fun answers(s: DatagramSocket, user: String, pass: String, ts: Long) {
        val end = SystemClock.elapsedRealtime() + 4_000
        val buf = ByteArray(4096)
        while (true) {
            val left = end - SystemClock.elapsedRealtime()
            if (left <= 0) return
            s.soTimeout = left.toInt()
            val p = DatagramPacket(buf, buf.size)
            try { s.receive(p) } catch (e: java.io.IOException) { return }
            val g = PresenceCodec.decodeGrant(buf.copyOf(p.length), user, pass) ?: continue
            if (g.re == ts) WorkerCloud.apply(g)
        }
    }

    private fun broadcastAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .filter { it.name.startsWith("wlan") || it.name.startsWith("eth") }
            .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }
    }.getOrDefault(emptyList()).ifEmpty { listOf(InetAddress.getByName("255.255.255.255")) }

    // ---- owner's phone ----

    private suspend fun listenLoop() {
        val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // Many phones drop broadcast messages unless an app holds this lock.
        val lock = wifi.createMulticastLock("afcam-presence").apply { setReferenceCounted(false) }
        try {
            while (kotlin.coroutines.coroutineContext.isActive) {
                if (Workers.workers.isEmpty()) { delay(5_000); continue }
                if (!lock.isHeld) lock.acquire()
                runCatching { listen() }.onFailure { if (socket != null) Log.w(TAG, "listen: ${it.javaClass.simpleName}") }
                delay(2_000)
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private fun listen() {
        val s = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(PORT)) }
        socket = s
        s.use {
            val buf = ByteArray(2048)
            while (socket === s) {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val logins = Workers.workers.associate { it.user to Prefs.workerPassword(it.user) }
                val (user, beat) = PresenceCodec.decode(buf.copyOf(p.length), logins) ?: continue
                if (accept(user, beat, p.address?.hostAddress ?: "")) {
                    val to = p.socketAddress; val pass = logins[user] ?: ""
                    // Asking EZVIZ takes a moment; other workers' messages must not wait for it.
                    scope.launch { runCatching { WorkerCloud.answer(user, beat)?.let { g -> PresenceCodec.encodeGrant(user, pass, g).let { s.send(DatagramPacket(it, it.size, to)) } } }.onFailure { Log.w(TAG, "answer: ${it.javaClass.simpleName}") } }
                }
            }
        }
    }

    private var savedAt = 0L

    private fun accept(user: String, b: PresenceCodec.Beat, ip: String): Boolean {
        val now = System.currentTimeMillis()
        val old = _seen.value[user]
        if (!PresenceRule.fresh(b.ts, old?.ts ?: 0L, now)) return false
        val s = Seen(
            lastSeen = now,
            lastActive = if (b.state == "on") maxOf(now - b.idle.coerceAtLeast(0) * 1000L, old?.lastActive ?: 0L) else old?.lastActive ?: now,
            state = b.state, activity = b.activity.take(80), device = b.device.take(60), os = b.os.take(30), app = b.app.take(20), ip = ip, ts = b.ts,
        )
        val known = Workers.workers.map { it.user }.toSet()
        _seen.value = _seen.value.filterKeys { it in known } + (user to s)
        // Remember "last active" over restarts, without writing to storage every few seconds.
        if (old?.state != b.state || now - savedAt > 60_000) { savedAt = now; Prefs.presenceJson = gson.toJson(_seen.value) }
        return true
    }

    // ---- the recorder's own list ----

    /** Who is logged in to the recorder itself (any app or web page); null if it doesn't answer. */
    fun recorderSessions(): List<RecorderUser>? {
        val r = LocalApi.isapiRaw("GET", "/ISAPI/Security/onlineUser")
        return if (r.ok) RecorderUser.parse(r.text) else null
    }
}
