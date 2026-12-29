package com.afcam.viewer

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.FormBody
import okhttp3.Request
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Mobile Access: a worker may also view their cameras away from home, through EZVIZ. Off unless the owner turns it on
 * for that worker.
 *
 * The owner's EZVIZ login never reaches the worker. Each worker gets their own EZVIZ sub-account, which EZVIZ itself
 * limits to live view (and recordings, if their type allows it) of their cameras. The worker's phone only gets a pass
 * (access token) of that sub-account. It expires after some days and is renewed by the owner's open AF Cam when the
 * worker's phone is on the home network ([Presence]). Turning Mobile Access off deletes the sub-account.
 */
object WorkerCloud {
    private const val TAG = "WorkerCloud"
    private val gson = Gson()

    // ---------------- owner ----------------

    /** For tests: how a request is sent. Null = no answer. */
    internal var post: (String, Map<String, String>) -> JsonObject? = { url, form ->
        runCatching {
            val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
            CloudApi.http.newCall(Request.Builder().url(url).post(body).build()).execute().use { JsonParser.parseString(it.body()?.string().orEmpty()).asJsonObject }
        }.getOrNull()
    }

    internal var signedIn: () -> Boolean = { CloudApi.ensureToken() }

    private class Failed(message: String, val code: String = "") : Exception(message)

    private fun call(path: String, vararg form: Pair<String, String>): JsonObject {
        for (again in listOf(false, true)) {
            if (again) Prefs.accessToken = ""
            if (!signedIn()) throw Failed(CloudApi.lastError.ifEmpty { "Cloud Connection Failed. Check your EZVIZ setup." })
            val o = post("${Prefs.apiDomain}/api/lapp/ram/$path", mapOf("accessToken" to Prefs.accessToken) + form) ?: throw Failed("EZVIZ did not answer. Check the internet connection.")
            val code = o.get("code")?.asString ?: ""
            if (code == "200") return o
            if (code == "10002" && !again) continue
            Log.w(TAG, "$path: $code")
            throw Failed(if (code == "10005" || code == "10031") "Your EZVIZ account is not allowed to make worker accounts (code $code)." else "EZVIZ answered with code $code.", code)
        }
        error("unreachable")
    }

    /** Why Mobile Access can't be turned on now, or null. */
    fun missing(): String? = when {
        Prefs.appKey.isEmpty() || Prefs.appSecret.isEmpty() -> "Set up Cloud Connection with the EZVIZ AppKey and Secret first."
        Prefs.nvrCloudSerial.isEmpty() -> "The recorder was not found in your EZVIZ account yet. Choose Cloud Connection once on the Home screen, then try again."
        else -> null
    }

    /** What EZVIZ allows a worker: to know that the recorder is there, and to watch these cameras. Nothing else. */
    fun policy(serial: String, channels: Collection<Int>, playback: Boolean): String = JsonObject().apply {
        fun rule(permission: String, resources: List<String>) = JsonObject().apply { addProperty("Permission", permission); add("Resource", JsonArray().apply { resources.forEach { add(it) } }) }
        add("Statement", JsonArray().apply {
            add(rule("Get", listOf("dev:$serial")))
            add(rule(if (playback) "Get,Real,Replay" else "Get,Real", channels.sorted().map { "cam:$serial:$it" }))
        })
    }.toString()

