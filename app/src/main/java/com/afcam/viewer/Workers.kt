package com.afcam.viewer

import android.util.Base64
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.SecureRandom

/**
 * Workers: people who may only watch some cameras (live, and recordings if the owner allows it), only on the
 * home network unless the owner turns on Mobile Access for them ([WorkerCloud]).
 *
 * Each worker gets their own user on the recorder with "live view" (and "playback") permission for the cameras
 * of their type and nothing else (no settings, PTZ, talk, deleting) – so the recorder itself enforces it,
 * whatever app they use. Their phone is set up by scanning a QR code shown on the owner's phone.
 */
object Workers {
    /** A kind of worker, e.g. "Guard" with 12 cameras or "Helper" with 6. */
    data class Type(
        val name: String,
        val channels: List<Int>,
        /** They may also play recordings of these cameras. Types made before version 1.3 don't have this: false. */
        val playback: Boolean = false,
    )
    /** [user] is the recorder login; [recorderId] the recorder's user id. */
    data class Worker(
        val name: String, val user: String, val type: String, val recorderId: Int,
        /** Mobile Access: the worker's EZVIZ sub-account, null = off; and when that was last changed (0 = never). */
        val cloudId: String? = null, val remoteAt: Long = 0,
    )

    private val gson = Gson()

    var types: List<Type>
        get() = runCatching { gson.fromJson(Prefs.workerTypesJson, Array<Type>::class.java).toList() }.getOrDefault(emptyList())
        set(v) { Prefs.workerTypesJson = gson.toJson(v) }

    var workers: List<Worker>
        get() = runCatching { gson.fromJson(Prefs.workersJson, Array<Worker>::class.java).toList() }.getOrDefault(emptyList())
        set(v) { Prefs.workersJson = gson.toJson(v) }

    fun typeOf(w: Worker) = types.firstOrNull { it.name == w.type }

    // ---------------- recorder side (owner's phone, home network) ----------------

    fun newPassword(): String {
        val r = SecureRandom()
        val lower = "abcdefghijkmnpqrstuvwxyz"; val upper = "ABCDEFGHJKLMNPQRSTUVWXYZ"; val digits = "23456789"
        val all = lower + upper + digits
        val chars = mutableListOf(lower[r.nextInt(lower.length)], upper[r.nextInt(upper.length)], digits[r.nextInt(digits.length)])
        repeat(9) { chars += all[r.nextInt(all.length)] }
        chars.shuffle(r)
        return chars.joinToString("")
    }

    fun userNameFor(name: String): String {
        val base = name.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(12).ifEmpty { "worker" }
        val used = (workers.map { it.user } + recorderUsers().map { it.second }).map { it.lowercase() }.toSet()
        if (base !in used) return base
        var i = 2
        while ("$base$i" in used) i++
        return "$base$i"
    }

