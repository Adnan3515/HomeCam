package com.afcam.viewer

import com.google.gson.Gson
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The small "I'm here" message a worker's phone sends to the owner's phone on the home network.
 * It is encrypted and authenticated (AES-GCM) with a key made from that worker's random recorder password, which
 * only the two phones know. Nobody else on the Wi-Fi can read it, fake it, or find the password from it.
 * No Android classes here, so it can be unit-tested.
 */
object PresenceCodec {
    /** [state]: "on", "bg" (app in the background) or "bye" (worker setup removed). [idle]: seconds since the last touch. */
    data class Beat(
        val ts: Long = 0, val session: String = "", val state: String = "on", val idle: Int = 0,
        val activity: String = "", val device: String = "", val os: String = "", val app: String = "",
        /** Mobile Access: "-" = this app doesn't know it, "" = off, otherwise [Grant.version]; and until when its pass works. */
        val v: String = "-", val until: Long = 0,
    )

    /** The owner's answer: Mobile Access on (with a pass) or off. [re]: the time in the message it answers; [at]: when the owner chose it. */
    data class Grant(
        val re: Long = 0, val at: Long = 0, val on: Boolean = false, val key: String = "", val serial: String = "", val host: String = "",
        val token: String = "", val until: Long = 0, val code: String = "", val play: Boolean = false, val ch: List<Int> = emptyList(),
    ) {
        /** Changes when anything but the pass changes. The same on the PC. */
        fun version() = java.security.MessageDigest.getInstance("SHA-256").digest("$at|$key|$serial|$code|$play|${ch.joinToString(",")}".toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
    }

    private val ANSWER = byteArrayOf('H'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte(), 2)
    private val MAGIC = byteArrayOf('H'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte(), 1)
    private const val ID = 8
    private const val IV = 12
    private val rnd = SecureRandom()
    private val gson = Gson()

    private fun hmac(key: ByteArray, text: String): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(text.toByteArray()) }

    private fun key(user: String, pass: String) = hmac(pass.toByteArray(), "homecam-presence-key:$user")
    /** Tells the owner's phone which worker's key to use, without showing the login name on the network. */
    fun id(user: String, pass: String): ByteArray = hmac(pass.toByteArray(), "homecam-presence-id:$user").copyOf(ID)

    fun encode(user: String, pass: String, beat: Beat) = seal(MAGIC, key(user, pass), id(user, pass), gson.toJson(beat))
    /** Another key than the messages of the worker, so neither can be passed off as the other. */
    private fun answerKey(user: String, pass: String) = hmac(pass.toByteArray(), "homecam-grant-key:$user")
    fun encodeGrant(user: String, pass: String, g: Grant) = seal(ANSWER, answerKey(user, pass), id(user, pass), gson.toJson(g))
    fun decodeGrant(packet: ByteArray, user: String, pass: String): Grant? {
        if (pass.isEmpty() || packet.size < 4 + ID + IV + 16 || !packet.copyOf(4).contentEquals(ANSWER) || !packet.copyOfRange(4, 4 + ID).contentEquals(id(user, pass))) return null
        return runCatching { gson.fromJson(open(packet, answerKey(user, pass)), Grant::class.java) }.getOrNull()
    }

    private fun seal(magic: ByteArray, key: ByteArray, id: ByteArray, text: String): ByteArray {
        val iv = ByteArray(IV).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(magic + id)
        return magic + id + iv + c.doFinal(text.toByteArray())
    }

    private fun open(packet: ByteArray, key: ByteArray): String {
        val head = 4 + ID
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, packet, head, IV))
        c.updateAAD(packet, 0, head)
        return String(c.doFinal(packet, head + IV, packet.size - head - IV))
    }

    /** [workers]: login -> password. Returns the worker's login and the message, or null if it isn't genuine. */
    fun decode(packet: ByteArray, workers: Map<String, String>): Pair<String, Beat>? {
        val head = MAGIC.size + ID
        if (packet.size < head + IV + 16 || !packet.copyOf(MAGIC.size).contentEquals(MAGIC)) return null
        val id = packet.copyOfRange(MAGIC.size, head)
        val (user, pass) = workers.entries.firstOrNull { it.value.isNotEmpty() && id(it.key, it.value).contentEquals(id) } ?: return null
        return runCatching { user to gson.fromJson(open(packet, key(user, pass)), Beat::class.java) }.getOrNull()
    }
}

/** Turns "last heard from" into what the owner sees. A phone that stops reporting always ends up offline. */
object PresenceRule {
    enum class Dot { ONLINE, IDLE, OFFLINE }
    data class Status(val dot: Dot, val text: String, val active: Boolean)

    const val BEAT_MS = 10_000L
    private const val LATE_MS = 25_000L
    const val OFFLINE_MS = 60_000L
    private const val ACTIVE_MS = 60_000L
    /** Phones' clocks may differ a little; older or repeated messages are ignored. */
    private const val SKEW_MS = 10 * 60_000L

    fun fresh(beatTs: Long, lastTs: Long, now: Long) = beatTs > lastTs && kotlin.math.abs(now - beatTs) < SKEW_MS

    /** [lastSeen] / [lastActive] on the owner's clock; [state] from the last message. */
    fun status(now: Long, lastSeen: Long, lastActive: Long, state: String): Status {
        val age = now - lastSeen
        return when {
            lastSeen <= 0L -> Status(Dot.OFFLINE, "Never Seen", false)
            state == "bye" -> Status(Dot.OFFLINE, "Signed Out", false)
            age > OFFLINE_MS || age < 0 -> Status(Dot.OFFLINE, "Offline", false)
            state == "bg" -> Status(Dot.IDLE, "App In Background", false)
            age > LATE_MS -> Status(Dot.IDLE, "Connection Interrupted", false)
            else -> Status(Dot.ONLINE, "Connected", now - lastActive < ACTIVE_MS)
        }
    }
}

/** A login that is open on the recorder now (any app or web page). */
data class RecorderUser(val user: String, val ip: String, val since: String, val type: String) {
    companion object {
        fun parse(xml: String): List<RecorderUser> =
            Regex("<(OnlineUser|User)\\b[^>]*>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL).findAll(xml).mapNotNull { m ->
                fun v(vararg tags: String) = tags.firstNotNullOfOrNull { t ->
                    Regex("<$t>\\s*([^<]*?)\\s*</$t>", RegexOption.IGNORE_CASE).find(m.groupValues[2])?.groupValues?.get(1)?.takeIf { it.isNotEmpty() } } ?: ""
                val name = v("userName", "name")
                if (name.isEmpty()) null else RecorderUser(name, v("ipAddress", "clientAddress", "address", "ip"), v("loginTime", "time"), v("userType", "userLevel", "type"))
            }.toList()
    }
}