    private fun setPolicy(id: String, t: Workers.Type) {
        if (t.channels.isEmpty()) throw Failed("This Worker Type has no cameras.")
        val serial = Prefs.nvrCloudSerial
        call("policy/set", "accountId" to id, "policy" to policy(serial, t.channels, t.playback))
        // If EZVIZ tells what it saved, it must not be more than was asked for.
        val saved = call("account/get", "accountId" to id).get("data")?.takeIf { it.isJsonObject }?.asJsonObject?.get("policy") ?: return
        val text = if (saved.isJsonPrimitive) saved.asString else saved.toString()
        val allowed = t.channels.map { "cam:$serial:$it".lowercase() }.toSet() + "dev:$serial".lowercase()
        val got = Regex("(?:dev|cam):[A-Za-z0-9:]+", RegexOption.IGNORE_CASE).findAll(text).map { it.value.lowercase() }.toSet()
        if ((got - allowed).isNotEmpty() || (!t.playback && text.contains("Replay", true))) throw Failed("EZVIZ did not keep the camera limits.")
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun save(w: Workers.Worker, id: String?) {
        Workers.workers = Workers.workers.map { if (it.user == w.user) it.copy(cloudId = id, remoteAt = maxOf(System.currentTimeMillis(), it.remoteAt + 1)) else it }
        passes.remove(w.user)
    }

    /** Null when it worked, otherwise why not. Blocking, like everything below. */
    fun turnOn(w: Workers.Worker): String? {
        missing()?.let { return it }
        val t = Workers.typeOf(w) ?: return "This worker has no Worker Type."
        var id: String? = null
        return runCatching {
            // A new sub-account every time, so an old phone's pass can never work again. Nobody needs its password.
            val name = "hc" + w.user.filter { it.isLetterOrDigit() }.take(16) + Workers.newPassword().lowercase().take(6)
            id = call("account/create", "accountName" to name, "password" to md5("${Prefs.appKey}#${Workers.newPassword()}${Workers.newPassword()}"))
                .getAsJsonObject("data").get("accountId").asString
            setPolicy(id!!, t)
            save(w, id)
        }.exceptionOrNull()?.let { e -> id?.let { runCatching { call("account/delete", "accountId" to it) } }; text(e) }
    }

    /** After another Worker Type, other cameras or playback. */
    fun update(w: Workers.Worker, t: Workers.Type): String? {
        val id = w.cloudId ?: return null
        return runCatching { setPolicy(id, t) }.exceptionOrNull()?.let { "Mobile Access: ${text(it)}" }
    }

    /** Deletes the sub-account. Only when EZVIZ confirms that it's gone is Mobile Access shown as off. */
    fun turnOff(w: Workers.Worker): String? {
        val id = w.cloudId ?: return null
        val e = runCatching { call("account/delete", "accountId" to id) }.exceptionOrNull()
        if (e != null && !gone(id)) return text(e)
        save(w, null)
        return null
    }

    private fun gone(id: String) = runCatching {
        val l = call("account/list", "pageStart" to "0", "pageSize" to "50")
        val total = l.getAsJsonObject("page")?.get("total")?.asInt ?: return false
        val ids = l.getAsJsonArray("data").map { it.asJsonObject.get("accountId").asString }
        total <= ids.size && id !in ids
    }.getOrDefault(false)

    private fun text(e: Throwable) = if (e is Failed) e.message!! else "EZVIZ sent an unexpected answer."

    private class Pass(val token: String, val until: Long, val asked: Long)
    private val passes = ConcurrentHashMap<String, Pass>()

    /**
     * The answer to a worker's phone on the home network, or null if it has everything. A phone without this feature
     * never asks ("-").
     */
    @Synchronized fun answer(user: String, b: PresenceCodec.Beat): PresenceCodec.Grant? {
        if (b.v == "-" || b.state != "on") return null
        val w = Workers.workers.firstOrNull { it.user == user } ?: return null
        val id = w.cloudId ?: return if (b.v.isEmpty()) null else PresenceCodec.Grant(re = b.ts, at = w.remoteAt)
        if (missing() != null) return null
        val t = Workers.typeOf(w) ?: return null
        val g = PresenceCodec.Grant(b.ts, w.remoteAt, true, Prefs.appKey, Prefs.nvrCloudSerial, Prefs.apiDomain, "", 0, Prefs.codeFor(Prefs.nvrCloudSerial), t.playback, t.channels.sorted())
        val now = System.currentTimeMillis()
        if (b.v == g.version() && b.until > now + RENEW) return null
        var p = passes[user]
        if (p == null || (p.until < now + RENEW && now - p.asked > 3_600_000) || (p.token.isEmpty() && now - p.asked > 60_000)) {
            val d = runCatching { call("token/get", "accountId" to id).getAsJsonObject("data") }.onFailure { Log.w(TAG, "pass: ${it.message}") }.getOrNull()
            p = Pass(d?.get("accessToken")?.asString ?: "", d?.get("expireTime")?.asLong ?: 0, now)
            passes[user] = p
        }
        if (p.token.isEmpty() || p.until < now || (b.v == g.version() && b.until >= p.until)) return null
        return g.copy(token = p.token, until = p.until)
    }
    private const val RENEW = 5L * 24 * 3_600_000

    // ---------------- worker's phone ----------------

    /** What the owner allowed, without the pass itself; null = home network only. */
    val grant: PresenceCodec.Grant? get() = last()?.takeIf { it.on }
    /** Also "off" is remembered, with its time, so an older answer can't turn it on again. */
    private fun last() = if (!Prefs.workerMode) null else runCatching { gson.fromJson(Prefs.workerCloudJson, PresenceCodec.Grant::class.java) }.getOrNull()
    fun valid() = grant != null && Prefs.accessToken.isNotEmpty() && Prefs.tokenExpiry > System.currentTimeMillis() + 60_000

    fun apply(g: PresenceCodec.Grant) {
        if (!Prefs.workerMode || g.at < (last()?.at ?: 0)) return
        if (!g.on) { off(g); return }
        if (g.token.isEmpty() || g.serial.isEmpty() || !trusted(g.host)) return
        Prefs.appKey = g.key; Prefs.apiDomain = g.host; Prefs.nvrCloudSerial = g.serial
        Prefs.setVerifyCode(g.serial, g.code)
        Prefs.accessToken = g.token; Prefs.tokenExpiry = g.until
        Prefs.workerCloudJson = gson.toJson(g.copy(token = "", code = "", re = 0))
        Prefs.workerCloudVersion = g.version()
        Log.i(TAG, "mobile access until ${java.util.Date(g.until)}")
    }

    private fun off(g: PresenceCodec.Grant) {
        grant?.let { Prefs.setVerifyCode(it.serial, "") }
        Prefs.workerCloudJson = gson.toJson(g); Prefs.workerCloudVersion = ""; Prefs.accessToken = ""; Prefs.tokenExpiry = 0; Prefs.appKey = ""
        Log.i(TAG, "mobile access off")
        if (Connection.route.value == Route.CLOUD) Connection.refresh()
    }

    /** The pass is only ever sent to EZVIZ's own servers. */
    fun trusted(url: String) = runCatching { java.net.URI(url) }.getOrNull()?.let { u ->
        u.scheme == "https" && u.userInfo == null && u.host != null && (u.host.endsWith(".ezvizlife.com") || u.host.endsWith(".ezviz.com")) } == true

    fun cameras(): List<Camera> {
        val g = grant ?: return emptyList()
        val names = Workers.workerNames()
        return g.ch.filter { it in Prefs.workerChannels }.map { Camera(index = it, name = names[it] ?: "Camera $it", cloudSerial = g.serial, cloudCameraNo = it) }
    }
}
