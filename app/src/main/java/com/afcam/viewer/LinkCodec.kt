package com.afcam.viewer

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The encrypted connection between AF Cam on the owner's phone and AF Cam PC, on the home network, without a server.
 *
 * The PC shows a one-time code, as a QR code and as text. Both sides make a common key from an ECDH exchange and that
 * code (made slow to guess), so knowing the code later can't read the connection, and nobody on the network without the
 * code can pretend to be the PC or the phone. Every connection has new keys. Same format as LinkCodec.cs in AF Cam PC.
 * No Android classes here, so it can be unit-tested.
 */
object LinkCodec {
    const val PORT = 47655
    const val PREFIX = "HOMECAM-LINK2:"
    const val PAIR = "pair"
    const val LINK = "link"
    const val ID = 8
    private const val MAX = 1 shl 20
    private val HELLO = "HCL1".toByteArray()
    private val ASK = "HCL?".toByteArray()
    private val HERE = "HCL!".toByteArray()

    // No I, L, O or U: they look like other characters.
    private const val LETTERS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val ROUNDS = 200_000

    /** The PC's code, scanned or typed, without dashes; null if it isn't one. The last character finds typing mistakes. */
    fun code(text: String): String? {
        val c = text.trim().uppercase().removePrefix(PREFIX).filter { it != '-' && !it.isWhitespace() }.replace('I', '1').replace('L', '1').replace('O', '0')
        return c.takeIf { it.length == 12 && it.all { x -> x in LETTERS } && it[11] == LETTERS[sha(it.take(11).toByteArray())[0].toInt() and 31] }
    }

    /** Slow on purpose, so nobody can try all codes. Not on the main thread. */
    fun secret(code: String): ByteArray = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(PBEKeySpec(code.toCharArray(), "homecam-link2".toByteArray(), ROUNDS, 256)).encoded

    fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it) }
    fun unhex(s: String): ByteArray? = if (s.length % 2 != 0 || !s.all { it in "0123456789ABCDEFabcdef" }) null
        else ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach { update(it) }; doFinal() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    /** Says which link is meant, without showing its key. */
    fun id(key: ByteArray, what: String): ByteArray = hmac(key, what.toByteArray()).copyOf(ID)

    /** HKDF-SHA256: 32 bytes PC to phone, 32 bytes phone to PC, 32 bytes for a new link. */
    fun keys(shared: ByteArray, key: ByteArray, pcPub: ByteArray, phonePub: ByteArray): List<ByteArray> {
        val prk = hmac(key, shared)
        val info = "homecam-link1".toByteArray() + pcPub + phonePub
        val a = hmac(prk, info, byteArrayOf(1)); val b = hmac(prk, a, info, byteArrayOf(2)); val c = hmac(prk, b, info, byteArrayOf(3))
        return listOf(a, b, c)
    }

    private fun newKey(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    private fun publicKey(b: ByteArray): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(b))

    // ---- finding each other (UDP) ----

    /** The PC asks "is the phone with this link here?"; returns the link's id. */
    fun asked(packet: ByteArray, size: Int): ByteArray? =
        if (size == HELLO.size + ID && packet.copyOf(4).contentEquals(ASK)) packet.copyOfRange(4, size) else null
    fun here(id: ByteArray) = HERE + id

    // ---- the connection (TCP) ----

    /** Encrypted messages: length, then AES-GCM with a counting nonce, so nothing can be repeated or left out. */
    class Channel(input: InputStream, output: OutputStream, private val readKey: ByteArray, private val writeKey: ByteArray, val linkKey: ByteArray, val id: ByteArray) {
        private val din = DataInputStream(input)
        private val dout = DataOutputStream(output)
        private var read = 0L
        private var written = 0L

        private fun cipher(mode: Int, key: ByteArray, n: Long) = Cipher.getInstance("AES/GCM/NoPadding").apply {
            val iv = ByteArray(12); for (i in 0 until 8) iv[11 - i] = (n shr (8 * i)).toByte()
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        }

        @Synchronized fun send(text: String) {
            val c = cipher(Cipher.ENCRYPT_MODE, writeKey, written++).doFinal(text.toByteArray())
            dout.writeInt(c.size); dout.write(c); dout.flush()
        }

        fun receive(): String {
            val n = din.readInt()
            if (n !in 16..MAX) throw IOException("length")
            val b = ByteArray(n); din.readFully(b)
            return String(cipher(Cipher.DECRYPT_MODE, readKey, read++).doFinal(b))
        }
    }

    /**
     * The phone's side of the handshake. [keyOf] gives the secret for a link id. Null: this phone doesn't know
     * the caller.
     */
    fun answer(input: InputStream, output: OutputStream, keyOf: (ByteArray) -> ByteArray?): Channel? {
        val din = DataInputStream(input)
        val head = ByteArray(HELLO.size + ID); din.readFully(head)
        if (!head.copyOf(4).contentEquals(HELLO)) return null
        val id = head.copyOfRange(4, head.size)
        val secret = keyOf(id) ?: return null
        val n = din.readUnsignedShort(); if (n !in 60..200) return null
        val pcPub = ByteArray(n); din.readFully(pcPub)
        val me = newKey(); val myPub = me.public.encoded
        val shared = KeyAgreement.getInstance("ECDH").run { init(me.private); doPhase(publicKey(pcPub), true); generateSecret() }
        val (toPhone, toPc, link) = keys(shared, secret, pcPub, myPub)
        DataOutputStream(output).apply { writeShort(myPub.size); write(myPub); flush() }
        return Channel(input, output, toPhone, toPc, link, id)
    }
}
