package com.afcam.viewer

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Keeps the owner's phone and AF Cam PC the same: recorder login, cloud access, camera names, order and hidden
 * cameras, Worker Types and workers. The PC calls the phone ([LinkCodec]) while both are open on the home network.
 * Each group of settings has the time of its last change; the newer one wins.
 */
object PcLink {
    data class Pc(val key: String, val name: String)

    private const val TAG = "PcLink"
    private val gson = Gson()
    private lateinit var app: App

    private val _online = MutableStateFlow<Set<String>>(emptySet())
    /** Keys of the PCs connected right now. */
    val online: StateFlow<Set<String>> = _online
    private val _changed = MutableStateFlow(0)
    /** Goes up when the PC changed something here. */
    val changed: StateFlow<Int> = _changed

    var pcs: List<Pc>
        get() = runCatching { gson.fromJson(Prefs.pcLinksJson.ifEmpty { "[]" }, Array<Pc>::class.java).toList() }.getOrDefault(emptyList())
        private set(v) { Prefs.pcLinksJson = if (v.isEmpty()) "" else gson.toJson(v) }

    // ---- linking ----

    private class Pending(val secret: ByteArray, val until: Long, val done: (Boolean) -> Unit)
    @Volatile private var pending: Pending? = null

    /** Waits for the PC that shows this code ([LinkCodec.secret]). [done] is called once, from any thread. */
    fun link(secret: ByteArray, done: (Boolean) -> Unit) {
        val p = Pending(secret, System.currentTimeMillis() + 60_000, done)
        pending = p
        restart()
        thread(isDaemon = true) { Thread.sleep(60_000); if (finish(p)) done(false) }
    }
    fun cancel() { pending = null }
    @Synchronized private fun finish(p: Pending): Boolean = (pending === p).also { if (it) pending = null }

    fun remove(pc: Pc) { pcs = pcs.filter { it.key != pc.key }; restart() }

    // ---- running while the app is open ----