    private fun esc(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    /** User changes go through the web port (the SDK connection refuses them); SDK as a fallback. */
    private fun call(method: String, path: String, body: ByteArray? = null): LocalApi.IsapiResult {
        val h = LocalApi.httpIsapi(method, path, body)
        if (h.ok) return h
        val s = LocalApi.isapiRaw(method, path, body)
        return if (s.ok) s else h
    }

    /** (id, userName) of the recorder's users. */
    fun recorderUsers(): List<Pair<Int, String>> {
        val r = call("GET", "/ISAPI/Security/users")
        if (!r.ok) return emptyList()
        return Regex("<User\\b.*?</User>", RegexOption.DOT_MATCHES_ALL).findAll(r.text).mapNotNull { m ->
            val id = Regex("<id>(\\d+)</id>").find(m.value)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
            id to (Regex("<userName>([^<]*)</userName>").find(m.value)?.groupValues?.get(1) ?: "")
        }.toList()
    }

    /** The user document exactly as the recorder's own web page sends it. */
    private fun userXml(id: Int, user: String, pass: String?, withAdminPass: Boolean) = buildString {
        append("<?xml version='1.0' encoding='UTF-8'?><User><id>$id</id><userName>${esc(user)}</userName>")
        if (withAdminPass) append("<loginPassword>${esc(Prefs.localPassword)}</loginPassword>")
        if (pass != null) append("<password>${esc(pass)}</password>")
        append("<bondIpList><bondIp><id>1</id><ipAddress>0.0.0.0</ipAddress><ipv6Address>::</ipv6Address></bondIp></bondIpList>")
        append("<macAddress></macAddress><userLevel>Viewer</userLevel><attribute><inherent>false</inherent></attribute></User>")
    }

    /** Creates the recorder user with only these permissions. Returns (recorder id, "") or (null, error). */
    fun createOnRecorder(user: String, pass: String, channels: Collection<Int>, playback: Boolean): Pair<Int?, String> {
        var r = call("POST", "/ISAPI/Security/users", userXml(0, user, pass, true).toByteArray())
        if (!r.ok) r = call("POST", "/ISAPI/Security/users", userXml(0, user, pass, false).toByteArray())
        if (!r.ok) return null to when {
            r.message.contains("loginPassword", true) -> "Recorder Login Failed. Check The Password In Recorder Connection."
            r.message.contains("refused the admin login") -> "Recorder Login Failed. Check The Login In Recorder Connection."
            else -> com.afcam.viewer.rec.reasonOf(r.message)
        }
        val realId = Regex("<id>\\s*(\\d+)\\s*</id>").find(r.text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
            ?: recorderUsers().firstOrNull { it.second.equals(user, true) }?.first
            ?: return null to "The user was added but its id couldn't be read"
        val err = setPermissions(realId, channels, playback)
        if (err != null) {
            deleteOnRecorder(realId)
            return null to err
        }
        return realId to ""
    }

    fun setPassword(id: Int, user: String, pass: String): String? {
        var r = call("PUT", "/ISAPI/Security/users/$id", userXml(id, user, pass, true).toByteArray())
        if (!r.ok) r = call("PUT", "/ISAPI/Security/users/$id", userXml(id, user, pass, false).toByteArray())
        return if (r.ok) null else "The recorder didn't change the password (${r.message})"
    }

    fun deleteOnRecorder(id: Int): Boolean = call("DELETE", "/ISAPI/Security/users/$id").ok

    /**
     * Gives recorder user [id] remote LIVE VIEW – and PLAYBACK if [playback] – of [channels] (ISAPI ids, 1 = D1)
     * and nothing else: no settings, no PTZ, no talk, nothing on the recorder's own monitor.
     * Built like the recorder's web page does it. Returns null when the recorder confirms it, else an error.
     */
    fun setPermissions(id: Int, channels: Collection<Int>, playback: Boolean): String? {
        val path = "/ISAPI/Security/UserPermission/$id"
        val cur = call("GET", path)
        // Every channel the recorder knows (from the current permissions, else the camera list).
        val all = Regex("<videoChannelPermission>.*?<id>\\s*(\\d+)", RegexOption.DOT_MATCHES_ALL).findAll(cur.text)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.toSortedSet()
        if (all.isEmpty()) all += (1..maxOf(32, channels.maxOrNull() ?: 0))
        val hasLocal = cur.text.contains("<localPermission>") || !cur.ok
        val f = "false"
        val x = buildString {
            append("<?xml version='1.0' encoding='utf-8'?><UserPermission><id>$id</id><userID>$id</userID><userType>viewer</userType>")
            if (hasLocal) {
                append("<localPermission><upgrade>$f</upgrade><parameterConfig>$f</parameterConfig><restartOrShutdown>$f</restartOrShutdown>")
                append("<logOrStateCheck>$f</logOrStateCheck><manageChannel>$f</manageChannel><preview>$f</preview><playBack>$f</playBack>")
                append("<record>$f</record><ptzControl>$f</ptzControl><backup>$f</backup><videoChannelPermissionList>")
                for (c in all) append("<videoChannelPermission><id>$c</id><preview>$f</preview><playBack>$f</playBack><record>$f</record><backup>$f</backup>" +
                    "<playBackDoubleVerification>$f</playBackDoubleVerification><backupDoubleVerification>$f</backupDoubleVerification></videoChannelPermission>")
                append("</videoChannelPermissionList><ptzChannelPermissionList>")
                for (c in all) append("<ptzChannelPermission><id>$c</id><ptzControl>$f</ptzControl></ptzChannelPermission>")
                append("</ptzChannelPermissionList></localPermission>")
            }
            append("<remotePermission><parameterConfig>$f</parameterConfig><logOrStateCheck>$f</logOrStateCheck><upgrade>$f</upgrade>")
            append("<voiceTalk>$f</voiceTalk><restartOrShutdown>$f</restartOrShutdown><alarmOutOrUpload>$f</alarmOutOrUpload>")
            append("<contorlLocalOut>$f</contorlLocalOut><transParentChannel>$f</transParentChannel>")
            if (cur.text.contains("<manageChannel>")) append("<manageChannel>$f</manageChannel>")
            append("<preview>true</preview><record>$f</record><ptzControl>$f</ptzControl><playBack>$playback</playBack><videoChannelPermissionList>")
            for (c in all) append("<videoChannelPermission><id>$c</id><preview>${c in channels}</preview><record>$f</record><playBack>${playback && c in channels}</playBack>" +
                "<playBackDoubleVerification>$f</playBackDoubleVerification></videoChannelPermission>")
            append("</videoChannelPermissionList><ptzChannelPermissionList>")
            for (c in all) append("<ptzChannelPermission><id>$c</id><ptzControl>$f</ptzControl></ptzChannelPermission>")
            append("</ptzChannelPermissionList></remotePermission></UserPermission>")
        }
        var r = call("PUT", path, x.toByteArray())
        if (!r.ok && cur.ok && cur.text.contains("remotePermission")) {
            // Fall back to editing the recorder's own document.
            r = call("PUT", path, permissionsXml(cur.text, channels.toSet(), playback).toByteArray())
        }
        if (!r.ok) return "Permissions Not Saved. ${com.afcam.viewer.rec.reasonOf(r.message)}"
        val back = call("GET", path)
        if (back.ok && back.text.contains("remotePermission")) {
            val got = remoteLiveChannels(back.text)
            if (got != null && got != channels.toSet()) return "Permissions Not Saved. The recorder didn't keep the cameras."
            val play = remotePlaybackChannels(back.text)
            if (play != null && play != (if (playback) channels.toSet() else emptySet())) return "Permissions Not Saved. The recorder didn't keep the Playback setting."
        }
        return null
    }

    private val boolTag = Regex("<(\\w+)>\\s*(true|false)\\s*</\\1>")

    /** All switches off except remote preview (and playback), which are on only for [channels]. */
    fun permissionsXml(xml: String, channels: Set<Int>, playback: Boolean): String {
        var out = Regex("<localPermission>.*?</localPermission>", RegexOption.DOT_MATCHES_ALL).replace(xml) { m ->
            boolTag.replace(m.value) { "<${it.groupValues[1]}>false</${it.groupValues[1]}>" }
        }
        out = Regex("<remotePermission>.*?</remotePermission>", RegexOption.DOT_MATCHES_ALL).replace(out) { m ->
            var s = boolTag.replace(m.value) { val t = it.groupValues[1]; "<$t>${t == "preview" || (playback && t == "playBack")}</$t>" }
            s = Regex("<videoChannelPermission>.*?</videoChannelPermission>", RegexOption.DOT_MATCHES_ALL).replace(s) { b ->
                val ch = Regex("<id>\\s*(\\d+)\\s*</id>").find(b.value)?.groupValues?.get(1)?.toIntOrNull()
                val on = ch != null && ch in channels
                Regex("<preview>\\s*(true|false)\\s*</preview>").replace(b.value, "<preview>$on</preview>")
                    .replace(Regex("<playBack>\\s*(true|false)\\s*</playBack>"), "<playBack>${on && playback}</playBack>")
            }
            s
        }
        return out
    }

    /** Channels with remote preview on, from a UserPermission document; null if none listed. */
    fun remoteLiveChannels(xml: String): Set<Int>? = remoteChannels(xml, "preview")

    /** Channels with remote playback on; empty when playback is switched off for the whole user. */
    fun remotePlaybackChannels(xml: String): Set<Int>? {
        val remote = Regex("<remotePermission>.*?</remotePermission>", RegexOption.DOT_MATCHES_ALL).find(xml)?.value ?: return null
        val general = remote.replace(Regex("<videoChannelPermissionList>.*?</videoChannelPermissionList>", RegexOption.DOT_MATCHES_ALL), "")
        if (Regex("<playBack>\\s*false\\s*</playBack>").containsMatchIn(general)) return emptySet()
        return remoteChannels(xml, "playBack")
    }

    private fun remoteChannels(xml: String, tag: String): Set<Int>? {
        val remote = Regex("<remotePermission>.*?</remotePermission>", RegexOption.DOT_MATCHES_ALL).find(xml)?.value ?: return null
        val blocks = Regex("<videoChannelPermission>.*?</videoChannelPermission>", RegexOption.DOT_MATCHES_ALL).findAll(remote).toList()
        if (blocks.isEmpty()) return null
        return blocks.mapNotNull { b ->
            val ch = Regex("<id>\\s*(\\d+)\\s*</id>").find(b.value)?.groupValues?.get(1)?.toIntOrNull()
            if (ch != null && Regex("<$tag>\\s*true\\s*</$tag>").containsMatchIn(b.value)) ch else null
        }.toSet()
    }

    // ---------------- QR code that sets up the worker's phone ----------------

    private const val QR_PREFIX = "HOMECAM-WORKER1:"

    fun qrText(w: Worker, pass: String): String {
        val o = JsonObject()
        o.addProperty("ip", Prefs.localIp)
        o.addProperty("port", Prefs.localPort)
        o.addProperty("u", w.user)
        o.addProperty("p", pass)
        o.addProperty("name", w.name)
        o.add("ch", gson.toJsonTree(typeOf(w)?.channels ?: emptyList<Int>()))
        o.addProperty("pb", typeOf(w)?.playback == true)
        // Camera names (from the recorder / the owner's renames), so the worker sees the same names.
        val names = JsonObject()
        Connection.cameras.value.forEach { names.addProperty(it.index.toString(), it.name) }
        o.add("n", names)
        return QR_PREFIX + Base64.encodeToString(o.toString().toByteArray(), Base64.NO_WRAP)
    }

    // ---------------- typed code (for phones whose camera can't scan) ----------------

    private const val SIX = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ-_"
    private const val B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"   // no I, L, O, U: hard to mistype

    private class Bits {
        val bits = ArrayList<Boolean>()
        fun put(v: Long, n: Int) { for (i in n - 1 downTo 0) bits += (v shr i) and 1L == 1L }
        fun bytes(): ByteArray = ByteArray((bits.size + 7) / 8) { b ->
            var x = 0; for (i in 0 until 8) { x = x shl 1; if (bits.getOrElse(b * 8 + i) { false }) x = x or 1 }; x.toByte()
        }
    }

    private class Reader(val bits: List<Boolean>) {
        var pos = 0
        fun get(n: Int): Long { var v = 0L; repeat(n) { v = (v shl 1) or (if (bits.getOrElse(pos++) { false }) 1L else 0L) }; return v }
    }

    private fun check(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b)[0].toLong() and 0xff

    /**
     * The same login as the QR code, as ~40 letters/digits in groups of 4 (e.g. "K7Q2-9ZXM-...").
     * Holds the recorder address, the worker login and their cameras. Null if it can't be made.
     */
    fun typedCode(w: Worker, pass: String): String? {
        val ip = Prefs.localIp.split(".").mapNotNull { it.toIntOrNull() }
        if (ip.size != 4 || ip.any { it !in 0..255 }) return null
        if (w.user.length !in 1..31 || pass.length !in 1..31 || (w.user + pass).any { it !in SIX }) return null
        val ch = typeOf(w)?.channels ?: emptyList()
        val maxCh = (ch.maxOrNull() ?: 0).coerceAtMost(127)
        val b = Bits()
        b.put(1, 3)                                                   // version
        ip.forEach { b.put(it.toLong(), 8) }
        if (Prefs.localPort == 8000) b.put(0, 1) else { b.put(1, 1); b.put(Prefs.localPort.toLong(), 16) }
        b.put(w.user.length.toLong(), 5); w.user.forEach { b.put(SIX.indexOf(it).toLong(), 6) }
        b.put(pass.length.toLong(), 5); pass.forEach { b.put(SIX.indexOf(it).toLong(), 6) }
        b.put(maxCh.toLong(), 7); for (c in 1..maxCh) b.put(if (c in ch) 1 else 0, 1)
        val sum = check(b.bytes())
        b.put(sum, 8)
        val out = StringBuilder()
        var i = 0
        while (i < b.bits.size) {
            var v = 0; for (k in 0 until 5) { v = v shl 1; if (b.bits.getOrElse(i + k) { false }) v = v or 1 }
            out.append(B32[v]); i += 5
        }
        return out.chunked(4).joinToString("-")
    }

    /** Reads a typed code. Returns an error or null (and sets the phone up). */
    private fun applyTyped(text: String): String? {
        val clean = text.uppercase().filter { it.isLetterOrDigit() }
            .replace('I', '1').replace('L', '1').replace('O', '0').replace('U', 'V')
        if (clean.length < 12) return "Code Incomplete. Type All Of Its Characters."
        val bits = ArrayList<Boolean>()
        for (c in clean) {
            val v = B32.indexOf(c); if (v < 0) return "Code Incorrect. It cannot contain $c."
            for (k in 4 downTo 0) bits += (v shr k) and 1 == 1
        }
        val r = Reader(bits)
        if (r.get(3) != 1L) return "This is not an AF Cam worker code."
        val ip = (0 until 4).joinToString(".") { r.get(8).toString() }
        val port = if (r.get(1) == 1L) r.get(16).toInt() else 8000
        val user = (0 until r.get(5).toInt()).joinToString("") { SIX[r.get(6).toInt()].toString() }
        val pass = (0 until r.get(5).toInt()).joinToString("") { SIX[r.get(6).toInt()].toString() }
        val maxCh = r.get(7).toInt()
        val ch = (1..maxCh).filter { r.get(1) == 1L }.toSet()
        val payloadBits = r.pos
        val sum = r.get(8)
        if (r.pos > bits.size) return "Code Incomplete. Type All Of Its Characters."
        val b = Bits(); b.bits.addAll(bits.subList(0, payloadBits))
        if (check(b.bytes()) != sum) return "Code Incorrect. Check Each Letter And Number."
        setUp(ip, port, user, pass, "", ch, "{}")
        return null
    }

    private fun setUp(ip: String, port: Int, user: String, pass: String, name: String, ch: Set<Int>, namesJson: String) {
        // A worker phone keeps nothing else: no owner login, no EZVIZ account.
        Prefs.clearAll()
        Prefs.localIp = ip
        Prefs.localPort = port
        Prefs.localUser = user
        Prefs.localPassword = pass
        Prefs.workerName = name.ifEmpty { user }
        Prefs.workerChannels = ch
        Prefs.workerNamesJson = namesJson
        Prefs.mode = ModePref.LOCAL
        Prefs.workerMode = true
        LocalApi.logout()
    }

    /** Sets this phone up as a worker phone from a scanned QR code or a typed code. Returns an error or null. */
    fun applyQr(text: String): String? {
        if (!text.trim().startsWith(QR_PREFIX)) return applyTyped(text)
        val o = runCatching {
            JsonParser.parseString(String(Base64.decode(text.trim().removePrefix(QR_PREFIX), Base64.NO_WRAP))).asJsonObject
        }.getOrNull() ?: return "Code Could Not Be Read. Try Again."
        if (o.get("ip") == null || o.get("u") == null || o.get("p") == null) return "Code Incomplete. Ask the owner for a new code."
        setUp(o.get("ip").asString, o.get("port").asInt, o.get("u").asString, o.get("p").asString,
            o.get("name")?.asString ?: "", o.getAsJsonArray("ch")?.map { it.asInt }?.toSet() ?: emptySet(),
            o.getAsJsonObject("n")?.toString() ?: "{}")
        // Only a first guess; the recorder is asked as soon as the phone is connected.
        if (o.get("pb")?.asBoolean == true) Prefs.workerPlayChannels = Prefs.workerChannels
        return null
    }

    fun workerNames(): Map<Int, String> = runCatching {
        JsonParser.parseString(Prefs.workerNamesJson).asJsonObject.entrySet().associate { it.key.toInt() to it.value.asString }
    }.getOrDefault(emptyMap())
}