    fun start(a: App) {
        app = a
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = restart()
            override fun onStop(owner: LifecycleOwner) = halt()
        })
    }

    private var tcp: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null
    private val open = java.util.Collections.synchronizedSet(mutableSetOf<Socket>())

    @Synchronized private fun halt() {
        runCatching { tcp?.close() }; runCatching { udp?.close() }; tcp = null; udp = null
        open.toList().forEach { runCatching { it.close() } }
        runCatching { lock?.release() }; lock = null
        _online.value = emptySet()
    }

    @Synchronized fun restart() {
        halt()
        if (Prefs.workerMode || (pending == null && pcs.isEmpty())) return
        // Many phones drop broadcast messages unless an app holds this lock.
        lock = runCatching { (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("afcam-link").apply { setReferenceCounted(false); acquire() } }.getOrNull()
        runCatching {
            val t = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(LinkCodec.PORT)) }; tcp = t
            thread(isDaemon = true, name = "PcLink") {
                while (!t.isClosed) {
                    val s = runCatching { t.accept() }.getOrNull() ?: continue
                    if (open.size >= 8) { s.close(); continue }
                    open += s
                    thread(isDaemon = true) { try { serve(s) } catch (e: Exception) { Log.i(TAG, "ended: ${e.javaClass.simpleName}") } finally { runCatching { s.close() }; open -= s } }
                }
            }
        }.onFailure { Log.w(TAG, "listen: ${it.javaClass.simpleName}") }
        runCatching {
            val u = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(LinkCodec.PORT)) }; udp = u
            thread(isDaemon = true) {
                val buf = ByteArray(64)
                while (!u.isClosed) runCatching {
                    val p = DatagramPacket(buf, buf.size); u.receive(p)
                    val id = LinkCodec.asked(buf, p.length)
                    if (id != null && keyOf(id) != null) { val b = LinkCodec.here(id); u.send(DatagramPacket(b, b.size, p.address, p.port)) }
                }
            }
        }
    }

    private fun keyOf(id: ByteArray): ByteArray? {
        pending?.takeIf { it.until > System.currentTimeMillis() }?.let { if (LinkCodec.id(it.secret, LinkCodec.PAIR).contentEquals(id)) return it.secret }
        return pcs.firstNotNullOfOrNull { p -> LinkCodec.unhex(p.key)?.takeIf { LinkCodec.id(it, LinkCodec.LINK).contentEquals(id) } }
    }

    private fun serve(s: Socket) {
        s.soTimeout = 8_000; s.tcpNoDelay = true
        val c = LinkCodec.answer(s.getInputStream(), s.getOutputStream(), ::keyOf) ?: return
        val p = pending?.takeIf { LinkCodec.id(it.secret, LinkCodec.PAIR).contentEquals(c.id) }
        if (p != null) {
            // First the phone's settings, then the PC's answer with whatever only the PC had.
            s.soTimeout = 30_000
            c.send(state())
            val o = JsonParser.parseString(c.receive()).asJsonObject
            if (!finish(p)) return
            pcs = pcs + Pc(LinkCodec.hex(c.linkKey), o.get("name")?.asString?.take(40) ?: "PC")
            apply(o)
            c.send("""{"type":"ok"}""")
            p.done(true)
            return
        }
        val key = pcs.firstOrNull { LinkCodec.id(LinkCodec.unhex(it.key)!!, LinkCodec.LINK).contentEquals(c.id) }?.key ?: return
        s.soTimeout = 30_000
        _online.value = _online.value + key
        val here = AtomicInteger(1)
        try {
            thread(isDaemon = true) {
                runCatching {
                    var sent = ""; var ping = 0
                    while (here.get() == 1 && !s.isClosed) {
                        val now = state()
                        // Removed or set up as a worker phone meanwhile: nothing of that may reach the PC.
                        if (Prefs.workerMode || pcs.none { it.key == key }) break
                        if (now != sent) { c.send(now); sent = now } else if (++ping % 5 == 0) c.send("""{"type":"ping"}""")
                        Thread.sleep(2_000)
                    }
                }
                runCatching { s.close() }
            }
            while (pcs.any { it.key == key }) JsonParser.parseString(c.receive()).asJsonObject.let { if (it.get("type")?.asString == "state") apply(it) }
        } finally {
            here.set(0)
            _online.value = _online.value - key
        }
    }

    // ---- what is shared ----

    private fun array(v: Collection<Int>) = JsonArray().apply { v.forEach { add(it) } }
    private fun JsonObject.text(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asString ?: ""
    private fun JsonObject.numbers(k: String) = getAsJsonArray(k)?.map { it.asInt } ?: emptyList()

    private fun sections(): Map<String, JsonObject> = buildMap {
        if (Prefs.localConfigured) put("recorder", JsonObject().apply {
            addProperty("host", Prefs.localIp); addProperty("port", Prefs.localPort); addProperty("user", Prefs.localUser); addProperty("pass", Prefs.localPassword)
        })
        put("cloud", JsonObject().apply {
            val on = Prefs.appKey.isNotEmpty() && Prefs.appSecret.isNotEmpty()
            addProperty("key", if (on) Prefs.appKey else ""); addProperty("secret", if (on) Prefs.appSecret else "")
            addProperty("serial", Prefs.nvrCloudSerial); addProperty("verify", Prefs.codeFor(Prefs.nvrCloudSerial))
        })
        put("cameras", JsonObject().apply {
            add("names", JsonObject().apply { for (i in 1..MAX_CAMERAS) Prefs.cameraName(i).takeIf { it.isNotEmpty() }?.let { addProperty("$i", it) } })
            add("hidden", array((1..MAX_CAMERAS).filter { Prefs.isHidden(it) })); add("order", array(Prefs.cameraOrder))
        })
        put("workers", JsonObject().apply {
            add("types", JsonArray().apply { Workers.types.sortedBy { it.name }.forEach { t -> add(JsonObject().apply { addProperty("name", t.name); add("channels", array(t.channels.sorted())); addProperty("playback", t.playback) }) } })
            add("workers", JsonArray().apply { Workers.workers.sortedBy { it.user }.forEach { w -> add(JsonObject().apply {
                addProperty("name", w.name); addProperty("user", w.user); addProperty("type", w.type); addProperty("id", w.recorderId); addProperty("pass", Prefs.workerPassword(w.user))
                if (w.remoteAt > 0) { addProperty("cloud", w.cloudId ?: ""); addProperty("cloudAt", w.remoteAt) }
            }) } })
        })
    }

    private fun hash(o: JsonObject) = LinkCodec.hex(MessageDigest.getInstance("SHA-256").digest(o.toString().toByteArray()))
    private fun times() = runCatching { JsonParser.parseString(Prefs.linkTimesJson).asJsonObject }.getOrNull() ?: JsonObject()

    /** The time of each group's last change. A group that looks different from last time was changed just now. */
    private fun stamp(): Map<String, Pair<JsonObject, Long>> {
        val t = times(); var new = false
        val out = sections().mapValues { (k, v) ->
            val h = hash(v); val old = t.getAsJsonObject(k)
            if (old?.text("h") == h) v to old.get("t").asLong
            else { val now = System.currentTimeMillis(); t.add(k, JsonObject().apply { addProperty("h", h); addProperty("t", now) }); new = true; v to now }
        }
        if (new) Prefs.linkTimesJson = t.toString()
        return out
    }

    @Synchronized fun state(): String = JsonObject().apply {
        addProperty("type", "state"); addProperty("name", Presence.device)
        add("list", JsonObject().apply { Prefs.localNames.toSortedMap().forEach { (i, n) -> addProperty("$i", n) } })
        add("sections", JsonObject().apply { stamp().forEach { (k, v) -> add(k, JsonObject().apply { addProperty("t", v.second); add("data", v.first) }) } })
    }.toString()

    @Synchronized private fun apply(o: JsonObject) {
        if (Prefs.workerMode) return
        val mine = stamp()
        var any = false
        for ((k, s) in o.getAsJsonObject("sections")?.entrySet() ?: return) {
            val at = s.asJsonObject.get("t").asLong.coerceAtMost(System.currentTimeMillis())
            if (at <= (mine[k]?.second ?: 0L)) continue
            val d = s.asJsonObject.getAsJsonObject("data")
            when (k) { "recorder" -> recorder(d); "cloud" -> cloud(d); "cameras" -> cameras(d); "workers" -> workers(d); else -> continue }
            // What was taken over has the time of the original change, so it isn't sent back as a new one.
            sections()[k]?.let { now -> Prefs.linkTimesJson = times().apply { add(k, JsonObject().apply { addProperty("h", hash(now)); addProperty("t", at) }) }.toString() }
            any = true
            Log.i(TAG, "taken over: $k")
        }
        if (any) { Connection.refresh(); _changed.value++ }
    }

    private fun recorder(d: JsonObject) {
        if (d.text("host").isEmpty() || d.text("pass").isEmpty()) return
        Prefs.localIp = d.text("host"); Prefs.localPort = d.get("port")?.asInt ?: 8000
        Prefs.localUser = d.text("user"); Prefs.localPassword = d.text("pass")
        LocalApi.logout()
    }

    private fun cloud(d: JsonObject) {
        if (d.text("key") != Prefs.appKey || d.text("secret") != Prefs.appSecret) {
            Prefs.appKey = d.text("key"); Prefs.appSecret = d.text("secret"); Prefs.accessToken = ""; Prefs.tokenExpiry = 0
            CloudApi.initSdk(app); app.scheduleAlarmCheck()
        }
        val serial = d.text("serial")
        if (serial.isNotEmpty()) { Prefs.nvrCloudSerial = serial; if (d.text("verify") != Prefs.codeFor(serial)) Prefs.setVerifyCode(serial, d.text("verify")) }
    }

    private fun cameras(d: JsonObject) {
        val names = d.getAsJsonObject("names") ?: JsonObject(); val hidden = d.numbers("hidden").toSet()
        for (i in 1..MAX_CAMERAS) {
            val n = names.text("$i").take(60)
            if (n != Prefs.cameraName(i)) Prefs.setCameraName(i, n)
            if ((i in hidden) != Prefs.isHidden(i)) Prefs.setHidden(i, i in hidden)
        }
        Prefs.cameraOrder = d.numbers("order")
    }

    private fun workers(d: JsonObject) {
        val ws = d.getAsJsonArray("workers")?.map { it.asJsonObject } ?: emptyList()
        Workers.types = d.getAsJsonArray("types")?.map { it.asJsonObject }?.map { Workers.Type(it.text("name"), it.numbers("channels"), it.get("playback")?.asBoolean == true) } ?: emptyList()
        for (gone in Workers.workers.map { it.user } - ws.map { it.text("user") }.toSet()) Prefs.setWorkerPassword(gone, null)
        val mine = Workers.workers.associateBy { it.user }
        Workers.workers = ws.map {
            val w = Workers.Worker(it.text("name"), it.text("user"), it.text("type"), it.get("id")?.asInt ?: 0, it.text("cloud").ifEmpty { null }, it.get("cloudAt")?.asLong ?: 0)
            // An older AF Cam PC doesn't know Mobile Access: that must not change it here.
            mine[w.user]?.takeIf { m -> m.remoteAt > w.remoteAt }?.let { m -> w.copy(cloudId = m.cloudId, remoteAt = m.remoteAt) } ?: w
        }
        ws.forEach { w -> if (w.text("pass").isNotEmpty() && w.text("pass") != Prefs.workerPassword(w.text("user"))) Prefs.setWorkerPassword(w.text("user"), w.text("pass")) }
    }

    private const val MAX_CAMERAS = 64
}
